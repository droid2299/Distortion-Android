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
        id = TrackIdentity.occurrenceHashOf(key),
        uri = Uri.parse(uri), title = title, artist = artist, album = album,
        durationMs = durationMs, artUri = Uri.parse(artUri),
        occurrenceKey = key,
        mediaStoreId = TrackIdentity.mediaStoreIdFromUri(uri),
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
    @Volatile private var ioThread: Thread? = null
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "local-playlists-io").apply {
            isDaemon = true
            ioThread = this
        }
    }

    val playlists: SnapshotStateMap<String, LocalPlaylist> = mutableStateMapOf()
    /** Spotify playlist id → phone files added to it on this phone. */
    val additions: SnapshotStateMap<String, List<LocalItem>> = mutableStateMapOf()

    @Volatile private var loaded = false
    @Volatile private var readFailed = false
    @Volatile private var mutationGen = 0L
    private var writeSeq = 0L
    private var lastWrittenSeq = 0L

    /** Test hooks for deterministic fault injection after snapshot and before disk write. */
    internal var diskWriterForTest: ((File, String) -> Unit)? = null
    internal var onAfterSnapshotBeforeDiskWriteForTest: ((seq: Long) -> Unit)? = null

    private class StaleGenerationException : Exception("Local playlists generation changed before commit")

    fun isReadFailed(): Boolean = readFailed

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
                playlists.clear()
                additions.clear()
                loaded = false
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

    /**
     * Thread-safe snapshot of every [LocalItem] stored across local playlists (and optionally
     * Spotify-playlist local additions) for read-only legacy occurrence hash proof.
     */
    internal fun allItemsSnapshot(includeAdditions: Boolean = true): List<LocalItem> = synchronized(lock) {
        if (BackupWriteFence.isRecoveryRequired()) return@synchronized emptyList()
        if (::file.isInitialized) ensureLoaded()
        if (readFailed) return@synchronized emptyList()
        buildList {
            playlists.values.forEach { addAll(it.items) }
            if (includeAdditions) {
                additions.values.forEach { addAll(it) }
            }
        }
    }

    /** Wait for the asynchronous disk read before answering external library browsers. */
    suspend fun awaitLoaded() = kotlinx.coroutines.withContext(Dispatchers.IO) { ensureLoaded() }

    /** Waits for any queued playlist disk writes to drain (used in tests and ordered restores). */
    internal fun flushPendingWrites() {
        drainPendingWrites()
    }

    /** Unconditionally drains queued writes on the single-threaded writer (never call while holding [lock]). */
    internal fun drainPendingWrites() {
        if (Thread.currentThread() !== ioThread) {
            io.submit {}.get()
        }
    }

    internal fun backingFile(): File? = synchronized(lock) { if (::file.isInitialized) file else null }

    internal fun reloadAfterRecovery(targetFile: File? = null) {
        drainPendingWrites()
        synchronized(diskLock) {
            synchronized(lock) {
                if (targetFile != null) file = targetFile
                playlists.clear()
                additions.clear()
                loaded = false
                readFailed = false
                mutationGen++
                ensureLoaded()
            }
        }
    }

    /** Re-initializes the backing file in tests without leaking state across cases. */
    internal fun resetForTest(targetFile: File) {
        drainPendingWrites()
        synchronized(diskLock) {
            synchronized(lock) {
                file = targetFile
                playlists.clear()
                additions.clear()
                loaded = false
                readFailed = false
                mutationGen = 0L
                writeSeq = 0L
                lastWrittenSeq = 0L
            }
        }
    }

    fun create(name: String): LocalPlaylist {
        val p = LocalPlaylist(UUID.randomUUID().toString(), name.trim(), emptyList(), System.currentTimeMillis())
        update { pl, _ -> pl[p.id] = p }
        return p
    }

    /**
     * Atomically creates a playlist with [tracks] in a single serialized write off the main thread.
     * Returns [Result.success] with the committed [LocalPlaylist] ONLY after disk persistence
     * succeeds and generation checks pass; returns [Result.failure] with no phantom ID or
     * in-memory publication on read failure, active backup fence, or disk write failure.
     */
    suspend fun createWithItems(name: String, tracks: List<LocalTrack>): Result<LocalPlaylist> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val candidate = LocalPlaylist(
                id = UUID.randomUUID().toString(),
                name = name.trim(),
                items = tracks.map(LocalItem::of),
                createdAt = System.currentTimeMillis(),
            )
            runCatching {
                commitDurable(allowOverwriteAfterReadError = false, bypassFence = false) { pl, _ ->
                    pl[candidate.id] = candidate
                    candidate
                }
            }
        }

    /**
     * Atomically renames playlist [id] to [name] off the main thread, serializing to disk before
     * publication with generation check and returning explicit failure without stale rollback.
     */
    suspend fun renameDurable(id: String, name: String): Result<LocalPlaylist> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val trimmed = name.trim()
            runCatching {
                commitDurable(allowOverwriteAfterReadError = false, bypassFence = false) { pl, _ ->
                    val existing = pl[id] ?: throw NoSuchElementException("Local playlist not found: $id")
                    val updated = existing.copy(name = trimmed)
                    pl[id] = updated
                    updated
                }
            }
        }

    fun rename(id: String, name: String) =
        update { pl, _ -> pl[id]?.let { pl[id] = it.copy(name = name.trim()) } }

    fun delete(id: String) = update { pl, _ -> pl.remove(id) }

    fun add(id: String, track: LocalTrack) =
        update { pl, _ -> pl[id]?.let { pl[id] = it.copy(items = it.items + LocalItem.of(track)) } }

    /** Adds all [tracks] to playlist [id] in a single serialized write. */
    fun addAll(id: String, tracks: List<LocalTrack>) {
        if (tracks.isEmpty()) return
        update { pl, _ ->
            pl[id]?.let { existing ->
                pl[id] = existing.copy(items = existing.items + tracks.map(LocalItem::of))
            }
        }
    }

    enum class RemovalStatus {
        REMOVED,
        SKIPPED,
        FAILED,
    }

    data class RemovalRequest(
        val playlistId: String,
        val itemKey: String,
        val expectedUri: String? = null,
        val duplicateKind: DuplicateMatchKind? = null,
    )

    data class BatchRemovalOutcome(
        val committed: Int = 0,
        val skipped: Int = 0,
        val failed: Int = 0,
    )

    private class NoOpBatchException(val skipped: Int) : RuntimeException()

    fun remove(id: String, key: String) =
        update { pl, _ -> pl[id]?.let { pl[id] = it.copy(items = it.items.filterNot { i -> i.key == key }) } }

    /**
     * Durable, verified occurrence removal for Library Hygiene:
     * - Returns [RemovalStatus.SKIPPED] without rewriting disk when the playlist or occurrence [key]
     *   is already gone or its URI identity changed since scan.
     * - Returns [RemovalStatus.FAILED] when the store is unreadable, blocked by a backup fence, or
     *   disk persistence fails.
     * - Returns [RemovalStatus.REMOVED] only after durable disk write and publication succeed.
     */
    internal fun removeVerified(id: String, key: String, expectedUri: String? = null): RemovalStatus {
        val precheck = synchronized(lock) {
            ensureLoaded()
            if (readFailed) return@synchronized RemovalStatus.FAILED
            val item = playlists[id]?.items?.firstOrNull { it.key == key }
                ?: return@synchronized RemovalStatus.SKIPPED
            if (!expectedUri.isNullOrBlank() && item.uri.trim() != expectedUri.trim()) {
                return@synchronized RemovalStatus.SKIPPED
            }
            null
        }
        if (precheck != null) return precheck
        return runCatching {
            commitDurable(allowOverwriteAfterReadError = false, bypassFence = false) { pl, _ ->
                val playlist = pl[id] ?: return@commitDurable RemovalStatus.SKIPPED
                val item = playlist.items.firstOrNull { it.key == key } ?: return@commitDurable RemovalStatus.SKIPPED
                if (!expectedUri.isNullOrBlank() && item.uri.trim() != expectedUri.trim()) {
                    return@commitDurable RemovalStatus.SKIPPED
                }
                pl[id] = playlist.copy(items = playlist.items.filterNot { it.key == key })
                RemovalStatus.REMOVED
            }
        }.getOrElse { RemovalStatus.FAILED }
    }

    /**
     * Applies a keyed removal set in AT MOST ONE serialized disk snapshot off the main thread.
     * Rechecks each occurrence's presence and optional URI identity under lock; skips absent or
     * changed rows without rewriting disk if nothing is eligible.
     */
    internal fun removeBatchVerified(
        requests: List<RemovalRequest>,
        verifiedMetadataUris: Set<String> = emptySet(),
    ): BatchRemovalOutcome {
        if (requests.isEmpty()) return BatchRemovalOutcome()
        val unreadable = synchronized(lock) {
            ensureLoaded()
            readFailed
        }
        if (unreadable) return BatchRemovalOutcome(failed = requests.size)

        return try {
            commitDurable(allowOverwriteAfterReadError = false, bypassFence = false) { pl, _ ->
                val keysToRemoveByPlaylist = LinkedHashMap<String, MutableSet<String>>()
                var committed = 0
                for ((id, group) in requests.groupBy { it.playlistId }) {
                    val playlist = pl[id] ?: continue
                    val byKey = group.associateBy { it.itemKey }
                    val retained = if (group.any { it.duplicateKind != null }) {
                        LibraryHygieneEngine.DuplicateIndex()
                    } else null
                    for (item in playlist.items) {
                        val request = byKey[item.key]
                        if (request != null &&
                            (request.expectedUri == null || item.uri.trim() == request.expectedUri.trim()) &&
                            (request.duplicateKind == null || retained?.match(item) == request.duplicateKind)
                        ) {
                            keysToRemoveByPlaylist.getOrPut(id) { HashSet() }.add(item.key)
                            committed++
                        } else {
                            retained?.keep(item, item.uri in verifiedMetadataUris)
                        }
                    }
                }
                val skipped = requests.size - committed

                if (committed == 0) {
                    throw NoOpBatchException(skipped)
                }

                for ((playlistId, removeKeys) in keysToRemoveByPlaylist) {
                    val existing = pl[playlistId] ?: continue
                    pl[playlistId] = existing.copy(items = existing.items.filterNot { it.key in removeKeys })
                }
                BatchRemovalOutcome(committed = committed, skipped = skipped, failed = 0)
            }
        } catch (noOp: NoOpBatchException) {
            BatchRemovalOutcome(committed = 0, skipped = noOp.skipped, failed = 0)
        } catch (_: Throwable) {
            BatchRemovalOutcome(committed = 0, skipped = 0, failed = requests.size)
        }
    }

    /** Moves one occurrence without affecting identical tracks elsewhere in the list. */
    fun move(id: String, key: String, delta: Int) = update { pl, _ ->
        pl[id]?.let { playlist ->
            pl[id] = playlist.copy(items = movePlaylistItem(playlist.items, key, delta))
        }
    }

    /** Explicit user action: keeps the first occurrence of each source identity. */
    fun removeDuplicates(id: String) = update { pl, _ ->
        pl[id]?.let { playlist -> pl[id] = playlist.copy(items = distinctPlaylistItems(playlist.items)) }
    }

    fun addToSpotify(playlistId: String, track: LocalTrack) =
        update { _, adds -> adds[playlistId] = adds[playlistId].orEmpty() + LocalItem.of(track) }

    fun removeFromSpotify(playlistId: String, key: String) = update { _, adds ->
        val left = adds[playlistId].orEmpty().filterNot { it.key == key }
        if (left.isEmpty()) adds.remove(playlistId) else adds[playlistId] = left
    }

    private fun <T> commitDurable(
        allowOverwriteAfterReadError: Boolean = false,
        bypassFence: Boolean = false,
        alreadyEnteredFence: Boolean = false,
        onSerialized: (String) -> Unit = {},
        change: (MutableMap<String, LocalPlaylist>, MutableMap<String, List<LocalItem>>) -> T,
    ): T {
        val enteredHere = !bypassFence && !alreadyEnteredFence
        if (enteredHere && !BackupWriteFence.tryEnterEdit()) {
            app.myspoti.host.android.Logbook.log("local playlists write refused: backup restore or recovery active")
            throw java.io.IOException("Local playlists edit refused while backup restore or recovery is active")
        }
        try {
            // Drain any previously queued async edits before taking our base snapshot.
            drainPendingWrites()
            val maxRetries = 4
            for (attempt in 0 until maxRetries) {
                val target: File?
                val snapshot: String?
                val seq: Long
                val baseGen: Long
                val nextPlaylists: LinkedHashMap<String, LocalPlaylist>
                val nextAdditions: LinkedHashMap<String, List<LocalItem>>
                val resultValue: T
                synchronized(lock) {
                    ensureLoaded()
                    if (readFailed && !allowOverwriteAfterReadError) {
                        app.myspoti.host.android.Logbook.log("local playlists write skipped: previous read failed")
                        throw java.io.IOException("Existing local playlists could not be read safely")
                    }
                    baseGen = mutationGen
                    nextPlaylists = LinkedHashMap(playlists)
                    nextAdditions = LinkedHashMap(additions)
                    resultValue = change(nextPlaylists, nextAdditions)
                    if (::file.isInitialized) {
                        target = file
                        snapshot = writeMaps(nextPlaylists, nextAdditions)
                        seq = ++writeSeq
                    } else {
                        target = null
                        snapshot = null
                        seq = 0L
                    }
                }
                if (snapshot != null) onSerialized(snapshot)
                if (target == null || snapshot == null) {
                    val published = synchronized(diskLock) {
                        synchronized(lock) {
                            if (mutationGen != baseGen) {
                                false
                            } else {
                                if (allowOverwriteAfterReadError) {
                                    loaded = true
                                    readFailed = false
                                }
                                playlists.clear()
                                playlists.putAll(nextPlaylists)
                                additions.clear()
                                additions.putAll(nextAdditions)
                                mutationGen++
                                true
                            }
                        }
                    }
                    if (published) return resultValue
                    continue
                }

                onAfterSnapshotBeforeDiskWriteForTest?.invoke(seq)

                // Disk write and in-memory publication execute atomically under diskLock -> lock so two
                // concurrent commits sharing baseGen can never overwrite each other on disk or diverge.
                val persist = java.util.concurrent.Callable<Result<Unit>> {
                    synchronized(diskLock) {
                        val currentGen = synchronized(lock) { mutationGen }
                        if (currentGen != baseGen || seq < lastWrittenSeq) {
                            return@Callable Result.failure(StaleGenerationException())
                        }
                        val res = runCatching {
                            val customWriter = diskWriterForTest
                            if (customWriter != null) {
                                customWriter(target, snapshot)
                            } else {
                                com.music.spotui.data.writeTextSafely(target, snapshot)
                            }
                        }
                        if (res.isFailure) {
                            val err = res.exceptionOrNull()!!
                            app.myspoti.host.android.Logbook.log("local playlists not saved: ${err.message}")
                            return@Callable Result.failure(err)
                        }
                        val published = synchronized(lock) {
                            if (mutationGen != baseGen) {
                                false
                            } else {
                                if (allowOverwriteAfterReadError) {
                                    loaded = true
                                    readFailed = false
                                }
                                playlists.clear()
                                playlists.putAll(nextPlaylists)
                                additions.clear()
                                additions.putAll(nextAdditions)
                                mutationGen++
                                lastWrittenSeq = seq
                                true
                            }
                        }
                        if (!published) {
                            return@Callable Result.failure(StaleGenerationException())
                        }
                        Result.success(Unit)
                    }
                }

                val writeOutcome = if (Thread.currentThread() === ioThread) {
                    persist.call()
                } else {
                    io.submit(persist).get()
                }

                if (writeOutcome.isSuccess) {
                    return resultValue
                }
                val err = writeOutcome.exceptionOrNull()
                if (err is StaleGenerationException) {
                    // Newer generation already committed; drain any queued main-thread write and retry
                    // cleanly on top of latest state without stale rollback.
                    drainPendingWrites()
                    continue
                }
                throw (err as? java.io.IOException) ?: java.io.IOException("Local playlists write failed", err)
            }
            throw java.io.IOException("Local playlists concurrent modification prevented durable commit")
        } finally {
            if (enteredHere) BackupWriteFence.exitEdit()
        }
    }

    private fun update(
        allowOverwriteAfterReadError: Boolean = false,
        throwOnWriteFailure: Boolean = false,
        bypassFence: Boolean = false,
        change: (MutableMap<String, LocalPlaylist>, MutableMap<String, List<LocalItem>>) -> Unit,
    ) {
        // Off the main thread (or whenever callers require durability errors), serialize and verify
        // disk persistence atomically before publishing to in-memory state.
        if (!com.music.spotui.data.AppHttp.isMainThread() || throwOnWriteFailure) {
            val outcome = runCatching {
                commitDurable(
                    allowOverwriteAfterReadError = allowOverwriteAfterReadError,
                    bypassFence = bypassFence,
                    change = change,
                )
            }
            if (throwOnWriteFailure && outcome.isFailure) {
                val err = outcome.exceptionOrNull()
                throw (err as? java.io.IOException) ?: java.io.IOException("Local playlists write failed", err)
            }
            return
        }

        // Legacy main-thread UI helpers (create/rename/add/remove/move/delete) preserve immediate
        // synchronous SnapshotStateMap visibility for callers that navigate right away, while
        // serializing into temporary maps before publication, bumping mutationGen so concurrent
        // durable writes never overwrite them, and never performing stale rollbacks on disk errors.
        if (!bypassFence && !BackupWriteFence.tryEnterEdit()) {
            app.myspoti.host.android.Logbook.log("local playlists write refused: backup restore or recovery active")
            return
        }
        var dispatchedAsync = false
        try {
            val target: File?
            val snapshot: String?
            val seq: Long
            synchronized(lock) {
                ensureLoaded()
                if (readFailed && !allowOverwriteAfterReadError) {
                    app.myspoti.host.android.Logbook.log("local playlists write skipped: previous read failed")
                    return
                }
                val nextPlaylists = LinkedHashMap(playlists)
                val nextAdditions = LinkedHashMap(additions)
                change(nextPlaylists, nextAdditions)
                if (::file.isInitialized) {
                    target = file
                    snapshot = writeMaps(nextPlaylists, nextAdditions)
                    seq = ++writeSeq
                } else {
                    target = null
                    snapshot = null
                    seq = 0L
                }
                if (allowOverwriteAfterReadError) {
                    loaded = true
                    readFailed = false
                }
                playlists.clear()
                playlists.putAll(nextPlaylists)
                additions.clear()
                additions.putAll(nextAdditions)
                mutationGen++
            }
            if (target != null && snapshot != null) {
                io.execute {
                    try {
                        synchronized(diskLock) {
                            if (seq < lastWrittenSeq) return@synchronized
                            val res = runCatching {
                                val customWriter = diskWriterForTest
                                if (customWriter != null) customWriter(target, snapshot)
                                else com.music.spotui.data.writeTextSafely(target, snapshot)
                            }
                            if (res.isSuccess) {
                                lastWrittenSeq = seq
                            } else {
                                app.myspoti.host.android.Logbook.log("local playlists not saved: ${res.exceptionOrNull()?.message}")
                            }
                        }
                    } finally {
                        if (!bypassFence) BackupWriteFence.exitEdit()
                    }
                }
                dispatchedAsync = true
            }
        } finally {
            if (!bypassFence && !dispatchedAsync) BackupWriteFence.exitEdit()
        }
    }

    // ── JSON ──

    private fun itemJson(i: LocalItem) = JSONObject().put("key", i.key).put("uri", i.uri).put("title", i.title)
        .put("artist", i.artist).put("album", i.album).put("duration", i.durationMs).put("art", i.artUri)

    private fun writeMaps(
        plMap: Map<String, LocalPlaylist>,
        addMap: Map<String, List<LocalItem>>,
        includeAdditions: Boolean = true,
    ): String {
        val lists = JSONArray()
        plMap.values.forEach { p ->
            lists.put(JSONObject().put("id", p.id).put("name", p.name).put("created", p.createdAt)
                .put("items", JSONArray().apply { p.items.forEach { put(itemJson(it)) } }))
        }
        val adds = JSONObject()
        if (includeAdditions) {
            addMap.forEach { (id, list) -> adds.put(id, JSONArray().apply { list.forEach { put(itemJson(it)) } }) }
        }
        return JSONObject().put("version", VERSION).put("playlists", lists).put("additions", adds).toString()
    }

    internal fun write(includeAdditions: Boolean = true): String = writeMaps(playlists, additions, includeAdditions)

    /**
     * Parses the complete document into temporary maps and refuses unsupported versions (e.g. != 1)
     * or partially invalid schemas before mutating live in-memory maps.
     */
    internal fun read(text: String) {
        val parsed = parseStrict(text)
        val tmpPlaylists = LinkedHashMap<String, LocalPlaylist>(parsed.playlists.size)
        for (p in parsed.playlists) {
            tmpPlaylists[p.id] = p
        }
        val tmpAdditions = LinkedHashMap<String, List<LocalItem>>(parsed.additions.size)
        for ((id, list) in parsed.additions) {
            if (list.isNotEmpty()) tmpAdditions[id] = list
        }
        playlists.clear()
        playlists.putAll(tmpPlaylists)
        additions.clear()
        additions.putAll(tmpAdditions)
    }

    /** Serializes current local playlists snapshot after ensuring disk state is loaded. */
    fun exportJson(includeAdditions: Boolean = true): String = synchronized(lock) {
        if (BackupWriteFence.isRecoveryRequired()) {
            throw java.io.IOException("Local playlists unavailable while backup recovery is required")
        }
        ensureLoaded()
        if (readFailed) {
            throw java.io.IOException("Existing local playlists could not be read safely")
        }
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

        val ids = HashSet<String>()
        val parsedLists = ArrayList<LocalPlaylist>(lists.length())
        for (i in 0 until lists.length()) {
            val p = lists.opt(i) as? JSONObject
                ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists' at row $i (total ${lists.length()} rows): expected JSON object")
            val id = (p.opt("id") as? String)?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Invalid backup section 'localPlaylists' at row $i (total ${lists.length()} rows): missing or blank 'id'")
            require(ids.add(id)) { "Invalid backup section 'localPlaylists' at row $i: duplicate playlist id" }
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
            val keys = HashSet<String>()
            for (j in 0 until itemsArr.length()) {
                val item = parseItemStrict(itemsArr.opt(j), "localPlaylists", i, lists.length(), j)
                require(keys.add(item.key)) {
                    "Invalid backup section 'localPlaylists' at row $i: duplicate occurrence key at item $j"
                }
                parsedItems += item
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
                val keys = HashSet<String>()
                for (j in 0 until arr.length()) {
                    val item = parseItemStrict(arr.opt(j), "localPlaylists.additions", addRow, addCount, j)
                    require(keys.add(item.key)) {
                        "Invalid backup section 'localPlaylists.additions' at row $addRow: duplicate occurrence key at item $j"
                    }
                    list += item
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
        onSerialized: (String) -> Unit = {},
    ): Int = commitDurable(
        onSerialized = onSerialized,
        allowOverwriteAfterReadError = replacePlaylists || replaceAdditions,
        bypassFence = bypassFence,
    ) { pl, adds ->
        if (replacePlaylists) {
            pl.clear()
        }
        if (importAdditions && replaceAdditions) {
            adds.clear()
        }
        for (p in parsed.playlists) {
            val existing = pl[p.id]
            pl[p.id] = if (existing == null || replacePlaylists) {
                p.copy(items = mergeItemsByOccurrenceKey(emptyList(), p.items))
            } else {
                existing.copy(items = mergeItemsByOccurrenceKey(existing.items, p.items))
            }
        }
        if (importAdditions) {
            for ((id, extra) in parsed.additions) {
                val existing = adds[id].orEmpty()
                adds[id] = if (replaceAdditions) {
                    mergeItemsByOccurrenceKey(emptyList(), extra)
                } else {
                    mergeItemsByOccurrenceKey(existing, extra)
                }
            }
        }
        pl.size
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
