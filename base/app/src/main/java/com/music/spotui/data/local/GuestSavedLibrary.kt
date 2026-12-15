package com.music.spotui.data.local

import android.content.Context
import android.content.SharedPreferences
import com.music.spotui.data.catalogue.CatalogueEntry
import com.music.spotui.data.catalogue.CatalogueKind
import com.music.spotui.data.writeTextSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Device-only catalogue bookmarks. Stores metadata, never resolved streams or credentials.
 *
 * Persists atomically to [file] via [writeTextSafely] off the main thread. When [file] does not
 * exist yet and [legacyPreferences] contains previously saved entries, they are migrated once
 * into [file] before clearing the legacy preference key.
 */
class GuestSavedLibraryStore(
    private val file: File?,
    private val legacyPreferences: SharedPreferences? = null,
) {
    /** Legacy constructor kept for tests and callers backed directly by SharedPreferences. */
    constructor(preferences: SharedPreferences) : this(file = null, legacyPreferences = preferences)

    private val mutex = Mutex()
    private val state = MutableStateFlow<List<CatalogueEntry>>(emptyList())
    val entries: StateFlow<List<CatalogueEntry>> = state
    private var loaded = false
    @Volatile private var readFailed = false

    fun isReadFailed(): Boolean = readFailed

    suspend fun load() = withContext(Dispatchers.IO) {
        if (BackupWriteFence.isScopeBlocked(guest = true)) {
            mutex.withLock {
                state.value = emptyList()
                loaded = false
            }
            return@withContext
        }
        mutex.withLock { ensureLoadedLocked() }
    }

    /** Returns false on invalid input, unreadable existing file, active backup recovery, or failed disk write. */
    suspend fun setSaved(entry: CatalogueEntry, saved: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!BackupWriteFence.tryEnterEdit()) return@withContext false
        try {
            if (BackupWriteFence.isScopeBlocked(guest = true)) return@withContext false
            mutex.withLock {
                ensureLoadedLocked()
                if (readFailed) return@withLock false
                if (!valid(entry)) return@withLock false
                val next = state.value.filterNot { it.uri == entry.uri }.let { if (saved) listOf(entry) + it else it }
                if (next.size > LIMIT) return@withLock false
                val written = writeLocked(next)
                if (written) state.value = next
                written
            }
        } finally {
            BackupWriteFence.exitEdit()
        }
    }

    /** Merges or replaces saved catalogue entries from a local encrypted backup. Throws on write failure. */
    suspend fun importEntries(incoming: List<CatalogueEntry>, replace: Boolean, bypassFence: Boolean = false): Int = withContext(Dispatchers.IO) {
        if (!bypassFence && !BackupWriteFence.tryEnterEdit()) {
            throw java.io.IOException("Saved library edit refused while backup restore or recovery is active")
        }
        try {
            mutex.withLock {
                ensureLoadedLocked()
                if (readFailed && !replace) {
                    throw java.io.IOException("Existing saved library could not be read safely")
                }
                val validIncoming = incoming.filter(::valid)
                val base = if (replace) emptyList() else state.value
                val merged = (validIncoming + base).distinctBy { it.uri }.take(LIMIT)
                if (!writeLocked(merged)) {
                    throw java.io.IOException("Failed to persist guest saved library")
                }
                readFailed = false
                loaded = true
                state.value = merged
                state.value.size
            }
        } finally {
            if (!bypassFence) BackupWriteFence.exitEdit()
        }
    }

    internal fun backingFile(): File? = file

    internal suspend fun reloadAfterRecovery() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loaded = false
            readFailed = false
            ensureLoadedLocked()
        }
    }

    internal fun clearInMemoryForRecoveryBlock() {
        state.value = emptyList()
        loaded = false
    }

    private fun ensureLoadedLocked() {
        if (BackupWriteFence.isScopeBlocked(guest = true)) {
            state.value = emptyList()
            loaded = false
            return
        }
        if (loaded) return
        val target = file
        if (target != null) {
            if (target.exists()) {
                val parsed = runCatching { decodeStrict(target.readText()) }
                if (parsed.isSuccess) {
                    state.value = parsed.getOrThrow()
                    readFailed = false
                    loaded = true
                } else {
                    readFailed = true
                    app.myspoti.host.android.Logbook.log("guest saved library not read: ${parsed.exceptionOrNull()?.message}")
                }
            } else {
                val legacyRaw = legacyPreferences?.getString(KEY, null)
                if (legacyRaw == null) {
                    state.value = emptyList()
                    readFailed = false
                    loaded = true
                } else {
                    val parsed = runCatching { decodeStrict(legacyRaw) }
                    if (parsed.isSuccess) {
                        val migrated = parsed.getOrThrow()
                        if (migrated.isNotEmpty()) {
                            val migratedOk = runCatching { writeTextSafely(target, encode(migrated)); true }.getOrDefault(false)
                            if (!migratedOk) {
                                readFailed = true
                                app.myspoti.host.android.Logbook.log("guest saved library legacy migration write failed")
                                return
                            }
                            legacyPreferences?.edit()?.remove(KEY)?.apply()
                        } else {
                            legacyPreferences?.edit()?.remove(KEY)?.apply()
                        }
                        state.value = migrated
                        readFailed = false
                        loaded = true
                    } else {
                        readFailed = true
                        app.myspoti.host.android.Logbook.log("guest saved library legacy prefs not read: ${parsed.exceptionOrNull()?.message}")
                    }
                }
            }
        } else {
            val raw = legacyPreferences?.getString(KEY, null)
            if (raw == null) {
                state.value = emptyList()
                readFailed = false
                loaded = true
            } else {
                val parsed = runCatching { decodeStrict(raw) }
                if (parsed.isSuccess) {
                    state.value = parsed.getOrThrow()
                    readFailed = false
                    loaded = true
                } else {
                    readFailed = true
                    app.myspoti.host.android.Logbook.log("guest saved library prefs not read: ${parsed.exceptionOrNull()?.message}")
                }
            }
        }
    }

    private fun writeLocked(entries: List<CatalogueEntry>): Boolean {
        val target = file
        val encoded = encode(entries)
        return if (target != null) {
            runCatching { writeTextSafely(target, encoded); true }.getOrDefault(false)
        } else {
            runCatching { legacyPreferences?.edit()?.putString(KEY, encoded)?.commit() == true }.getOrDefault(false)
        }
    }

    companion object {
        internal const val FILE_NAME = "guest_saved_library.json"
        internal const val LEGACY_PREFS_NAME = "distortion_guest_saved_library"
        private const val KEY = "entries"
        private const val LIMIT = 5000
        private val id = Regex("[A-Za-z0-9]{22}")

        internal fun valid(entry: CatalogueEntry): Boolean {
            val parts = entry.uri.split(':')
            return parts.size == 3 && parts[0] == "spotify" &&
                parts[1] == entry.kind.name.lowercase() && id.matches(parts[2]) &&
                entry.title.isNotBlank() && entry.title.length <= 500 &&
                entry.subtitle.length <= 1000 && entry.image.length <= 2048
        }

        internal fun encode(entries: List<CatalogueEntry>): String = JSONArray().apply {
            entries.forEach { entry ->
                put(
                    JSONObject().put("uri", entry.uri).put("title", entry.title)
                        .put("subtitle", entry.subtitle).put("image", entry.image).put("kind", entry.kind.name)
                )
            }
        }.toString()

        /**
         * Strictly decodes the complete document into a temporary list, refusing malformed JSON,
         * unknown enum kinds, or partially invalid rows so a failed read can never silently drop
         * entries and overwrite disk state on a later edit.
         */
        internal fun decodeStrict(raw: String): List<CatalogueEntry> = decodeValidated(raw)

        /**
         * Strictly decodes and validates every bookmark record for backup import without dropping
         * invalid rows or silently truncating past [LIMIT].
         */
        internal fun decodeValidated(raw: String): List<CatalogueEntry> {
            val array = try {
                JSONArray(raw)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid backup section 'guestSaved': expected JSON array", e)
            }
            val total = array.length()
            if (total > LIMIT) {
                throw IllegalArgumentException("Invalid backup section 'guestSaved' (total $total rows): exceeds limit $LIMIT")
            }
            val result = ArrayList<CatalogueEntry>(total)
            for (index in 0 until total) {
                val value = array.opt(index) as? JSONObject
                    ?: throw IllegalArgumentException("Invalid backup section 'guestSaved' at row $index (total $total rows): expected JSON object")
                val uri = value.opt("uri") as? String
                    ?: throw IllegalArgumentException("Invalid backup section 'guestSaved' at row $index (total $total rows): missing string 'uri'")
                val title = value.opt("title") as? String
                    ?: throw IllegalArgumentException("Invalid backup section 'guestSaved' at row $index (total $total rows): missing string 'title'")
                val subtitle = if (!value.has("subtitle") || value.isNull("subtitle")) "" else {
                    value.opt("subtitle") as? String
                        ?: throw IllegalArgumentException("Invalid backup section 'guestSaved' at row $index (total $total rows): non-string 'subtitle'")
                }
                val image = if (!value.has("image") || value.isNull("image")) "" else {
                    value.opt("image") as? String
                        ?: throw IllegalArgumentException("Invalid backup section 'guestSaved' at row $index (total $total rows): non-string 'image'")
                }
                val kindRaw = value.opt("kind") as? String
                    ?: throw IllegalArgumentException("Invalid backup section 'guestSaved' at row $index (total $total rows): missing string 'kind'")
                val kind = CatalogueKind.entries.firstOrNull { it.name == kindRaw }
                    ?: throw IllegalArgumentException("Invalid backup section 'guestSaved' at row $index (total $total rows): unknown kind '$kindRaw'")
                val entry = CatalogueEntry(uri, title, subtitle, image, kind)
                if (!valid(entry)) {
                    throw IllegalArgumentException("Invalid backup section 'guestSaved' at row $index (total $total rows): invalid bookmark identifier or field bounds")
                }
                result += entry
            }
            return result.distinctBy { it.uri }
        }

        internal fun decode(raw: String): List<CatalogueEntry> = runCatching { decodeStrict(raw) }.getOrDefault(emptyList())
    }
}

object GuestSavedLibrary {
    private val lock = Any()
    private var currentFile: File? = null
    lateinit var store: GuestSavedLibraryStore
        private set

    fun init(context: Context) = synchronized(lock) {
        val app = context.applicationContext
        val nextFile = File(app.filesDir, GuestSavedLibraryStore.FILE_NAME)
        val sameTarget = ::store.isInitialized && runCatching {
            currentFile?.canonicalFile == nextFile.canonicalFile
        }.getOrDefault(false)
        if (sameTarget) return@synchronized
        currentFile = nextFile
        store = GuestSavedLibraryStore(
            file = nextFile,
            legacyPreferences = app.getSharedPreferences(GuestSavedLibraryStore.LEGACY_PREFS_NAME, Context.MODE_PRIVATE),
        )
    }

    internal fun clearInMemoryForRecoveryBlock() = synchronized(lock) {
        if (::store.isInitialized) store.clearInMemoryForRecoveryBlock()
    }
}
