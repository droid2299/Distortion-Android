package com.music.spotui.data.local

import android.content.Context
import android.net.Uri
import app.myspoti.host.android.Logbook
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

enum class BackupErrorCode {
    PASSPHRASE_TOO_SHORT,
    INVALID_FORMAT,
    FILE_TOO_LARGE,
    WRONG_PASSPHRASE_OR_CORRUPTED,
    SCOPE_MISMATCH,
    ACCOUNT_MISMATCH,
    IO_ERROR,
}

class BackupException(val code: BackupErrorCode, message: String, cause: Throwable? = null) :
    Exception(message, cause)

enum class BackupRestoreMode { MERGE, REPLACE }

enum class RecoveryOutcome {
    NONE,
    CLEANED_INCOMPLETE_STAGING,
    ROLLED_BACK,
    COMMITTED_CLEANED,
    FAILED_RETAINED,
}

/**
 * Shared file-writer fence coordinating store edits, backup restores, and crash recovery.
 *
 * Lock order: [BackupWriteFence] MUST always be acquired BEFORE any store lock (`ListenHistory`,
 * `LocalPlaylists`, `GuestSavedLibraryStore`, `MoodTagStore`). Store writers running inside a
 * restore or recovery pass `bypassFence = true` so locks never nest back into the fence.
 */
internal object BackupWriteFence {
    private val gate = Object()
    private var activeEdits = 0
    @Volatile private var restoreActive = false
    @Volatile private var blockedGuestScope: Boolean? = null

    private val _recoveryRequired = kotlinx.coroutines.flow.MutableStateFlow(false)
    val recoveryRequired: kotlinx.coroutines.flow.StateFlow<Boolean> = _recoveryRequired

    /** Counter incremented whenever an edit is refused due to an active restore or pending recovery. */
    val refusedEditCount = java.util.concurrent.atomic.AtomicInteger(0)

    fun isRecoveryRequired(): Boolean = _recoveryRequired.value

    fun isScopeBlocked(guest: Boolean): Boolean {
        if (!_recoveryRequired.value) return false
        val scope = blockedGuestScope ?: return true
        return scope == guest
    }

    fun markRecoveryRequired(isGuestScope: Boolean?) {
        blockedGuestScope = isGuestScope
        _recoveryRequired.value = true
        // Clear in-memory store caches immediately so uncertain/uncommitted data is never read.
        ListenHistory.clearInMemoryForRecoveryBlock()
        LocalPlaylists.clearInMemoryForRecoveryBlock()
        GuestSavedLibrary.clearInMemoryForRecoveryBlock()
        com.music.spotui.data.ai.MoodTagStore.clearInMemoryForRecoveryBlock()
    }

    fun clearRecoveryRequired() {
        blockedGuestScope = null
        _recoveryRequired.value = false
    }

    /**
     * Non-blocking, non-thread-affine edit entry: succeeds only when no restore/recovery holds the
     * fence and no unverified recovery is pending. Refuses explicitly otherwise (never blocks UI).
     */
    fun tryEnterEdit(): Boolean = synchronized(gate) {
        if (_recoveryRequired.value || restoreActive) {
            refusedEditCount.incrementAndGet()
            false
        } else {
            activeEdits++
            true
        }
    }

    fun exitEdit() = synchronized(gate) {
        if (activeEdits > 0) activeEdits--
        if (activeEdits == 0) gate.notifyAll()
    }

    /**
     * Blocking account-transition entry (`park`, `claim`, `clearForAccount`, `forget`): waits for
     * any active restore/recovery to finish so account switches never move files mid-restore.
     */
    inline fun <T> withAccountTransitionFence(blocked: T, block: () -> T): T {
        synchronized(gate) {
            while (restoreActive) gate.wait()
            if (isScopeBlocked(guest = false)) {
                refusedEditCount.incrementAndGet()
                ListenHistory.markSessionUnverified()
                return blocked
            }
            activeEdits++
        }
        return try {
            block()
        } finally {
            exitEdit()
        }
    }

    // Only scoped playback events may wait for restore. Ordinary edits still fail fast.
    private val deferredListens = ArrayDeque<() -> Unit>()
    private const val MAX_PENDING_LISTENS = 128

    fun submitListen(write: () -> Unit): Boolean {
        synchronized(gate) {
            if ((restoreActive || isRecoveryRequired()) && deferredListens.size >= MAX_PENDING_LISTENS) {
                refusedEditCount.incrementAndGet()
                return false
            }
            if (restoreActive || isRecoveryRequired()) {
                deferredListens.addLast(write)
                return true
            }
            activeEdits++
        }
        try {
            write()
            return true
        } finally {
            exitEdit()
        }
    }

    fun acquireRestoreFence() {
        synchronized(gate) {
            while (restoreActive) gate.wait()
            restoreActive = true
        }
        try {
            synchronized(gate) { while (activeEdits > 0) gate.wait() }
        } catch (t: Throwable) {
            releaseRestoreFence()
            throw t
        }
    }

    fun releaseRestoreFence() {
        // Keep transitions out until the last accepted listen has rechecked its original owner.
        while (true) {
            val write = synchronized(gate) {
                if (isRecoveryRequired() || deferredListens.isEmpty()) {
                    restoreActive = false
                    gate.notifyAll()
                    return
                }
                deferredListens.removeFirst()
            }
            runCatching { write() }.onFailure {
                app.myspoti.host.android.Logbook.log("deferred listen failed: ${it.javaClass.simpleName}")
            }
        }
    }

    /** Exclusive, non-thread-affine fence for backup restore and crash recovery; never hold over UI pickers. */
    inline fun <T> withRestoreFence(block: () -> T): T {
        acquireRestoreFence()
        return try {
            block()
        } finally {
            releaseRestoreFence()
        }
    }
}

data class LocalBackupSummary(
    val listenCount: Int,
    val localPlaylistCount: Int,
    val savedBookmarkCount: Int,
    val searchHistoryCount: Int,
    val hasMoodTags: Boolean,
    val isGuest: Boolean,
)

data class BackupPayload(
    val version: Int = PAYLOAD_VERSION,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val isGuestScope: Boolean = false,
    /** One-way SHA-256 hash of the signed-in Spotify account owner key; blank for guest or legacy backups. */
    val accountOwnerHash: String = "",
    val accountListens: List<String> = emptyList(),
    val guestListens: List<String> = emptyList(),
    val localPlaylistsJson: String = "",
    val guestSavedJson: String = "",
    val guestSearches: List<String> = emptyList(),
    val moodTagsJson: String = "",
    val hasAccountListens: Boolean = true,
    val hasGuestListens: Boolean = true,
    val hasGuestSearches: Boolean = true,
) {
    fun toJson(): String = JSONObject().apply {
        put("version", version)
        put("exportedAtMs", exportedAtMs)
        put("isGuestScope", isGuestScope)
        put("accountOwnerHash", accountOwnerHash)
        if (hasAccountListens) put("accountListens", JSONArray(accountListens))
        if (hasGuestListens) put("guestListens", JSONArray(guestListens))
        if (localPlaylistsJson.isNotEmpty()) put("localPlaylistsJson", localPlaylistsJson) else put("localPlaylistsJson", "")
        if (guestSavedJson.isNotEmpty()) put("guestSavedJson", guestSavedJson) else put("guestSavedJson", "")
        if (hasGuestSearches) put("guestSearches", JSONArray(guestSearches))
        if (moodTagsJson.isNotEmpty()) put("moodTagsJson", moodTagsJson) else put("moodTagsJson", "")
    }.toString()

    companion object {
        const val PAYLOAD_VERSION = 1
        private val ALLOWED_KEYS = setOf(
            "version",
            "exportedAtMs",
            "isGuestScope",
            "accountOwnerHash",
            "accountListens",
            "guestListens",
            "localPlaylistsJson",
            "guestSavedJson",
            "guestSearches",
            "moodTagsJson",
        )

        fun fromJson(raw: String): BackupPayload {
            val o = runCatching { JSONObject(raw) }.getOrElse {
                throw BackupException(BackupErrorCode.INVALID_FORMAT, "Backup JSON is malformed", it)
            }
            val versionRaw = o.opt("version")
            if (versionRaw !is Int || versionRaw != PAYLOAD_VERSION) {
                throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    "Unsupported backup schema version in section 'version': $versionRaw",
                )
            }
            val keys = o.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key !in ALLOWED_KEYS) {
                    throw BackupException(
                        BackupErrorCode.INVALID_FORMAT,
                        "Unknown backup schema section '$key' (total ${o.length()} sections)",
                    )
                }
            }
            val isGuestScope = o.opt("isGuestScope") as? Boolean
                ?: throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    "Invalid backup section 'isGuestScope': required boolean is missing or invalid",
                )
            val exportedAtMs = if (!o.has("exportedAtMs") || o.isNull("exportedAtMs")) {
                0L
            } else {
                val num = o.opt("exportedAtMs") as? Number
                    ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Invalid backup section 'exportedAtMs': expected number")
                num.toLong().also {
                    if (it < 0L) throw BackupException(BackupErrorCode.INVALID_FORMAT, "Invalid backup section 'exportedAtMs': negative timestamp")
                }
            }
            fun optStringStrict(key: String): String {
                if (!o.has(key) || o.isNull(key)) return ""
                return o.opt(key) as? String
                    ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Invalid backup section '$key': expected string")
            }
            fun strictStringArray(key: String): Pair<Boolean, List<String>> {
                if (!o.has(key) || o.isNull(key)) return false to emptyList()
                val arr = o.opt(key) as? JSONArray
                    ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Invalid backup section '$key': expected JSON array")
                val total = arr.length()
                val list = ArrayList<String>(total)
                for (i in 0 until total) {
                    val value = arr.opt(i) as? String
                    if (value.isNullOrBlank()) {
                        throw BackupException(
                            BackupErrorCode.INVALID_FORMAT,
                            "Invalid backup section '$key' at row $i (total $total rows): expected non-blank string",
                        )
                    }
                    list += value
                }
                return true to list
            }
            val (hasAcc, accountListens) = strictStringArray("accountListens")
            val (hasGuest, guestListens) = strictStringArray("guestListens")
            val (hasSearches, guestSearches) = strictStringArray("guestSearches")
            return BackupPayload(
                version = versionRaw,
                exportedAtMs = exportedAtMs,
                isGuestScope = isGuestScope,
                accountOwnerHash = optStringStrict("accountOwnerHash"),
                accountListens = accountListens,
                guestListens = guestListens,
                localPlaylistsJson = optStringStrict("localPlaylistsJson"),
                guestSavedJson = optStringStrict("guestSavedJson"),
                guestSearches = guestSearches,
                moodTagsJson = optStringStrict("moodTagsJson"),
                hasAccountListens = hasAcc,
                hasGuestListens = hasGuest,
                hasGuestSearches = hasSearches,
            )
        }
    }
}

data class BackupRestoreResult(
    val listensInStore: Int,
    val playlistsInStore: Int,
    val savedBookmarksInStore: Int,
    val searchesInStore: Int,
    val moodTagsRestored: Boolean,
    val exportedAtMs: Long,
)

data class BackupPreview(
    val isGuestScope: Boolean,
    val isLegacyOwnerless: Boolean,
    val accountOwnerHash: String,
    val exportedAtMs: Long,
    val listenCount: Int,
    val hasLocalPlaylists: Boolean,
    val hasMoodTags: Boolean,
    val guestSearchCount: Int,
    val hasGuestSaved: Boolean,
    val localPlaylistCount: Int = 0,
    val spotifyAdditionsCount: Int = 0,
    val moodTagCount: Int = 0,
    val hasSharedSections: Boolean = hasLocalPlaylists || hasMoodTags,
)

/**
 * Zero-cloud passphrase-encrypted local backup & restore for Distortion listening data.
 *
 * Envelope format (`.distortion-backup`):
 * - 5-byte ASCII magic: `DSTB1`
 * - 4-byte big-endian PBKDF2 iteration count (default 120,000)
 * - 16-byte random salt
 * - 12-byte random AES-GCM IV
 * - AES-256-GCM ciphertext + 128-bit tag over GZIP-compressed UTF-8 JSON, with the 37-byte header
 *   authenticated as GCM AAD so any header tampering is rejected.
 *
 * Strictly preserves Signed-In vs. Guest history isolation on both export and restore.
 */
object ListeningBackup {
    private val MAGIC = byteArrayOf('D'.code.toByte(), 'S'.code.toByte(), 'T'.code.toByte(), 'B'.code.toByte(), '1'.code.toByte())
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val HEADER_BYTES = 5 + 4 + SALT_BYTES + IV_BYTES
    private const val GCM_TAG_BITS = 128
    private const val KEY_BITS = 256
    private const val DEFAULT_ITERATIONS = 120_000
    private const val MIN_ITERATIONS = 10_000
    private const val MAX_ITERATIONS = 1_000_000
    const val MIN_PASSPHRASE_LENGTH = 6
    private const val MAX_ARCHIVE_BYTES = 16 * 1024 * 1024
    private const val MAX_PLAINTEXT_BYTES = 16 * 1024 * 1024
    private const val MOOD_TAGS_FILE = "mood_tags.json"
    private const val RECOVERY_DIR_NAME = "backup_recovery"
    private const val JOURNAL_FILE_NAME = "journal.json"
    private const val BEFORE_DIR_NAME = "before"
    private const val JOURNAL_VERSION = 1
    private const val MIN_JOURNAL_HEADROOM_BYTES = 256L * 1024L

    val recoveryRequired: kotlinx.coroutines.flow.StateFlow<Boolean>
        get() = BackupWriteFence.recoveryRequired

    internal enum class RestoreFaultPoint {
        BEFORE_PREPARE,
        AFTER_PREPARE_BEFORE_FIRST_WRITE,
        AFTER_LISTENS_WRITE,
        AFTER_PLAYLISTS_WRITE,
        AFTER_SAVED_WRITE,
        AFTER_SEARCHES_WRITE,
        AFTER_MOODS_WRITE_BEFORE_COMMIT,
        AFTER_COMMIT_BEFORE_CLEANUP,
    }

    /** Thrown by fault-injection tests to simulate hard process death (SIGKILL) without in-process cleanup. */
    internal class SimulatedProcessDeathError : Error("Simulated process death during restore")

    private val secureRandom = SecureRandom()

    /** Test hooks for deterministic account-switch and durable-boundary fault injection. */
    internal var onAfterDecryptForTest: (() -> Unit)? = null
    internal var onBeforeCommitForTest: (() -> Unit)? = null
    internal var onBeforeSnapshotReturnForTest: (() -> Unit)? = null
    internal var onFaultPointForTest: ((RestoreFaultPoint) -> Unit)? = null
    internal var onRecoveryStepForTest: ((String) -> Unit)? = null
    internal var usableSpaceProviderForTest: ((File) -> Long)? = null

    fun inspectPayload(payload: BackupPayload): BackupPreview {
        val parsedPlaylists = if (payload.localPlaylistsJson.isNotBlank()) {
            runCatching { LocalPlaylists.parseStrict(payload.localPlaylistsJson) }.getOrNull()
        } else {
            null
        }
        val parsedMoods = if (payload.moodTagsJson.isNotBlank()) {
            runCatching { com.music.spotui.data.ai.MoodTagStore.parseStrict(payload.moodTagsJson) }.getOrNull()
        } else {
            null
        }
        val hasLocalPlaylists = payload.localPlaylistsJson.isNotBlank()
        val hasMoodTags = payload.moodTagsJson.isNotBlank()
        return BackupPreview(
            isGuestScope = payload.isGuestScope,
            isLegacyOwnerless = !payload.isGuestScope && payload.accountOwnerHash.isBlank(),
            accountOwnerHash = payload.accountOwnerHash,
            exportedAtMs = payload.exportedAtMs,
            listenCount = if (payload.isGuestScope) payload.guestListens.size else payload.accountListens.size,
            hasLocalPlaylists = hasLocalPlaylists,
            hasMoodTags = hasMoodTags,
            guestSearchCount = payload.guestSearches.size,
            hasGuestSaved = payload.guestSavedJson.isNotBlank(),
            localPlaylistCount = parsedPlaylists?.playlists?.size ?: 0,
            spotifyAdditionsCount = parsedPlaylists?.additions?.values?.sumOf { it.size } ?: 0,
            moodTagCount = parsedMoods?.size ?: 0,
            hasSharedSections = hasLocalPlaylists || hasMoodTags,
        )
    }

    /**
     * Resolves the immutable verified account owner key required for signed-in backup export/restore.
     * Requires a ready signed-in session ([ProfileCache.isAccountReady]): rejects signed-out or
     * switching sessions, uninitialized [ProfileCache], blank/unclaimed stamps, failed claims/parks,
     * session-loss unverified state, or any conflict between [ProfileCache] and [ListenHistory].
     */
    internal fun requireVerifiedAccountOwner(): String {
        if (com.music.spotui.di.SessionActions.signedOut.value || com.music.spotui.di.SessionActions.switching.value) {
            throw BackupException(
                BackupErrorCode.ACCOUNT_MISMATCH,
                "Account transition in progress; wait for sign-in to complete and retry",
            )
        }
        val profileOwner = com.music.spotui.data.api.ProfileCache.verifiedAccountKey()
            ?: throw BackupException(
                BackupErrorCode.ACCOUNT_MISMATCH,
                "Signed-in profile is not initialized yet; wait for profile sync and retry",
            )
        if (!com.music.spotui.data.api.ProfileCache.isAccountReady()) {
            throw BackupException(
                BackupErrorCode.ACCOUNT_MISMATCH,
                "Signed-in account ownership is not verified yet; wait for profile sync and retry",
            )
        }
        val historyOwner = ListenHistory.verifiedOwnerKey()?.trim()?.ifBlank { null }
            ?: throw BackupException(
                BackupErrorCode.ACCOUNT_MISMATCH,
                "Signed-in account owner is not verified yet",
            )
        if (profileOwner != historyOwner) {
            throw BackupException(
                BackupErrorCode.ACCOUNT_MISMATCH,
                "Signed-in profile does not match active listening history owner",
            )
        }
        return historyOwner
    }

    fun encrypt(
        payload: BackupPayload,
        passphrase: String,
        iterations: Int = DEFAULT_ITERATIONS,
    ): ByteArray {
        val trimmed = passphrase.trim()
        if (trimmed.length < MIN_PASSPHRASE_LENGTH) {
            throw BackupException(
                BackupErrorCode.PASSPHRASE_TOO_SHORT,
                "Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters",
            )
        }
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val header = ByteBuffer.allocate(HEADER_BYTES)
            .put(MAGIC)
            .putInt(iterations)
            .put(salt)
            .put(iv)
            .array()

        val plainBytes = payload.toJson().toByteArray(Charsets.UTF_8)
        if (plainBytes.size > MAX_PLAINTEXT_BYTES) {
            throw BackupException(BackupErrorCode.FILE_TOO_LARGE, "Backup payload exceeds 16 MB safety limit")
        }
        val compressed = gzip(plainBytes)
        val keyBytes = deriveKey(trimmed, salt, iterations)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(header)
            val ciphertext = cipher.doFinal(compressed)
            val totalSize = header.size + ciphertext.size
            if (totalSize > MAX_ARCHIVE_BYTES) {
                throw BackupException(BackupErrorCode.FILE_TOO_LARGE, "Encrypted backup exceeds 16 MB safety limit")
            }
            ByteArray(totalSize).also { out ->
                System.arraycopy(header, 0, out, 0, header.size)
                System.arraycopy(ciphertext, 0, out, header.size, ciphertext.size)
            }
        } finally {
            keyBytes.fill(0)
        }
    }

    fun decrypt(archive: ByteArray, passphrase: String): BackupPayload {
        if (archive.size > MAX_ARCHIVE_BYTES) {
            throw BackupException(BackupErrorCode.FILE_TOO_LARGE, "Backup file exceeds maximum size")
        }
        if (archive.size <= HEADER_BYTES + 16) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Not a valid Distortion backup file")
        }
        for (i in MAGIC.indices) {
            if (archive[i] != MAGIC[i]) {
                throw BackupException(BackupErrorCode.INVALID_FORMAT, "Unrecognized backup file header")
            }
        }
        val header = archive.copyOfRange(0, HEADER_BYTES)
        val buf = ByteBuffer.wrap(header)
        buf.position(MAGIC.size)
        val iterations = buf.int
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Invalid key derivation parameters")
        }
        val salt = ByteArray(SALT_BYTES).also { buf.get(it) }
        val iv = ByteArray(IV_BYTES).also { buf.get(it) }
        val ciphertext = archive.copyOfRange(HEADER_BYTES, archive.size)

        val trimmed = passphrase.trim()
        if (trimmed.isEmpty()) {
            throw BackupException(BackupErrorCode.WRONG_PASSPHRASE_OR_CORRUPTED, "Passphrase is required")
        }
        val keyBytes = deriveKey(trimmed, salt, iterations)
        val plainGzip = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(header)
            cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            throw BackupException(
                BackupErrorCode.WRONG_PASSPHRASE_OR_CORRUPTED,
                "Wrong passphrase or corrupted backup file",
                e,
            )
        } catch (e: Exception) {
            throw BackupException(
                BackupErrorCode.WRONG_PASSPHRASE_OR_CORRUPTED,
                "Unable to decrypt backup file",
                e,
            )
        } finally {
            keyBytes.fill(0)
        }

        val jsonText = String(gunzipBounded(plainGzip, MAX_PLAINTEXT_BYTES), Charsets.UTF_8)
        return BackupPayload.fromJson(jsonText)
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun gzip(input: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(input) }
        return baos.toByteArray()
    }

    private fun gunzipBounded(input: ByteArray, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0
        runCatching {
            GZIPInputStream(ByteArrayInputStream(input)).use { gis ->
                while (true) {
                    val read = gis.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        throw BackupException(BackupErrorCode.FILE_TOO_LARGE, "Decompressed backup exceeds safety limit")
                    }
                    out.write(chunk, 0, read)
                }
            }
        }.onFailure { err ->
            if (err is BackupException) throw err
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Backup archive stream is damaged", err)
        }
        return out.toByteArray()
    }

    suspend fun inspectLocalCounts(context: Context, isGuest: Boolean): LocalBackupSummary {
        LocalPlaylists.init(context)
        LocalPlaylists.awaitLoaded()
        ListenHistory.init(context)
        val listens = if (isGuest) ListenHistory.allGuest().size else ListenHistory.all().size
        val playlists = LocalPlaylists.list().size
        var saved = 0
        var searches = 0
        if (isGuest) {
            GuestSavedLibrary.init(context)
            GuestSavedLibrary.store.load()
            saved = GuestSavedLibrary.store.entries.value.size
            searches = GuestSearchHistory(context).read().size
        }
        val hasMoods = File(context.applicationContext.filesDir, MOOD_TAGS_FILE).isFile
        return LocalBackupSummary(
            listenCount = listens,
            localPlaylistCount = playlists,
            savedBookmarkCount = saved,
            searchHistoryCount = searches,
            hasMoodTags = hasMoods,
            isGuest = isGuest,
        )
    }

    internal fun hashAccountOwner(ownerKey: String?): String {
        val normalized = ownerKey?.trim().orEmpty()
        if (normalized.isEmpty()) return ""
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    suspend fun createSnapshot(context: Context, isGuest: Boolean): BackupPayload =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val app = context.applicationContext
            if (BackupWriteFence.isRecoveryRequired() || recoveryDir(app).exists()) {
                throw BackupException(
                    BackupErrorCode.IO_ERROR,
                    "Backup recovery is required before exporting a snapshot",
                )
            }
            if (!BackupWriteFence.tryEnterEdit()) {
                throw BackupException(
                    BackupErrorCode.IO_ERROR,
                    "Cannot export snapshot while backup restore or recovery is active",
                )
            }
            val startGen = com.music.spotui.di.SessionActions.generation
            try {
                if (BackupWriteFence.isRecoveryRequired() || recoveryDir(app).exists()) {
                    throw BackupException(
                        BackupErrorCode.IO_ERROR,
                        "Backup recovery is required before exporting a snapshot",
                    )
                }
                ListenHistory.init(app)
                val verifiedOwner = if (!isGuest) requireVerifiedAccountOwner() else null
                val ownerHash = if (verifiedOwner != null) hashAccountOwner(verifiedOwner) else ""
                if (!isGuest && ownerHash.isBlank()) {
                    throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Cannot export signed-in backup without a verified account owner")
                }

                LocalPlaylists.init(app)
                LocalPlaylists.awaitLoaded()
                // Drain queued playlist writes before capturing snapshot bytes.
                LocalPlaylists.drainPendingWrites()

                val accountLines = if (!isGuest) ListenHistory.all().map(ListenHistory::serialize) else emptyList()
                val guestLines = if (isGuest) ListenHistory.allGuest().map(ListenHistory::serialize) else emptyList()
                // Split Spotify playlist additions out of guest exports; keep shared device playlists device-wide.
                val playlistsJson = LocalPlaylists.exportJson(includeAdditions = !isGuest)

                var savedJson = ""
                var searches = emptyList<String>()
                if (isGuest) {
                    GuestSavedLibrary.init(app)
                    GuestSavedLibrary.store.load()
                    savedJson = GuestSavedLibraryStore.encode(GuestSavedLibrary.store.entries.value)
                    searches = GuestSearchHistory(app).read()
                }

                val moodFile = File(app.filesDir, MOOD_TAGS_FILE)
                val moodJson = if (moodFile.isFile) runCatching { moodFile.readText() }.getOrDefault("") else ""

                BackupPayload(
                    exportedAtMs = System.currentTimeMillis(),
                    isGuestScope = isGuest,
                    accountOwnerHash = ownerHash,
                    accountListens = accountLines,
                    guestListens = guestLines,
                    localPlaylistsJson = playlistsJson,
                    guestSavedJson = savedJson,
                    guestSearches = searches,
                    moodTagsJson = moodJson,
                    hasAccountListens = !isGuest,
                    hasGuestListens = isGuest,
                    hasGuestSearches = isGuest,
                )
            } finally {
                BackupWriteFence.exitEdit()
            }.also { snapshot ->
                onBeforeSnapshotReturnForTest?.invoke()
                if (!isGuest) {
                    val expectedHash = snapshot.accountOwnerHash
                    if (com.music.spotui.di.SessionActions.generation != startGen ||
                        hashAccountOwner(requireVerifiedAccountOwner()) != expectedHash
                    ) {
                        throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Account changed while creating backup snapshot")
                    }
                }
            }
        }

    private data class ValidatedRestore(
        val listens: List<ListenHistory.Listen>,
        val playlists: LocalPlaylists.ParsedBackup?,
        val guestSaved: List<com.music.spotui.data.catalogue.CatalogueEntry>?,
        val guestSearches: List<String>?,
        val moodTags: Map<String, List<com.music.spotui.data.ai.TrackMood>>?,
    )

    /**
     * Strictly decodes and validates every present backup section into immutable temporary values
     * BEFORE any store mutation. Throws [BackupException] with [BackupErrorCode.INVALID_FORMAT]
     * naming the offending section and row count on any invalid schema, enum, ID, limit, or nested record.
     */
    private fun validateForRestore(payload: BackupPayload, isGuest: Boolean): ValidatedRestore {
        if (payload.version != BackupPayload.PAYLOAD_VERSION) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Unsupported backup schema version in section 'version': ${payload.version}",
            )
        }
        val listenSection = if (isGuest) "guestListens" else "accountListens"
        val hasListenSection = if (isGuest) payload.hasGuestListens else payload.hasAccountListens
        if (!hasListenSection) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Invalid backup section '$listenSection': required array is missing",
            )
        }
        val rawListens = if (isGuest) payload.guestListens else payload.accountListens
        if (rawListens.size > ListenHistory.MAX_ENTRIES) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Invalid backup section '$listenSection' (total ${rawListens.size} rows): exceeds limit ${ListenHistory.MAX_ENTRIES}",
            )
        }
        val parsedListens = LinkedHashMap<Pair<Long, String>, ListenHistory.Listen>(rawListens.size)
        for (i in rawListens.indices) {
            val parsed = try {
                ListenHistory.parseLineStrict(rawListens[i])
            } catch (e: Exception) {
                throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    "Invalid backup section '$listenSection' at row $i (total ${rawListens.size} rows): ${e.message}",
                    e,
                )
            }
            val existing = parsedListens.putIfAbsent(parsed.atMs to parsed.key, parsed)
            if (existing != null && existing != parsed) {
                throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    "Invalid backup section '$listenSection' at row $i: conflicting listen identity",
                )
            }
        }

        val parsedPlaylists = if (payload.localPlaylistsJson.isNotEmpty()) {
            try {
                LocalPlaylists.parseStrict(payload.localPlaylistsJson)
            } catch (e: Exception) {
                throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    e.message ?: "Invalid backup section 'localPlaylists'",
                    e,
                )
            }
        } else {
            null
        }

        val parsedGuestSaved = if (isGuest && payload.guestSavedJson.isNotEmpty()) {
            try {
                GuestSavedLibraryStore.decodeValidated(payload.guestSavedJson)
            } catch (e: Exception) {
                throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    e.message ?: "Invalid backup section 'guestSaved'",
                    e,
                )
            }
        } else {
            null
        }

        val parsedGuestSearches = if (isGuest && payload.hasGuestSearches) {
            val total = payload.guestSearches.size
            if (total > GuestSearchHistory.LIMIT) {
                throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    "Invalid backup section 'guestSearches' (total $total rows): exceeds limit ${GuestSearchHistory.LIMIT}",
                )
            }
            val validatedTerms = ArrayList<String>(total)
            for (i in payload.guestSearches.indices) {
                val term = payload.guestSearches[i].trim()
                if (term.length !in GuestSearchHistory.MIN_TERM_LENGTH..GuestSearchHistory.MAX_TERM_LENGTH) {
                    throw BackupException(
                        BackupErrorCode.INVALID_FORMAT,
                        "Invalid backup section 'guestSearches' at row $i (total $total rows): term length must be ${GuestSearchHistory.MIN_TERM_LENGTH}..${GuestSearchHistory.MAX_TERM_LENGTH}",
                    )
                }
                validatedTerms += term
            }
            validatedTerms
        } else {
            null
        }

        val parsedMoodTags = if (payload.moodTagsJson.isNotEmpty()) {
            try {
                com.music.spotui.data.ai.MoodTagStore.parseStrict(payload.moodTagsJson)
            } catch (e: Exception) {
                throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    e.message ?: "Invalid backup section 'moodTags'",
                    e,
                )
            }
        } else {
            null
        }

        return ValidatedRestore(
            listens = parsedListens.values.toList(),
            playlists = parsedPlaylists,
            guestSaved = parsedGuestSaved,
            guestSearches = parsedGuestSearches,
            moodTags = parsedMoodTags,
        )
    }

    private data class StoreJournalEntry(
        val name: String,
        val path: String,
        val exists: Boolean,
        val sha256: String,
        val size: Long,
        val afterExists: Boolean = false,
        val afterSha256: String = "",
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("name", name)
            .put("path", path)
            .put("exists", exists)
            .put("sha256", sha256)
            .put("size", size)
            .put("afterExists", afterExists)
            .put("afterSha256", afterSha256)

        companion object {
            fun fromJson(o: JSONObject): StoreJournalEntry = StoreJournalEntry(
                name = o.getString("name"),
                path = o.optString("path", ""),
                exists = o.getBoolean("exists"),
                sha256 = o.optString("sha256", ""),
                size = o.optLong("size", 0L),
                afterExists = o.optBoolean("afterExists", false),
                afterSha256 = o.optString("afterSha256", ""),
            )
        }
    }

    private data class RestoreJournal(
        val version: Int,
        val txId: String,
        val state: String,
        val isGuest: Boolean,
        val ownerKey: String,
        val stores: Map<String, StoreJournalEntry>,
    ) {
        fun toJson(): String {
            val storesObj = JSONObject()
            stores.forEach { (k, v) -> storesObj.put(k, v.toJson()) }
            return JSONObject()
                .put("version", version)
                .put("txId", txId)
                .put("state", state)
                .put("isGuest", isGuest)
                .put("ownerKey", ownerKey)
                .put("stores", storesObj)
                .toString()
        }

        companion object {
            fun fromJson(raw: String): RestoreJournal {
                val o = JSONObject(raw)
                val version = o.getInt("version")
                if (version != JOURNAL_VERSION) throw java.io.IOException("Unsupported journal version: $version")
                val storesObj = o.getJSONObject("stores")
                val map = LinkedHashMap<String, StoreJournalEntry>()
                val keys = storesObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = StoreJournalEntry.fromJson(storesObj.getJSONObject(k))
                }
                return RestoreJournal(
                    version = version,
                    txId = o.getString("txId"),
                    state = o.getString("state"),
                    isGuest = o.getBoolean("isGuest"),
                    ownerKey = o.optString("ownerKey", ""),
                    stores = map,
                )
            }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun recoveryDir(app: Context): File = File(app.filesDir, RECOVERY_DIR_NAME)

    // Retire the replay marker first. A failed unlink must leave all before-images
    // intact and the fence closed. Leftover staging without a marker is inert.
    private fun retireJournal(dir: File) {
        onRecoveryStepForTest?.invoke("retire_journal")
        val marker = File(dir, JOURNAL_FILE_NAME)
        if (!marker.delete() && marker.exists()) throw java.io.IOException("Cannot retire restore journal")
        dir.deleteRecursively()
    }

    private fun restrictPrivateDir(dir: File) {
        dir.mkdirs()
        runCatching {
            dir.setReadable(false, false)
            dir.setReadable(true, true)
            dir.setWritable(false, false)
            dir.setWritable(true, true)
            dir.setExecutable(false, false)
            dir.setExecutable(true, true)
        }
    }

    private fun stageFileBeforeImage(beforeDir: File, name: String, target: File): StoreJournalEntry {
        if (target.exists() && !target.isFile) {
            throw java.io.IOException("Store path is not a regular file: $name")
        }
        return if (target.isFile) {
            val bytes = target.readBytes()
            val staged = File(beforeDir, "$name.bin")
            com.music.spotui.data.writeBytesSafely(staged, bytes, sync = true)
            StoreJournalEntry(
                name = name,
                path = target.absolutePath,
                exists = true,
                sha256 = sha256Hex(bytes),
                size = bytes.size.toLong(),
            )
        } else {
            StoreJournalEntry(
                name = name,
                path = target.absolutePath,
                exists = false,
                sha256 = "",
                size = 0L,
            )
        }
    }

    private fun stagePrefsBeforeImage(beforeDir: File, raw: String?): StoreJournalEntry {
        return if (raw != null) {
            val bytes = raw.toByteArray(Charsets.UTF_8)
            val staged = File(beforeDir, "guestSearches.json")
            com.music.spotui.data.writeBytesSafely(staged, bytes, sync = true)
            StoreJournalEntry(
                name = "guestSearches",
                path = "",
                exists = true,
                sha256 = sha256Hex(bytes),
                size = bytes.size.toLong(),
            )
        } else {
            StoreJournalEntry(
                name = "guestSearches",
                path = "",
                exists = false,
                sha256 = "",
                size = 0L,
            )
        }
    }

    private fun verifyAfterImage(entry: StoreJournalEntry, app: Context): Boolean {
        if (entry.name != "guestSearches") {
            return verifyFileEntry(File(entry.path), entry.afterExists, entry.afterSha256)
        }
        val raw = GuestSearchHistory(app).exportRawJson()
        return if (!entry.afterExists) raw == null
        else raw != null && sha256Hex(raw.toByteArray(Charsets.UTF_8)) == entry.afterSha256
    }

    private fun verifyFileEntry(target: File, expectedExists: Boolean, expectedSha256: String): Boolean {
        if (!expectedExists) return !target.exists()
        if (!target.isFile) return false
        return runCatching { sha256Hex(target.readBytes()) == expectedSha256 }.getOrDefault(false)
    }

    private fun reloadAllStoresAfterRecovery(app: Context, journal: RestoreJournal) {
        ListenHistory.init(app)
        ListenHistory.reloadAfterRecovery()
        val plPath = journal.stores["playlists"]?.path?.takeIf { it.isNotBlank() }?.let(::File)
        LocalPlaylists.reloadAfterRecovery(plPath)
        if (journal.isGuest) {
            GuestSavedLibrary.init(app)
            kotlinx.coroutines.runBlocking { GuestSavedLibrary.store.reloadAfterRecovery() }
        }
        com.music.spotui.data.ai.MoodTagStore.reloadAfterRecovery(app)
    }

    /**
     * Replays before-images for a `PREPARED` journal or verifies/cleans a `COMMITTED` journal.
     * Caller MUST hold [BackupWriteFence.withRestoreFence]. Idempotent across repeated interruptions.
     */
    private fun recoverLocked(app: Context): RecoveryOutcome {
        val dir = recoveryDir(app)
        if (!dir.exists()) {
            BackupWriteFence.clearRecoveryRequired()
            return RecoveryOutcome.NONE
        }
        val journalFile = File(dir, JOURNAL_FILE_NAME)
        if (!journalFile.isFile) {
            // Crashed while staging before PREPARED marker was written: no store was mutated.
            dir.deleteRecursively()
            BackupWriteFence.clearRecoveryRequired()
            return RecoveryOutcome.CLEANED_INCOMPLETE_STAGING
        }
        val journal = runCatching { RestoreJournal.fromJson(journalFile.readText()) }.getOrNull()
        if (journal == null) {
            BackupWriteFence.markRecoveryRequired(null)
            return RecoveryOutcome.FAILED_RETAINED
        }

        // Startup recovery can precede ListenHistory.init. Bind replay to the durable stamp,
        // never to a process cache or to whichever profile happens to be signing in.
        if (!journal.isGuest) {
            val stamp = runCatching { File(app.filesDir, "listen_history.owner").readText().trim() }.getOrNull()
            if (journal.ownerKey.isBlank() || stamp != journal.ownerKey) {
                BackupWriteFence.markRecoveryRequired(false)
                return RecoveryOutcome.FAILED_RETAINED
            }
        }
        val beforeDir = File(dir, BEFORE_DIR_NAME)
        try {
            when (journal.state) {
                "COMMITTED" -> {
                    onRecoveryStepForTest?.invoke("verify_committed")
                    for (entry in journal.stores.values) {
                        if (!verifyAfterImage(entry, app)) {
                            BackupWriteFence.markRecoveryRequired(journal.isGuest)
                            return RecoveryOutcome.FAILED_RETAINED
                        }
                    }
                    retireJournal(dir)
                    BackupWriteFence.clearRecoveryRequired()
                    reloadAllStoresAfterRecovery(app, journal)
                    return RecoveryOutcome.COMMITTED_CLEANED
                }
                "PREPARED" -> {
                    // Drain any queued playlist writes before replaying before-images.
                    LocalPlaylists.drainPendingWrites()
                    for ((name, entry) in journal.stores) {
                        onRecoveryStepForTest?.invoke(name)
                        if (name == "guestSearches") {
                            val restoredOk = if (entry.exists) {
                                val staged = File(beforeDir, "guestSearches.json")
                                if (!staged.isFile) throw java.io.IOException("Missing staged guestSearches before-image")
                                val bytes = staged.readBytes()
                                if (sha256Hex(bytes) != entry.sha256) throw java.io.IOException("Corrupt staged guestSearches before-image")
                                GuestSearchHistory(app).restoreRawJsonCommitted(String(bytes, Charsets.UTF_8))
                            } else {
                                GuestSearchHistory(app).restoreRawJsonCommitted(null)
                            }
                            if (!restoredOk) throw java.io.IOException("Failed committing recovered guestSearches")
                        } else {
                            val target = File(entry.path)
                            if (entry.exists) {
                                val staged = File(beforeDir, "$name.bin")
                                if (!staged.isFile) throw java.io.IOException("Missing staged before-image for $name")
                                val bytes = staged.readBytes()
                                if (sha256Hex(bytes) != entry.sha256) throw java.io.IOException("Corrupt staged before-image for $name")
                                if (target.exists() && !target.isFile) throw java.io.IOException("Recovery target blocked for $name")
                                com.music.spotui.data.writeBytesSafely(target, bytes, sync = true)
                            } else if (target.exists()) {
                                if (!target.delete() && target.exists()) {
                                    throw java.io.IOException("Could not remove newly created file during recovery for $name")
                                }
                            }
                        }
                    }
                    // Verify EVERY replayed store against before-image digests before removing recovery evidence.
                    for ((name, entry) in journal.stores) {
                        val verified = if (name == "guestSearches") {
                            val raw = GuestSearchHistory(app).exportRawJson()
                            if (!entry.exists) raw == null
                            else raw != null && sha256Hex(raw.toByteArray(Charsets.UTF_8)) == entry.sha256
                        } else {
                            verifyFileEntry(File(entry.path), entry.exists, entry.sha256)
                        }
                        if (!verified) {
                            BackupWriteFence.markRecoveryRequired(journal.isGuest)
                            return RecoveryOutcome.FAILED_RETAINED
                        }
                    }
                    retireJournal(dir)
                    BackupWriteFence.clearRecoveryRequired()
                    reloadAllStoresAfterRecovery(app, journal)
                    return RecoveryOutcome.ROLLED_BACK
                }
                else -> {
                    BackupWriteFence.markRecoveryRequired(journal.isGuest)
                    return RecoveryOutcome.FAILED_RETAINED
                }
            }
        } catch (death: SimulatedProcessDeathError) {
            BackupWriteFence.markRecoveryRequired(journal.isGuest)
            throw death
        } catch (err: Throwable) {
            Logbook.log("backup recovery failed; retaining journal: ${err.message}")
            BackupWriteFence.markRecoveryRequired(journal.isGuest)
            return RecoveryOutcome.FAILED_RETAINED
        }
    }

    /** Blocking startup hook called before exposing stores to UI. Fast no-op when no journal exists. */
    fun recoverIfNeededBlocking(context: Context): RecoveryOutcome {
        val app = context.applicationContext
        if (!recoveryDir(app).exists() && !BackupWriteFence.isRecoveryRequired()) {
            return RecoveryOutcome.NONE
        }
        return BackupWriteFence.withRestoreFence { recoverLocked(app) }
    }

    /** Coroutine entry point for explicit recovery retry or startup verification on IO. */
    suspend fun recoverIfNeeded(context: Context): RecoveryOutcome =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            recoverIfNeededBlocking(context)
        }

    suspend fun restoreSnapshot(
        context: Context,
        payload: BackupPayload,
        isGuest: Boolean,
        mode: BackupRestoreMode,
        allowLegacyOwnerlessMerge: Boolean = false,
        replaceSharedSections: Boolean = false,
        expectedSessionGeneration: Long? = null,
        expectedOwnerKey: String? = null,
    ): BackupRestoreResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (payload.isGuestScope != isGuest) {
            throw BackupException(BackupErrorCode.SCOPE_MISMATCH, "Backup belongs to a different listening mode")
        }
        val app = context.applicationContext
        val replace = mode == BackupRestoreMode.REPLACE
        ListenHistory.init(app)

        // Complete any pending recovery before permitting a new restore.
        if (recoveryDir(app).exists() || BackupWriteFence.isRecoveryRequired()) {
            val rec = recoverIfNeededBlocking(app)
            if (rec == RecoveryOutcome.FAILED_RETAINED || BackupWriteFence.isRecoveryRequired()) {
                throw BackupException(
                    BackupErrorCode.IO_ERROR,
                    "Previous backup restore requires recovery before starting a new restore",
                )
            }
        }

        val startGen = expectedSessionGeneration ?: com.music.spotui.di.SessionActions.generation
        val verifiedOwner: String? = if (!isGuest) {
            if (com.music.spotui.di.SessionActions.generation != startGen) {
                throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Account session changed before backup restore")
            }
            val currentOwner = requireVerifiedAccountOwner()
            if (expectedOwnerKey != null && currentOwner != expectedOwnerKey) {
                throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Active account changed before backup commit")
            }
            val currentHash = hashAccountOwner(currentOwner)
            val payloadHash = payload.accountOwnerHash.trim()
            if (payloadHash.isBlank()) {
                if (!allowLegacyOwnerlessMerge || mode != BackupRestoreMode.MERGE) {
                    throw BackupException(
                        BackupErrorCode.ACCOUNT_MISMATCH,
                        "Backup has no verified account owner; preview and explicit merge approval required",
                    )
                }
            } else if (payloadHash != currentHash) {
                throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Backup belongs to a different Spotify account")
            }
            currentOwner
        } else {
            null
        }

        // Validate and decode EVERY present section into temporary immutable values BEFORE any store write.
        val validated = validateForRestore(payload, isGuest)

        LocalPlaylists.init(app)
        LocalPlaylists.awaitLoaded()
        if (isGuest) {
            GuestSavedLibrary.init(app)
            GuestSavedLibrary.store.load()
        }

        // Allow test hook to simulate an account switch immediately before acquiring the restore fence.
        onBeforeCommitForTest?.invoke()

        BackupWriteFence.withRestoreFence {
            // Re-check recovery journal INSIDE the exclusive fence (eliminates TOCTOU deletion of retained journal).
            val dir = recoveryDir(app)
            if (dir.exists() || BackupWriteFence.isRecoveryRequired()) {
                val rec = recoverLocked(app)
                if (rec == RecoveryOutcome.FAILED_RETAINED || BackupWriteFence.isRecoveryRequired()) {
                    throw BackupException(
                        BackupErrorCode.IO_ERROR,
                        "Previous backup restore requires recovery before starting a new restore",
                    )
                }
            }

            // Re-verify immutable account owner & generation under the write fence before staging or mutating.
            if (!isGuest) {
                if (com.music.spotui.di.SessionActions.generation != startGen || requireVerifiedAccountOwner() != verifiedOwner) {
                    throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Active account changed before backup commit")
                }
            }

            // Drain any previously queued store writes before capturing before-images.
            LocalPlaylists.drainPendingWrites()

            val listensFile = ListenHistory.backingFile(isGuest)
                ?: throw BackupException(BackupErrorCode.IO_ERROR, "Listening history storage is not initialized")
            ListenHistory.requireRestoreCapacity(listensFile, validated.listens, replace)
            val playlistsFile = LocalPlaylists.backingFile() ?: File(app.filesDir, "local_playlists.json")
            val savedFile = if (isGuest) {
                GuestSavedLibrary.store.backingFile() ?: File(app.filesDir, GuestSavedLibraryStore.FILE_NAME)
            } else {
                null
            }
            val moodFile = File(app.filesDir, MOOD_TAGS_FILE)
            val searchStore = if (isGuest) GuestSearchHistory(app) else null

            // Check free space for before-images + after-images + journal overhead before staging.
            val beforeBytesEstimate =
                (if (listensFile.isFile) listensFile.length() else 0L) +
                (if (playlistsFile.isFile) playlistsFile.length() else 0L) +
                (if (savedFile != null && savedFile.isFile) savedFile.length() else 0L) +
                (if (moodFile.isFile) moodFile.length() else 0L)
            val afterBytesEstimate = maxOf(
                beforeBytesEstimate,
                payload.toJson().toByteArray(Charsets.UTF_8).size.toLong(),
            )
            val requiredSpace = beforeBytesEstimate + afterBytesEstimate + MIN_JOURNAL_HEADROOM_BYTES
            val usableSpace = usableSpaceProviderForTest?.invoke(app.filesDir) ?: app.filesDir.usableSpace
            if (usableSpace < requiredSpace) {
                throw BackupException(
                    BackupErrorCode.IO_ERROR,
                    "Insufficient storage space for safe backup restore",
                )
            }

            val beforeDir = File(dir, BEFORE_DIR_NAME)
            val journalFile = File(dir, JOURNAL_FILE_NAME)
            var prepared = false
            var committed = false
            var committedResult: BackupRestoreResult? = null

            try {
                restrictPrivateDir(dir)
                restrictPrivateDir(beforeDir)

                // Stage durable before-images (with explicit absent-file markers) before PREPARED.
                val beforeEntries = LinkedHashMap<String, StoreJournalEntry>()
                beforeEntries["listens"] = stageFileBeforeImage(beforeDir, "listens", listensFile)
                beforeEntries["playlists"] = stageFileBeforeImage(beforeDir, "playlists", playlistsFile)
                if (isGuest && savedFile != null && searchStore != null) {
                    beforeEntries["guestSaved"] = stageFileBeforeImage(beforeDir, "guestSaved", savedFile)
                    beforeEntries["guestSearches"] = stagePrefsBeforeImage(beforeDir, searchStore.exportRawJson())
                }
                beforeEntries["moodTags"] = stageFileBeforeImage(beforeDir, "moodTags", moodFile)

                onFaultPointForTest?.invoke(RestoreFaultPoint.BEFORE_PREPARE)

                val txId = java.util.UUID.randomUUID().toString()
                val preparedJournal = RestoreJournal(
                    version = JOURNAL_VERSION,
                    txId = txId,
                    state = "PREPARED",
                    isGuest = isGuest,
                    ownerKey = verifiedOwner.orEmpty(),
                    stores = beforeEntries,
                )
                com.music.spotui.data.writeTextSafely(journalFile, preparedJournal.toJson(), sync = true)
                prepared = true

                onFaultPointForTest?.invoke(RestoreFaultPoint.AFTER_PREPARE_BEFORE_FIRST_WRITE)

                // Untouched stores must remain byte-identical. Derive changed digests from
                // writer inputs or published in-memory values, never from the file under test.
                val committedEntries = beforeEntries.mapValuesTo(LinkedHashMap()) { (_, entry) ->
                    entry.copy(afterExists = entry.exists, afterSha256 = entry.sha256)
                }
                fun expect(name: String, text: String) {
                    committedEntries[name] = beforeEntries.getValue(name).copy(
                        afterExists = true,
                        afterSha256 = sha256Hex(text.toByteArray(Charsets.UTF_8)),
                    )
                }

                // Apply staged validated values through existing safe writers.
                val listensCount = try {
                    ListenHistory.importListens(
                        incoming = validated.listens,
                        guest = isGuest,
                        replace = replace,
                        expectedOwnerKey = verifiedOwner,
                        sync = true,
                        bypassFence = true,
                    )
                } catch (io: java.io.IOException) {
                    if (!isGuest && (io.message?.contains("owner", ignoreCase = true) == true)) {
                        throw BackupException(
                            BackupErrorCode.ACCOUNT_MISMATCH,
                            io.message ?: "Active account changed before backup commit",
                            io,
                        )
                    }
                    throw io
                }
                val rows = if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
                if (rows.size != listensCount) throw java.io.IOException("History count changed during restore")
                expect("listens", if (rows.isEmpty()) "" else rows.joinToString("\n", postfix = "\n", transform = ListenHistory::serialize))
                onFaultPointForTest?.invoke(RestoreFaultPoint.AFTER_LISTENS_WRITE)

                // Shared device-wide sections (local playlists & mood overrides) default to non-destructive
                // merge by occurrence key unless explicit shared replacement consent is passed.
                // Spotify playlist additions (and unscoped legacy additions) are never imported or cleared by guest restores,
                // and are merged non-destructively by occurrence key on signed-in restores to preserve unscoped legacy additions.
                val replaceShared = replace && replaceSharedSections
                val playlistsCount = if (validated.playlists != null) {
                    LocalPlaylists.applyParsed(
                        parsed = validated.playlists,
                        replace = replaceShared,
                        bypassFence = true,
                        replacePlaylists = replaceShared,
                        replaceAdditions = false,
                        importAdditions = !isGuest,
                        onSerialized = { expect("playlists", it) },
                    )
                } else {
                    LocalPlaylists.list().size
                }
                onFaultPointForTest?.invoke(RestoreFaultPoint.AFTER_PLAYLISTS_WRITE)

                var savedCount = if (isGuest) GuestSavedLibrary.store.entries.value.size else 0
                var searchesCount = if (isGuest && searchStore != null) searchStore.read().size else 0
                if (isGuest && searchStore != null) {
                    if (validated.guestSaved != null) {
                        savedCount = GuestSavedLibrary.store.importEntries(
                            validated.guestSaved,
                            replace = replace,
                            bypassFence = true,
                        )
                        expect("guestSaved", GuestSavedLibraryStore.encode(GuestSavedLibrary.store.entries.value))
                    }
                    onFaultPointForTest?.invoke(RestoreFaultPoint.AFTER_SAVED_WRITE)

                    if (validated.guestSearches != null) {
                        val mergedTerms = if (replace) {
                            validated.guestSearches
                        } else {
                            validated.guestSearches + searchStore.read()
                        }
                        expect("guestSearches", searchStore.encodeForRestore(mergedTerms))
                        if (!searchStore.replaceAllCommitted(mergedTerms, bypassFence = true)) {
                            throw java.io.IOException("Failed committing guest search history")
                        }
                        searchesCount = searchStore.read().size
                    }
                    onFaultPointForTest?.invoke(RestoreFaultPoint.AFTER_SEARCHES_WRITE)
                }

                val moodRestored = if (validated.moodTags != null) {
                    val ok = com.music.spotui.data.ai.MoodTagStore.applyParsed(
                        app,
                        validated.moodTags,
                        replace = replaceShared,
                        bypassFence = true,
                        sync = true,
                        onSerialized = { expect("moodTags", it) },
                    )
                    if (!ok) throw java.io.IOException("Failed to import mood tags from backup")
                    true
                } else {
                    false
                }
                onFaultPointForTest?.invoke(RestoreFaultPoint.AFTER_MOODS_WRITE_BEFORE_COMMIT)

                // Verify all store after-images & record COMMITTED marker durably before cleanup.
                for (entry in committedEntries.values) {
                    if (!verifyAfterImage(entry, app)) {
                        throw java.io.IOException("Restore verification failed for ${entry.name}")
                    }
                }
                val committedJournal = preparedJournal.copy(
                    state = "COMMITTED",
                    stores = committedEntries,
                )
                com.music.spotui.data.writeTextSafely(journalFile, committedJournal.toJson(), sync = true)
                committed = true
                val result = BackupRestoreResult(
                    listensInStore = listensCount,
                    playlistsInStore = playlistsCount,
                    savedBookmarksInStore = savedCount,
                    searchesInStore = searchesCount,
                    moodTagsRestored = moodRestored,
                    exportedAtMs = payload.exportedAtMs,
                )
                committedResult = result

                onFaultPointForTest?.invoke(RestoreFaultPoint.AFTER_COMMIT_BEFORE_CLEANUP)

                // Cleanup recovery staging after durable COMMITTED verification.
                retireJournal(dir)
                BackupWriteFence.clearRecoveryRequired()

                result
            } catch (death: SimulatedProcessDeathError) {
                // Hard crash simulation: leave on-disk journal intact for startup recoverIfNeeded().
                if (prepared) BackupWriteFence.markRecoveryRequired(isGuest)
                throw death
            } catch (err: Throwable) {
                if (committed && committedResult != null) {
                    // Durable COMMITTED marker already succeeded: finish verification/cleanup cleanly.
                    val recOutcome = recoverLocked(app)
                    if (recOutcome == RecoveryOutcome.COMMITTED_CLEANED || recOutcome == RecoveryOutcome.NONE) {
                        return@withRestoreFence committedResult!!
                    }
                    throw BackupException(
                        BackupErrorCode.IO_ERROR,
                        "Backup restore committed but post-commit verification failed; recovery required",
                        err,
                    )
                }
                if (prepared) {
                    val recOutcome = recoverLocked(app)
                    if (recOutcome != RecoveryOutcome.ROLLED_BACK) {
                        throw BackupException(
                            BackupErrorCode.IO_ERROR,
                            "Backup restore failed and recovery is required",
                            err,
                        )
                    }
                } else {
                    runCatching { dir.deleteRecursively() }
                }
                if (err is BackupException) throw err
                throw BackupException(BackupErrorCode.IO_ERROR, "Backup restore failed; previous data was restored", err)
            }
        }
    }

    suspend fun exportToUri(context: Context, uri: Uri, passphrase: String, isGuest: Boolean): LocalBackupSummary {
        val app = context.applicationContext
        val startGen = com.music.spotui.di.SessionActions.generation
        val startOwner = if (!isGuest) {
            ListenHistory.init(app)
            requireVerifiedAccountOwner()
        } else {
            null
        }
        val snapshot = createSnapshot(context, isGuest)
        val encrypted = encrypt(snapshot, passphrase)
        if (!isGuest) {
            if (com.music.spotui.di.SessionActions.generation != startGen || requireVerifiedAccountOwner() != startOwner) {
                throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Account changed before writing backup file")
            }
        }
        runCatching {
            val out = context.contentResolver.openOutputStream(uri)
                ?: throw BackupException(BackupErrorCode.IO_ERROR, "Could not open destination file")
            out.use { it.write(encrypted) }
        }.onFailure { err ->
            if (err is BackupException) throw err
            throw BackupException(BackupErrorCode.IO_ERROR, "Failed writing encrypted backup", err)
        }
        val exportedPlaylists = runCatching {
            if (snapshot.localPlaylistsJson.isBlank()) 0
            else JSONObject(snapshot.localPlaylistsJson).optJSONArray("playlists")?.length() ?: 0
        }.getOrDefault(0)
        val exportedSaved = runCatching {
            if (!isGuest || snapshot.guestSavedJson.isBlank()) 0
            else GuestSavedLibraryStore.decode(snapshot.guestSavedJson).size
        }.getOrDefault(0)
        return LocalBackupSummary(
            listenCount = if (isGuest) snapshot.guestListens.size else snapshot.accountListens.size,
            localPlaylistCount = exportedPlaylists,
            savedBookmarkCount = exportedSaved,
            searchHistoryCount = if (isGuest) snapshot.guestSearches.size else 0,
            hasMoodTags = snapshot.moodTagsJson.isNotBlank(),
            isGuest = isGuest,
        )
    }

    private fun readArchiveBytes(context: Context, uri: Uri): ByteArray = runCatching {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw BackupException(BackupErrorCode.IO_ERROR, "Could not read selected backup file")
        input.use { stream ->
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            while (true) {
                val read = stream.read(chunk)
                if (read <= 0) break
                total += read
                if (total > MAX_ARCHIVE_BYTES) {
                    throw BackupException(BackupErrorCode.FILE_TOO_LARGE, "Backup file exceeds 16 MB safety limit")
                }
                buffer.write(chunk, 0, read)
            }
            buffer.toByteArray()
        }
    }.getOrElse { err ->
        if (err is BackupException) throw err
        throw BackupException(BackupErrorCode.IO_ERROR, "Failed reading backup file", err)
    }

    /**
     * Decrypts and inspects an encrypted backup archive from [uri] without mutating any store,
     * so callers can present a separate preview and gather explicit consent before setting
     * [replaceSharedSections] = true or [allowLegacyOwnerlessMerge] = true.
     */
    suspend fun previewFromUri(
        context: Context,
        uri: Uri,
        passphrase: String,
    ): BackupPreview = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val payload = decrypt(readArchiveBytes(context, uri), passphrase)
        inspectPayload(payload)
    }

    suspend fun restoreFromUri(
        context: Context,
        uri: Uri,
        passphrase: String,
        isGuest: Boolean,
        mode: BackupRestoreMode,
        allowLegacyOwnerlessMerge: Boolean = false,
        replaceSharedSections: Boolean = false,
    ): BackupRestoreResult {
        val app = context.applicationContext
        val startGen = com.music.spotui.di.SessionActions.generation
        val startOwner = if (!isGuest) {
            ListenHistory.init(app)
            requireVerifiedAccountOwner()
        } else {
            null
        }
        val bytes = readArchiveBytes(context, uri)
        val payload = decrypt(bytes, passphrase)
        onAfterDecryptForTest?.invoke()
        return restoreSnapshot(
            context = context,
            payload = payload,
            isGuest = isGuest,
            mode = mode,
            allowLegacyOwnerlessMerge = allowLegacyOwnerlessMerge,
            replaceSharedSections = replaceSharedSections,
            expectedSessionGeneration = startGen,
            expectedOwnerKey = startOwner,
        )
    }
}
