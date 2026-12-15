package com.music.spotui.data.local

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/** One occurrence of a phone file in a list (its own [key]: the same file can be there twice). */
data class LocalItem(
    val key: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artUri: String,
) {
    fun toTrack() = LocalTrack(
        id = key.hashCode().toLong() and 0x7fffffffL,
        uri = Uri.parse(uri), title = title, artist = artist, album = album,
        durationMs = durationMs, artUri = Uri.parse(artUri),
    )

    companion object {
        fun of(t: LocalTrack) = LocalItem(
            key = UUID.randomUUID().toString(), uri = t.uri.toString(), title = t.title,
            artist = t.artist, album = t.album, durationMs = t.durationMs, artUri = t.artUri.toString(),
        )
    }
}

/** A playlist kept on this phone only (Spotify cannot hold phone files). */
data class LocalPlaylist(val id: String, val name: String, val items: List<LocalItem>, val createdAt: Long)

/**
 * Playlists of phone files, and phone files added to Spotify playlists ("Added on this
 * device"). Stored in the app's files; nothing is sent to Spotify, whose API does not
 * accept local files.
 */
object LocalPlaylists {
    private const val VERSION = 1
    private lateinit var file: File
    private val lock = Any()
    private val diskLock = Any()
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "local-playlists-io").apply { isDaemon = true }
    }

    val playlists: SnapshotStateMap<String, LocalPlaylist> = mutableStateMapOf()
    /** Spotify playlist id → phone files added to it on this phone. */
    val additions: SnapshotStateMap<String, List<LocalItem>> = mutableStateMapOf()

    @Volatile private var loaded = false
    @Volatile private var readFailed = false
    private var writeSeq = 0L
    private var lastWrittenSeq = 0L

    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.applicationContext.filesDir, "local_playlists.json")
        // Read off the main thread; the screens show the lists as they land, and a change made
        // before then reads the file first ([ensureLoaded]) so it cannot overwrite it.
        io.execute { ensureLoaded() }
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded || !::file.isInitialized) return
            if (!file.exists()) {
                loaded = true
                readFailed = false
                return
            }
            val result = runCatching { read(file.readText()) }
            if (result.isSuccess) {
                loaded = true
                readFailed = false
            } else {
                readFailed = true
                app.myspoti.host.android.Logbook.log("local playlists not read: ${result.exceptionOrNull()?.message}")
            }
        }
    }

    /** Newest first. */
    fun list(): List<LocalPlaylist> = playlists.values.sortedByDescending { it.createdAt }

    /** Wait for the asynchronous disk read before answering external library browsers. */
    suspend fun awaitLoaded() = kotlinx.coroutines.withContext(Dispatchers.IO) { ensureLoaded() }

    /** Waits for any queued playlist disk writes to drain (used in tests and ordered restores). */
    internal fun flushPendingWrites() {
        if (!com.music.spotui.data.AppHttp.isMainThread()) {
            io.submit {}.get()
        }
    }

    /** Re-initializes the backing file in tests without leaking state across cases. */
    internal fun resetForTest(targetFile: File) {
        io.submit {}.get()
        synchronized(lock) {
            file = targetFile
            playlists.clear()
            additions.clear()
            loaded = false
            readFailed = false
            writeSeq = 0L
            synchronized(diskLock) { lastWrittenSeq = 0L }
        }
    }

    fun create(name: String): LocalPlaylist {
        val p = LocalPlaylist(UUID.randomUUID().toString(), name.trim(), emptyList(), System.currentTimeMillis())
        update { playlists[p.id] = p }
        return p
    }

    fun rename(id: String, name: String) = update { playlists[id]?.let { playlists[id] = it.copy(name = name.trim()) } }
    fun delete(id: String) = update { playlists.remove(id) }

    fun add(id: String, track: LocalTrack) =
        update { playlists[id]?.let { playlists[id] = it.copy(items = it.items + LocalItem.of(track)) } }

    /** Adds all [tracks] to playlist [id] in a single serialized write. */
    fun addAll(id: String, tracks: List<LocalTrack>) {
        if (tracks.isEmpty()) return
        update {
            playlists[id]?.let { existing ->
                playlists[id] = existing.copy(items = existing.items + tracks.map(LocalItem::of))
            }
        }
    }

    fun remove(id: String, key: String) =
        update { playlists[id]?.let { playlists[id] = it.copy(items = it.items.filterNot { i -> i.key == key }) } }

    /** Moves one occurrence without affecting identical tracks elsewhere in the list. */
    fun move(id: String, key: String, delta: Int) = update {
        playlists[id]?.let { playlist ->
            playlists[id] = playlist.copy(items = movePlaylistItem(playlist.items, key, delta))
        }
    }

    /** Explicit user action: keeps the first occurrence of each source identity. */
    fun removeDuplicates(id: String) = update {
        playlists[id]?.let { playlist -> playlists[id] = playlist.copy(items = distinctPlaylistItems(playlist.items)) }
    }

    fun addToSpotify(playlistId: String, track: LocalTrack) =
        update { additions[playlistId] = additions[playlistId].orEmpty() + LocalItem.of(track) }

    fun removeFromSpotify(playlistId: String, key: String) = update {
        val left = additions[playlistId].orEmpty().filterNot { it.key == key }
        if (left.isEmpty()) additions.remove(playlistId) else additions[playlistId] = left
    }

    private fun update(
        allowOverwriteAfterReadError: Boolean = false,
        throwOnWriteFailure: Boolean = false,
        change: () -> Unit,
    ) {
        val target: File?
        val snapshot: String?
        val seq: Long
        var prevPlaylists: Map<String, LocalPlaylist>? = null
        var prevAdditions: Map<String, List<LocalItem>>? = null
        synchronized(lock) {
            ensureLoaded()
            if (readFailed && !allowOverwriteAfterReadError) {
                app.myspoti.host.android.Logbook.log("local playlists write skipped: previous read failed")
                if (throwOnWriteFailure) throw java.io.IOException("Existing local playlists could not be read safely")
                return
            }
            if (allowOverwriteAfterReadError) {
                loaded = true
                readFailed = false
            }
            if (throwOnWriteFailure) {
                prevPlaylists = HashMap(playlists)
                prevAdditions = HashMap(additions)
            }
            change()
            if (::file.isInitialized) {
                target = file
                snapshot = write()
                seq = ++writeSeq
            } else {
                target = null
                snapshot = null
                seq = 0L
            }
        }
        if (target != null && snapshot != null) {
            val persist = java.util.concurrent.Callable<Throwable?> {
                synchronized(diskLock) {
                    if (seq < lastWrittenSeq) return@Callable null
                    val res = runCatching { com.music.spotui.data.writeTextSafely(target, snapshot) }
                    if (res.isSuccess) {
                        lastWrittenSeq = seq
                        null
                    } else {
                        val err = res.exceptionOrNull()
                        app.myspoti.host.android.Logbook.log("local playlists not saved: ${err?.message}")
                        err
                    }
                }
            }
            // All writes run on the single-threaded [io] executor so background writes can never
            // overtake a queued main-thread snapshot and land out of order.
            if (com.music.spotui.data.AppHttp.isMainThread() && !throwOnWriteFailure) {
                io.execute { persist.call() }
            } else {
                val err = io.submit(persist).get()
                if (throwOnWriteFailure && err != null) {
                    synchronized(lock) {
                        prevPlaylists?.let { playlists.clear(); playlists.putAll(it) }
                        prevAdditions?.let { additions.clear(); additions.putAll(it) }
                    }
                    throw (err as? java.io.IOException) ?: java.io.IOException("Local playlists write failed", err)
                }
            }
        }
    }

    // ── JSON ──

    private fun itemJson(i: LocalItem) = JSONObject().put("key", i.key).put("uri", i.uri).put("title", i.title)
        .put("artist", i.artist).put("album", i.album).put("duration", i.durationMs).put("art", i.artUri)

    private fun itemOf(o: JSONObject) = LocalItem(o.getString("key"), o.getString("uri"), o.optString("title"),
        o.optString("artist"), o.optString("album"), o.optLong("duration"), o.optString("art"))

    private fun items(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { runCatching { itemOf(a!!.getJSONObject(it)) }.getOrNull() }

    internal fun write(): String {
        val lists = JSONArray()
        playlists.values.forEach { p ->
            lists.put(JSONObject().put("id", p.id).put("name", p.name).put("created", p.createdAt)
                .put("items", JSONArray().apply { p.items.forEach { put(itemJson(it)) } }))
        }
        val adds = JSONObject()
        additions.forEach { (id, list) -> adds.put(id, JSONArray().apply { list.forEach { put(itemJson(it)) } }) }
        return JSONObject().put("version", VERSION).put("playlists", lists).put("additions", adds).toString()
    }

    internal fun read(text: String) {
        val o = JSONObject(text)
        if (o.optInt("version") != VERSION) return
        val lists = o.optJSONArray("playlists") ?: JSONArray()
        for (i in 0 until lists.length()) {
            val p = lists.getJSONObject(i)
            playlists[p.getString("id")] = LocalPlaylist(p.getString("id"), p.optString("name"), items(p.optJSONArray("items")), p.optLong("created"))
        }
        val adds = o.optJSONObject("additions") ?: JSONObject()
        adds.keys().forEach { id -> items(adds.optJSONArray(id)).takeIf { it.isNotEmpty() }?.let { additions[id] = it } }
    }

    /** Serializes current local playlists snapshot after ensuring disk state is loaded. */
    fun exportJson(): String = synchronized(lock) {
        ensureLoaded()
        write()
    }

    /**
     * Merges or replaces local playlists from a backup JSON snapshot.
     * Returns the count of playlists present after import.
     */
    fun importJson(text: String, replace: Boolean): Int {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return playlists.size
        if (o.optInt("version") != VERSION) return playlists.size
        val lists = o.optJSONArray("playlists") ?: JSONArray()
        val parsedLists = (0 until lists.length()).mapNotNull { i ->
            runCatching {
                val p = lists.getJSONObject(i)
                LocalPlaylist(p.getString("id"), p.optString("name"), items(p.optJSONArray("items")), p.optLong("created"))
            }.getOrNull()
        }
        val adds = o.optJSONObject("additions") ?: JSONObject()
        val parsedAdds = LinkedHashMap<String, List<LocalItem>>()
        adds.keys().forEach { id ->
            items(adds.optJSONArray(id)).takeIf { it.isNotEmpty() }?.let { parsedAdds[id] = it }
        }
        var count = 0
        update(allowOverwriteAfterReadError = replace, throwOnWriteFailure = true) {
            if (replace) {
                playlists.clear()
                additions.clear()
            }
            for (p in parsedLists) {
                val existing = playlists[p.id]
                playlists[p.id] = if (existing == null || replace) {
                    p
                } else {
                    existing.copy(items = distinctPlaylistItems(existing.items + p.items))
                }
            }
            for ((id, extra) in parsedAdds) {
                val existing = additions[id].orEmpty()
                additions[id] = if (replace) extra else distinctPlaylistItems(existing + extra)
            }
            count = playlists.size
        }
        return count
    }
}

internal fun movePlaylistItem(items: List<LocalItem>, key: String, delta: Int): List<LocalItem> {
    if (delta != -1 && delta != 1) return items
    val from = items.indexOfFirst { it.key == key }
    val to = from + delta
    if (from < 0 || to !in items.indices) return items
    return items.toMutableList().apply { add(to, removeAt(from)) }
}

internal fun distinctPlaylistItems(items: List<LocalItem>): List<LocalItem> = items.distinctBy { item ->
    val uri = Uri.parse(item.uri)
    if (uri.scheme == "myspoti-ext" && uri.authority == "track" && !uri.lastPathSegment.isNullOrBlank())
        "catalogue:${uri.lastPathSegment}"
    else item.uri.ifBlank { "occurrence:${item.key}" }
}
