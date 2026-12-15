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
    private const val MAX_PLAYLISTS = 5_000
    private const val MAX_ITEMS_PER_LIST = 50_000

    internal data class ParsedBackup(
        val playlists: List<LocalPlaylist>,
        val additions: Map<String, List<LocalItem>>,
    )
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
        if (BackupWriteFence.isRecoveryRequired()) {
            synchronized(lock) {
                playlists.clear()
                additions.clear()
                loaded = false
            }
            return
        }
        if (loaded) return
        synchronized(lock) {
            if (BackupWriteFence.isRecoveryRequired()) {
                playlists.clear()
                additions.clear()
                loaded = false
                return
            }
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

    internal fun clearInMemoryForRecoveryBlock() = synchronized(lock) {
        playlists.clear()
        additions.clear()
        loaded = false
    }

    /** Newest first. Returns empty while recovery of an uncertain restore transaction is pending. */
    fun list(): List<LocalPlaylist> {
        if (BackupWriteFence.isRecoveryRequired()) return emptyList()
        return playlists.values.sortedByDescending { it.createdAt }
    }

    /** Wait for the asynchronous disk read before answering external library browsers. */
    suspend fun awaitLoaded() = kotlinx.coroutines.withContext(Dispatchers.IO) { ensureLoaded() }

    /** Waits for any queued playlist disk writes to drain (used in tests and ordered restores). */
    internal fun flushPendingWrites() {
        if (!com.music.spotui.data.AppHttp.isMainThread()) {
            io.submit {}.get()
        }
    }

    /** Unconditionally drains queued writes on the single-threaded writer (never call while holding [lock]). */
    internal fun drainPendingWrites() {
        io.submit {}.get()
    }

    internal fun backingFile(): File? = synchronized(lock) { if (::file.isInitialized) file else null }

    internal fun reloadAfterRecovery(targetFile: File? = null) {
        drainPendingWrites()
        synchronized(lock) {
            if (targetFile != null) file = targetFile
            playlists.clear()
            additions.clear()
            loaded = false
            readFailed = false
            ensureLoaded()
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
        bypassFence: Boolean = false,
        change: () -> Unit,
    ) {
        if (!bypassFence && !BackupWriteFence.tryEnterEdit()) {
            app.myspoti.host.android.Logbook.log("local playlists write refused: backup restore or recovery active")
            if (throwOnWriteFailure) {
                throw java.io.IOException("Local playlists edit refused while backup restore or recovery is active")
            }
            return
        }
        try {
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
        } finally {
            if (!bypassFence) BackupWriteFence.exitEdit()
        }
    }

    // ── JSON ──

    private fun itemJson(i: LocalItem) = JSONObject().put("key", i.key).put("uri", i.uri).put("title", i.title)
        .put("artist", i.artist).put("album", i.album).put("duration", i.durationMs).put("art", i.artUri)

    private fun itemOf(o: JSONObject) = LocalItem(o.getString("key"), o.getString("uri"), o.optString("title"),
        o.optString("artist"), o.optString("album"), o.optLong("duration"), o.optString("art"))

    private fun items(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { runCatching { itemOf(a!!.getJSONObject(it)) }.getOrNull() }

    internal fun write(includeAdditions: Boolean = true): String {
        val lists = JSONArray()
        playlists.values.forEach { p ->
            lists.put(JSONObject().put("id", p.id).put("name", p.name).put("created", p.createdAt)
                .put("items", JSONArray().apply { p.items.forEach { put(itemJson(it)) } }))
        }
        val adds = JSONObject()
        if (includeAdditions) {
            additions.forEach { (id, list) -> adds.put(id, JSONArray().apply { list.forEach { put(itemJson(it)) } }) }
        }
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
    fun exportJson(includeAdditions: Boolean = true): String = synchronized(lock) {
        if (BackupWriteFence.isRecoveryRequired()) {
            throw java.io.IOException("Local playlists unavailable while backup recovery is required")
        }
        ensureLoaded()
        write(includeAdditions = includeAdditions)
    }

    /**
     * Strictly decodes and validates a local playlists backup document into immutable values before
     * any store mutation. Rejects unknown schema versions, missing required arrays, and malformed
     * nested playlist or track records with section and row count diagnostics.
     */
    internal fun parseStrict(text: String): ParsedBackup {
        val o = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid backup section 'localPlaylists': malformed JSON object", e)
        }
        val versionRaw = o.opt("version")
        if (versionRaw !is Int || versionRaw != VERSION) {
            throw IllegalArgumentException(
                "Invalid backup section 'localPlaylists': unsupported schema version '$versionRaw' (expected $VERSION)",
            )
        }
        val allowedRootKeys = setOf("version", "playlists", "additions")
        val rootKeys = o.keys()
        while (rootKeys.hasNext()) {
            val k = rootKeys.next()
            if (k !in allowedRootKeys) {
                throw IllegalArgumentException("Invalid backup section 'localPlaylists': unknown schema field '$k'")
            }
        }
        val lists = o.opt("playlists") as? JSONArray
            ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists': missing or non-array 'playlists'")
        if (lists.length() > MAX_PLAYLISTS) {
            throw IllegalArgumentException(
                "Invalid backup section 'localPlaylists' (total ${lists.length()} rows): exceeds limit $MAX_PLAYLISTS",
            )
        }

        fun parseItemStrict(raw: Any?, section: String, row: Int, total: Int, itemIdx: Int): LocalItem {
            val itemObj = raw as? JSONObject
                ?: throw IllegalArgumentException("Invalid backup section '$section' at row $row (total $total rows): item $itemIdx is not a JSON object")
            val key = (itemObj.opt("key") as? String)?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Invalid backup section '$section' at row $row (total $total rows): item $itemIdx missing or blank 'key'")
            val uri = (itemObj.opt("uri") as? String)?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Invalid backup section '$section' at row $row (total $total rows): item $itemIdx missing or blank 'uri'")
            fun optStr(field: String): String {
                if (!itemObj.has(field) || itemObj.isNull(field)) return ""
                return itemObj.opt(field) as? String
                    ?: throw IllegalArgumentException("Invalid backup section '$section' at row $row (total $total rows): item $itemIdx non-string '$field'")
            }
            val duration = if (!itemObj.has("duration") || itemObj.isNull("duration")) {
                0L
            } else {
                val n = itemObj.opt("duration") as? Number
                    ?: throw IllegalArgumentException("Invalid backup section '$section' at row $row (total $total rows): item $itemIdx non-numeric 'duration'")
                n.toLong().also {
                    if (it < 0L) throw IllegalArgumentException("Invalid backup section '$section' at row $row (total $total rows): item $itemIdx negative 'duration'")
                }
            }
            return LocalItem(
                key = key,
                uri = uri,
                title = optStr("title"),
                artist = optStr("artist"),
                album = optStr("album"),
                durationMs = duration,
                artUri = optStr("art"),
            )
        }

        val parsedLists = ArrayList<LocalPlaylist>(lists.length())
        for (i in 0 until lists.length()) {
            val p = lists.opt(i) as? JSONObject
                ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists' at row $i (total ${lists.length()} rows): expected JSON object")
            val id = (p.opt("id") as? String)?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists' at row $i (total ${lists.length()} rows): missing or blank 'id'")
            val name = if (!p.has("name") || p.isNull("name")) "" else {
                p.opt("name") as? String
                    ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists' at row $i (total ${lists.length()} rows): non-string 'name'")
            }
            val created = if (!p.has("created") || p.isNull("created")) 0L else {
                val n = p.opt("created") as? Number
                    ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists' at row $i (total ${lists.length()} rows): non-numeric 'created'")
                n.toLong().also {
                    if (it < 0L) throw IllegalArgumentException("Invalid backup section 'localPlaylists' at row $i (total ${lists.length()} rows): negative 'created'")
                }
            }
            val itemsArr = p.opt("items") as? JSONArray
                ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists' at row $i (total ${lists.length()} rows): missing or non-array 'items'")
            if (itemsArr.length() > MAX_ITEMS_PER_LIST) {
                throw IllegalArgumentException(
                    "Invalid backup section 'localPlaylists' at row $i (total ${lists.length()} rows): item count ${itemsArr.length()} exceeds limit $MAX_ITEMS_PER_LIST",
                )
            }
            val parsedItems = ArrayList<LocalItem>(itemsArr.length())
            for (j in 0 until itemsArr.length()) {
                parsedItems += parseItemStrict(itemsArr.opt(j), "localPlaylists", i, lists.length(), j)
            }
            parsedLists += LocalPlaylist(id, name, parsedItems, created)
        }

        val parsedAdds = LinkedHashMap<String, List<LocalItem>>()
        if (o.has("additions") && !o.isNull("additions")) {
            val adds = o.opt("additions") as? JSONObject
                ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists.additions': expected JSON object")
            val addCount = adds.length()
            if (addCount > MAX_PLAYLISTS) {
                throw IllegalArgumentException("Invalid backup section 'localPlaylists.additions' (total $addCount rows): exceeds limit $MAX_PLAYLISTS")
            }
            var addRow = 0
            val addKeys = adds.keys()
            while (addKeys.hasNext()) {
                val playlistId = addKeys.next()
                if (playlistId.isBlank()) {
                    throw IllegalArgumentException("Invalid backup section 'localPlaylists.additions' at row $addRow (total $addCount rows): blank playlist id")
                }
                val arr = adds.opt(playlistId) as? JSONArray
                    ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists.additions' at row $addRow (total $addCount rows): expected JSON array")
                if (arr.length() > MAX_ITEMS_PER_LIST) {
                    throw IllegalArgumentException("Invalid backup section 'localPlaylists.additions' at row $addRow (total $addCount rows): item count exceeds limit")
                }
                val list = ArrayList<LocalItem>(arr.length())
                for (j in 0 until arr.length()) {
                    list += parseItemStrict(arr.opt(j), "localPlaylists.additions", addRow, addCount, j)
                }
                if (list.isNotEmpty()) parsedAdds[playlistId] = list
                addRow++
            }
        }
        return ParsedBackup(parsedLists, parsedAdds)
    }

    /**
     * Applies an already-validated [ParsedBackup] snapshot.
     *
     * Shared merges deduplicate strictly by occurrence [LocalItem.key] so intentional repeated URIs
     * survive while repeat imports add nothing. [importAdditions] and [replaceAdditions] allow guest
     * restores to leave Spotify playlist additions (and unscoped legacy additions) untouched.
     */
    internal fun applyParsed(
        parsed: ParsedBackup,
        replace: Boolean,
        bypassFence: Boolean = false,
        replacePlaylists: Boolean = replace,
        replaceAdditions: Boolean = replace,
        importAdditions: Boolean = true,
    ): Int {
        var count = 0
        update(
            allowOverwriteAfterReadError = replacePlaylists || replaceAdditions,
            throwOnWriteFailure = true,
            bypassFence = bypassFence,
        ) {
            if (replacePlaylists) {
                playlists.clear()
            }
            if (importAdditions && replaceAdditions) {
                additions.clear()
            }
            for (p in parsed.playlists) {
                val existing = playlists[p.id]
                playlists[p.id] = if (existing == null || replacePlaylists) {
                    p.copy(items = mergeItemsByOccurrenceKey(emptyList(), p.items))
                } else {
                    existing.copy(items = mergeItemsByOccurrenceKey(existing.items, p.items))
                }
            }
            if (importAdditions) {
                for ((id, extra) in parsed.additions) {
                    val existing = additions[id].orEmpty()
                    additions[id] = if (replaceAdditions) {
                        mergeItemsByOccurrenceKey(emptyList(), extra)
                    } else {
                        mergeItemsByOccurrenceKey(existing, extra)
                    }
                }
            }
            count = playlists.size
        }
        return count
    }

    /**
     * Strictly validates then merges or replaces local playlists from a backup JSON snapshot.
     * Returns the count of playlists present after import.
     */
    fun importJson(text: String, replace: Boolean): Int = applyParsed(parseStrict(text), replace)
}

internal fun movePlaylistItem(items: List<LocalItem>, key: String, delta: Int): List<LocalItem> {
    if (delta != -1 && delta != 1) return items
    val from = items.indexOfFirst { it.key == key }
    val to = from + delta
    if (from < 0 || to !in items.indices) return items
    return items.toMutableList().apply { add(to, removeAt(from)) }
}

internal fun mergeItemsByOccurrenceKey(existing: List<LocalItem>, incoming: List<LocalItem>): List<LocalItem> {
    val seenKeys = existing.mapTo(HashSet(existing.size)) { it.key }
    val merged = ArrayList<LocalItem>(existing.size + incoming.size)
    merged.addAll(existing)
    for (item in incoming) {
        if (seenKeys.add(item.key)) merged.add(item)
    }
    return merged
}

internal fun distinctPlaylistItems(items: List<LocalItem>): List<LocalItem> = items.distinctBy { item ->
    val uri = Uri.parse(item.uri)
    if (uri.scheme == "myspoti-ext" && uri.authority == "track" && !uri.lastPathSegment.isNullOrBlank())
        "catalogue:${uri.lastPathSegment}"
    else item.uri.ifBlank { "occurrence:${item.key}" }
}
