package com.music.spotui.data.local

import android.content.Context
import android.net.Uri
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

    private val secureRandom = SecureRandom()

    /** Test hooks for deterministic account-switch fault injection between decrypt/snapshot and commit. */
    internal var onAfterDecryptForTest: (() -> Unit)? = null
    internal var onBeforeCommitForTest: (() -> Unit)? = null
    internal var onBeforeSnapshotReturnForTest: (() -> Unit)? = null

    fun inspectPayload(payload: BackupPayload): BackupPreview = BackupPreview(
        isGuestScope = payload.isGuestScope,
        isLegacyOwnerless = !payload.isGuestScope && payload.accountOwnerHash.isBlank(),
        accountOwnerHash = payload.accountOwnerHash,
        exportedAtMs = payload.exportedAtMs,
        listenCount = if (payload.isGuestScope) payload.guestListens.size else payload.accountListens.size,
        hasLocalPlaylists = payload.localPlaylistsJson.isNotBlank(),
        hasMoodTags = payload.moodTagsJson.isNotBlank(),
        guestSearchCount = payload.guestSearches.size,
        hasGuestSaved = payload.guestSavedJson.isNotBlank(),
    )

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

    suspend fun createSnapshot(context: Context, isGuest: Boolean): BackupPayload {
        val app = context.applicationContext
        ListenHistory.init(app)
        val startGen = com.music.spotui.di.SessionActions.generation
        val verifiedOwner = if (!isGuest) requireVerifiedAccountOwner() else null
        val ownerHash = if (verifiedOwner != null) hashAccountOwner(verifiedOwner) else ""
        if (!isGuest && ownerHash.isBlank()) {
            throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Cannot export signed-in backup without a verified account owner")
        }

        LocalPlaylists.init(app)
        LocalPlaylists.awaitLoaded()

        val accountLines = if (!isGuest) ListenHistory.all().map(ListenHistory::serialize) else emptyList()
        val guestLines = if (isGuest) ListenHistory.allGuest().map(ListenHistory::serialize) else emptyList()
        val playlistsJson = LocalPlaylists.exportJson()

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

        onBeforeSnapshotReturnForTest?.invoke()
        if (!isGuest) {
            if (com.music.spotui.di.SessionActions.generation != startGen || requireVerifiedAccountOwner() != verifiedOwner) {
                throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Account changed while creating backup snapshot")
            }
        }

        return BackupPayload(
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
        val parsedListens = ArrayList<ListenHistory.Listen>(rawListens.size)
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
            parsedListens += parsed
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
            listens = parsedListens,
            playlists = parsedPlaylists,
            guestSaved = parsedGuestSaved,
            guestSearches = parsedGuestSearches,
            moodTags = parsedMoodTags,
        )
    }

    suspend fun restoreSnapshot(
        context: Context,
        payload: BackupPayload,
        isGuest: Boolean,
        mode: BackupRestoreMode,
        allowLegacyOwnerlessMerge: Boolean = false,
        expectedSessionGeneration: Long? = null,
        expectedOwnerKey: String? = null,
    ): BackupRestoreResult {
        if (payload.isGuestScope != isGuest) {
            throw BackupException(BackupErrorCode.SCOPE_MISMATCH, "Backup belongs to a different listening mode")
        }
        val app = context.applicationContext
        val replace = mode == BackupRestoreMode.REPLACE
        ListenHistory.init(app)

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

        // Snapshot existing state before mutating any store so a later write error can roll back.
        val prevListens = if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
        val prevPlaylistsJson = LocalPlaylists.exportJson()
        val prevSaved = if (isGuest) GuestSavedLibrary.store.entries.value else emptyList()
        val prevSearches = if (isGuest) GuestSearchHistory(app).read() else emptyList()
        val moodFile = File(app.filesDir, MOOD_TAGS_FILE)
        val prevMoodJson = if (moodFile.isFile) runCatching { moodFile.readText() }.getOrNull() else null

        // Re-verify immutable account owner & generation right before the first store mutation.
        onBeforeCommitForTest?.invoke()
        if (!isGuest) {
            if (com.music.spotui.di.SessionActions.generation != startGen || requireVerifiedAccountOwner() != verifiedOwner) {
                throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, "Active account changed before backup commit")
            }
        }

        var wroteListens = false
        var wrotePlaylists = false
        var wroteSaved = false
        var wroteSearches = false
        var wroteMoods = false

        try {
            // Strictly isolate account history vs. guest history.
            val listensCount = try {
                ListenHistory.importListens(
                    incoming = validated.listens,
                    guest = isGuest,
                    replace = replace,
                    expectedOwnerKey = verifiedOwner,
                )
            } catch (io: java.io.IOException) {
                if (!isGuest && (io.message?.contains("owner", ignoreCase = true) == true)) {
                    throw BackupException(BackupErrorCode.ACCOUNT_MISMATCH, io.message ?: "Active account changed before backup commit", io)
                }
                throw io
            }
            wroteListens = true

            val playlistsCount = if (validated.playlists != null) {
                LocalPlaylists.applyParsed(validated.playlists, replace = replace).also { wrotePlaylists = true }
            } else {
                LocalPlaylists.list().size
            }

            var savedCount = if (isGuest) GuestSavedLibrary.store.entries.value.size else 0
            var searchesCount = if (isGuest) GuestSearchHistory(app).read().size else 0
            if (isGuest) {
                if (validated.guestSaved != null) {
                    savedCount = GuestSavedLibrary.store.importEntries(validated.guestSaved, replace = replace)
                    wroteSaved = true
                }
                if (validated.guestSearches != null) {
                    val searchStore = GuestSearchHistory(app)
                    if (replace) searchStore.clear()
                    for (term in validated.guestSearches.asReversed()) {
                        searchStore.add(term)
                    }
                    wroteSearches = true
                    searchesCount = searchStore.read().size
                }
            }

            val moodRestored = if (validated.moodTags != null) {
                wroteMoods = true
                val ok = com.music.spotui.data.ai.MoodTagStore.applyParsed(app, validated.moodTags, replace)
                if (!ok) throw java.io.IOException("Failed to import mood tags from backup")
                true
            } else {
                false
            }

            return BackupRestoreResult(
                listensInStore = listensCount,
                playlistsInStore = playlistsCount,
                savedBookmarksInStore = savedCount,
                searchesInStore = searchesCount,
                moodTagsRestored = moodRestored,
                exportedAtMs = payload.exportedAtMs,
            )
        } catch (err: Throwable) {
            if (wroteSearches && isGuest) runCatching {
                val searchStore = GuestSearchHistory(app)
                searchStore.clear()
                for (term in prevSearches.asReversed()) searchStore.add(term)
            }
            if (wroteSaved && isGuest) runCatching {
                GuestSavedLibrary.store.importEntries(prevSaved, replace = true)
            }
            if (wrotePlaylists) runCatching {
                LocalPlaylists.importJson(prevPlaylistsJson, replace = true)
            }
            if (wroteListens) runCatching {
                ListenHistory.importListens(prevListens, guest = isGuest, replace = true, expectedOwnerKey = verifiedOwner)
            }
            if (wroteMoods && prevMoodJson != null) runCatching {
                com.music.spotui.data.ai.MoodTagStore.importJson(app, prevMoodJson, replace = true)
            }
            if (err is BackupException) throw err
            throw BackupException(BackupErrorCode.IO_ERROR, "Backup restore failed; previous data was restored", err)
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

    suspend fun restoreFromUri(
        context: Context,
        uri: Uri,
        passphrase: String,
        isGuest: Boolean,
        mode: BackupRestoreMode,
        allowLegacyOwnerlessMerge: Boolean = false,
    ): BackupRestoreResult {
        val app = context.applicationContext
        val startGen = com.music.spotui.di.SessionActions.generation
        val startOwner = if (!isGuest) {
            ListenHistory.init(app)
            requireVerifiedAccountOwner()
        } else {
            null
        }
        val bytes = runCatching {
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
        val payload = decrypt(bytes, passphrase)
        onAfterDecryptForTest?.invoke()
        return restoreSnapshot(
            context = context,
            payload = payload,
            isGuest = isGuest,
            mode = mode,
            allowLegacyOwnerlessMerge = allowLegacyOwnerlessMerge,
            expectedSessionGeneration = startGen,
            expectedOwnerKey = startOwner,
        )
    }
}
