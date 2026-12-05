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

    suspend fun load() = withContext(Dispatchers.IO) {
        mutex.withLock { ensureLoadedLocked() }
    }

    /** Returns false on invalid input or a failed disk write. */
    suspend fun setSaved(entry: CatalogueEntry, saved: Boolean): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            if (!valid(entry)) return@withLock false
            val next = state.value.filterNot { it.uri == entry.uri }.let { if (saved) listOf(entry) + it else it }
            if (next.size > LIMIT) return@withLock false
            val written = writeLocked(next)
            if (written) state.value = next
            written
        }
    }

    /** Merges or replaces saved catalogue entries from a local encrypted backup. */
    suspend fun importEntries(incoming: List<CatalogueEntry>, replace: Boolean): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val validIncoming = incoming.filter(::valid)
            val base = if (replace) emptyList() else state.value
            val merged = (validIncoming + base).distinctBy { it.uri }.take(LIMIT)
            if (writeLocked(merged)) state.value = merged
            state.value.size
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        val target = file
        state.value = if (target != null) {
            if (target.exists()) {
                runCatching { decode(target.readText()) }.getOrDefault(emptyList())
            } else {
                val legacyRaw = legacyPreferences?.getString(KEY, null)
                val migrated = if (!legacyRaw.isNullOrBlank()) decode(legacyRaw) else emptyList()
                if (migrated.isNotEmpty()) {
                    val migratedOk = runCatching { writeTextSafely(target, encode(migrated)); true }.getOrDefault(false)
                    if (migratedOk) legacyPreferences?.edit()?.remove(KEY)?.apply()
                }
                migrated
            }
        } else {
            decode(legacyPreferences?.getString(KEY, "[]").orEmpty())
        }
        loaded = true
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

        internal fun decode(raw: String): List<CatalogueEntry> = runCatching {
            val array = JSONArray(raw)
            (0 until minOf(array.length(), LIMIT)).mapNotNull { index ->
                runCatching {
                    val value = array.getJSONObject(index)
                    CatalogueEntry(
                        value.getString("uri"), value.getString("title"), value.optString("subtitle"),
                        value.optString("image"), CatalogueKind.valueOf(value.getString("kind"))
                    ).takeIf(::valid)
                }.getOrNull()
            }.distinctBy { it.uri }
        }.getOrDefault(emptyList())
    }
}

object GuestSavedLibrary {
    lateinit var store: GuestSavedLibraryStore
        private set

    fun init(context: Context) {
        if (!::store.isInitialized) {
            val app = context.applicationContext
            store = GuestSavedLibraryStore(
                file = File(app.filesDir, GuestSavedLibraryStore.FILE_NAME),
                legacyPreferences = app.getSharedPreferences(GuestSavedLibraryStore.LEGACY_PREFS_NAME, Context.MODE_PRIVATE),
            )
        }
    }
}
