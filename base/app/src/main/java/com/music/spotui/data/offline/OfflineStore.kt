package com.music.spotui.data.offline

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A song kept for offline listening, in the app's private storage. */
data class OfflineTrack(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String,
    val durationMs: Long,
    val coverUrl: String,
    /** Audio file name in [OfflineStore]'s audio folder. */
    val file: String,
    /** Cover file name in the covers folder, empty when it could not be fetched. */
    val cover: String,
    /** Where the audio came from (the download-source extension's provider, or "podcast"). */
    val source: String,
    /** The extension found the file by the song's ISRC (older downloads: checked against a preview). */
    val verified: Boolean,
    val bytes: Long,
    val addedAt: Long,
    /**
     * Music or podcast episode. Entries written before this field existed are music, so an
     * older index stays valid (and its files are not swept as strays).
     */
    val kind: String = KIND_MUSIC,
    /**
     * The id of the download-source extension that supplied the file. Null when unknown: a
     * podcast episode, or a download made before this field existed.
     */
    val providerId: String? = null,
    /**
     * The download-source extension's own quality setting when the file was fetched
     * ("Quality: FLAC", manifest `role: quality`), for Stats for nerds; null without one.
     */
    val extensionQuality: String? = null,
    val automaticFavorite: Boolean = false,
) {
    val isEpisode: Boolean get() = kind == KIND_PODCAST

    fun toJson(): JSONObject = JSONObject()
        .put("id", trackId).put("title", title).put("artist", artist).put("album", album)
        .put("albumId", albumId).put("duration", durationMs).put("coverUrl", coverUrl)
        .put("file", file).put("cover", cover).put("source", source).put("verified", verified)
        .put("bytes", bytes).put("added", addedAt).put("kind", kind)
        .apply { if (automaticFavorite) put("automaticFavorite", true) }
        .apply { providerId?.let { put("providerId", it) } }
        .apply { extensionQuality?.let { put("extQuality", it) } }

    companion object {
        const val KIND_MUSIC = "MUSIC"
        const val KIND_PODCAST = "PODCAST"

        fun fromJson(o: JSONObject) = OfflineTrack(
            trackId = o.getString("id"), title = o.optString("title"), artist = o.optString("artist"),
            album = o.optString("album"), albumId = o.optString("albumId"), durationMs = o.optLong("duration"),
            coverUrl = o.optString("coverUrl"), file = o.getString("file"), cover = o.optString("cover"),
            source = o.optString("source"), verified = o.optBoolean("verified"), bytes = o.optLong("bytes"),
            addedAt = o.optLong("added"),
            // Absent in an index written before podcasts: those entries are all music.
            kind = o.optString("kind").ifBlank { KIND_MUSIC },
            // Absent in an index written before it was kept: unknown.
            providerId = o.optString("providerId").ifBlank { null },
            extensionQuality = o.optString("extQuality").ifBlank { null },
            automaticFavorite = o.optBoolean("automaticFavorite"),
        )
    }
}

/** Where a download stands, for the badges and buttons. */
sealed interface OfflineStatus {
    data object Queued : OfflineStatus
    /** [progress] 0..1, or -1 while the source is looked up / checked. */
    data class Downloading(val progress: Float) : OfflineStatus
    data object Done : OfflineStatus
    /** No recording that matches the Spotify track was found. */
    data object Unavailable : OfflineStatus
    /** Network or storage error: can be tried again. */
    data object Failed : OfflineStatus
}

/**
 * Downloaded songs. Files live in the app's private storage (filesDir/offline), so
 * only Myspoti plays them: they are not in the phone's Music folder or MediaStore.
 */
object OfflineStore {
    private lateinit var root: File
    private val lock = Any()
    private val diskLock = Any()
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "offline-store-io").apply { isDaemon = true }
    }
    @Volatile private var initFuture: java.util.concurrent.Future<*>? = null
    @Volatile private var indexReadHealthy: Boolean = true

    /** True only when the primary download index was read completely (or no index exists yet). */
    fun isIndexHealthy(): Boolean = indexReadHealthy

    /** Downloaded songs by Spotify track id; every screen reads this. */
    val tracks: SnapshotStateMap<String, OfflineTrack> = mutableStateMapOf()
    /** Songs in the download queue, or whose last attempt did not succeed. */
    val status: SnapshotStateMap<String, OfflineStatus> = mutableStateMapOf()
    /** The download sources a [OfflineStatus.Failed] song waits for (not answering, inactive, still starting), by track id. */
    val notAnswering: SnapshotStateMap<String, String> = mutableStateMapOf()

    fun init(context: Context) {
        if (::root.isInitialized) return
        val app = context.applicationContext
        val dir = File(app.filesDir, "offline")
        root = dir
        val start = moves
        // Load and sweep off the main thread so Application.onCreate() never blocks on disk I/O.
        initFuture = io.submit {
            val plain = load(dir)
            // Songs downloaded before encryption existed: encrypted once, in the background. One file at a
            // time under [folderLock], and not after the folder was moved (another account's in its place,
            // where a file of the same name would be read as this one's): what is left goes at the next launch.
            if (plain.isNotEmpty()) Thread {
                for (f in plain) {
                    val done = synchronized(folderLock) {
                        if (moves != start) return@synchronized false
                        runCatching { OfflineCrypto.encryptInPlace(app, f) }
                            .onFailure { android.util.Log.w("Offline", "could not encrypt ${f.name}: ${it.message}") }
                        true
                    }
                    if (!done) break
                }
            }.apply { name = "offline-encrypt"; priority = Thread.MIN_PRIORITY }.start()
        }
    }

    /** Waits for the asynchronous startup load to complete (call from background threads/coroutines). */
    suspend fun awaitLoaded() {
        val f = initFuture ?: return
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { f.get() } }
    }

    /** Held while a downloaded file is encrypted in place, and while the downloads folder is moved. */
    private val folderLock = Any()
    /** How many times the downloads folder was moved (see [moving]). */
    @Volatile private var moves = 0

    /** Runs [block], which moves the downloads folder (OfflineAccounts), never during a file's encryption. */
    internal fun <T> moving(block: () -> T): T = synchronized(folderLock) {
        runCatching { io.submit {}.get() }
        moves++
        block()
    }

    /** Reads the downloads folder again: another account's downloads were put in its place. */
    fun reopen(context: Context) {
        val dir = File(context.applicationContext.filesDir, "offline")
        status.clear()
        if (com.music.spotui.data.AppHttp.isMainThread()) {
            initFuture = io.submit { load(dir) }
        } else {
            load(dir)
        }
    }

    /** Reads the downloads in [dir] into [tracks]; returns the audio files of the songs found. */
    internal fun load(dir: File): List<File> = synchronized(diskLock) {
        root = dir
        audioDir.mkdirs(); coverDir.mkdirs()
        // The index lists only finished files; anything else in the folders is a leftover.
        // An index that cannot be read fully is never trusted to delete anything: the last
        // good copy is used instead, and if that fails too the files are all kept. Only the
        // index itself, read in full, sweeps leftovers: the last good copy is older and lacks
        // the songs added since, so with it (or with no index) the files it does not list are
        // moved to the recovered folder, which nothing deletes, rather than swept by a later load.
        val read = readIndex(indexFile) ?: run {
            if (indexFile.exists()) {
                runCatching { indexFile.copyTo(File(root, "index.corrupt-${System.currentTimeMillis()}.json"), overwrite = true) }
                runCatching { android.util.Log.w("Offline", "download index unreadable; using the backup, no file deleted") }
            }
            readIndex(backupFile)
        }
        val primaryIndexPresent = indexFile.exists()
        val backupIndexPresent = backupFile.exists()
        indexReadHealthy = when {
            !primaryIndexPresent && !backupIndexPresent -> true
            read != null && read.complete && read.file == indexFile -> true
            else -> false
        }
        val list = read?.tracks.orEmpty()
        val kept = list.filter { File(audioDir, it.file).isFile }
        val snapshotJson = synchronized(lock) {
            tracks.clear()
            kept.forEach { tracks[it.trackId] = it }
            snapshotIndexJson()
        }
        val names = kept.map { it.file }.toSet()
        val covers = kept.map { it.cover }.toSet()
        if (read != null && read.complete && read.file == indexFile) {
            if (kept.size != list.size) persistIndex(dir, snapshotJson)
            audioDir.listFiles()?.forEach { if (it.name !in names) it.delete() }
            coverDir.listFiles()?.forEach { if (it.name !in covers) it.delete() }
            val lyrics = kept.map { lyricsName(it.trackId) }.toSet()
            lyricsDir.listFiles()?.forEach { if (it.name !in lyrics) it.delete() }
            pendingDeletesFile.delete()
        } else {
            val aside = keepAside(audioDir, names, File(recoveredDir, "audio")) + keepAside(coverDir, covers, File(recoveredDir, "covers"))
            if (aside > 0) runCatching { app.myspoti.host.android.Logbook.log("offline: download index not read in full; $aside files the index does not list kept in ${recoveredDir.name}/") }
            if (read != null && read.complete) persistIndex(dir, snapshotJson)
        }
        kept.map { File(audioDir, it.file) }
    }

    /**
     * Moves the files of [from] not in [listed] to [to], under another name when one is in the way;
     * returns how many. A file that cannot be moved stays where it is.
     */
    private fun keepAside(from: File, listed: Set<String>, to: File): Int =
        from.listFiles()?.filter { it.name !in listed }?.count { f ->
            to.mkdirs()
            val target = File(to, f.name).takeUnless { it.exists() } ?: File(to, "${System.currentTimeMillis()}-${f.name}")
            f.renameTo(target)
        } ?: 0

    val audioDir: File get() = File(root, "audio")
    val coverDir: File get() = File(root, "covers")
    /** The lyrics kept with the downloaded songs (see LyricsApi.keepForOffline), one file each. */
    private val lyricsDir: File get() = File(root, "lyrics")
    private fun lyricsName(trackId: String) = "$trackId.json"

    /** Where [trackId]'s lyrics are kept with its download; null for no id, one unfit for a file name, or before [init]. */
    fun lyricsFile(trackId: String): File? =
        if (!::root.isInitialized || !trackId.matches(SAFE_ID)) null else File(lyricsDir, lyricsName(trackId))

    private val SAFE_ID = Regex("[A-Za-z0-9]{1,64}")
    private val indexFile: File get() = File(root, "index.json")
    /** The index before the last write, the fallback when [indexFile] is damaged. */
    private val backupFile: File get() = File(root, "index.json.bak")
    /** Files an index read only in part (or its older copy) did not list: kept, never swept. */
    internal val recoveredDir: File get() = File(root, "recovered")
    internal val pendingFile: File get() = File(root, "pending.json")
    /** Recoverable pending file removals written before batch deletion so reopen reconciles cleanly. */
    internal val pendingDeletesFile: File get() = File(root, "pending-deletes.json")
    /** The podcast queue: kept apart so a restart resumes episodes without touching music. */
    internal val podcastPendingFile: File get() = File(root, "podcasts-pending.json")
    val tmpDir: File get() = File(root, "tmp").apply { mkdirs() }

    fun isDownloaded(trackId: String) = trackId.isNotBlank() && tracks.containsKey(trackId)

    /** What the UI shows for a track: downloaded, in the queue, failed… or nothing. */
    fun statusOf(trackId: String): OfflineStatus? =
        if (isDownloaded(trackId)) OfflineStatus.Done else status[trackId]

    fun add(t: OfflineTrack) {
        val (dir, json) = synchronized(lock) {
            tracks[t.trackId] = t
            status.remove(t.trackId)
            root to snapshotIndexJson()
        }
        scheduleDisk { persistIndex(dir, json) }
    }

    enum class RemovalStatus {
        REMOVED,
        SKIPPED,
        FAILED,
    }

    data class RemovalOutcome(
        val status: RemovalStatus,
        val reclaimedBytes: Long = 0L,
    )

    data class RemovalRequest(
        val trackId: String,
        val expectedAddedAt: Long? = null,
        val expectedFile: String? = null,
    )

    data class BatchRemovalOutcome(
        val committed: Int = 0,
        val skipped: Int = 0,
        val failed: Int = 0,
        val actualReclaimedBytes: Long = 0L,
        val cancelled: Boolean = false,
    )

    /** Test hooks for deterministic fault injection in verified download removal. */
    internal var indexWriterForTest: ((File, String) -> Unit)? = null
    internal var deleteFileForTest: ((File) -> Boolean)? = null

    fun remove(trackId: String) {
        val (t, dir, json, lyrics) = synchronized(lock) {
            val removed = tracks.remove(trackId) ?: return
            Quad(removed, root, snapshotIndexJson(), lyricsFile(trackId))
        }
        scheduleDisk {
            File(File(dir, "audio"), t.file).delete()
            if (t.cover.isNotBlank()) File(File(dir, "covers"), t.cover).delete()
            lyrics?.delete()
            persistIndex(dir, json)
        }
        deleted(listOf(t))
    }

    /**
     * Durable, verified download removal for Library Hygiene:
     * - Rechecks track presence and download identity ([expectedAddedAt], [expectedFile]) under lock
     *   so a redownloaded replacement or already-removed entry is [RemovalStatus.SKIPPED] untouched.
     * - Persists and re-verifies `index.json` BEFORE deleting audio bytes so a failed index write
     *   returns [RemovalStatus.FAILED] with zero data loss.
     * - Counts [RemovalOutcome.reclaimedBytes] strictly from files verified deleted on disk.
     */
    internal fun removeVerified(
        trackId: String,
        expectedAddedAt: Long? = null,
        expectedFile: String? = null,
    ): RemovalOutcome {
        if (!::root.isInitialized || !isIndexHealthy()) {
            return RemovalOutcome(RemovalStatus.FAILED)
        }
        val removedTrack: OfflineTrack
        val reclaimedBytes: Long
        synchronized(diskLock) {
            val (current, dir, nextJson, lyrics) = synchronized(lock) {
                val existing = tracks[trackId]
                    ?: return RemovalOutcome(RemovalStatus.SKIPPED)
                if (expectedAddedAt != null && expectedAddedAt > 0L && existing.addedAt != expectedAddedAt) {
                    return RemovalOutcome(RemovalStatus.SKIPPED)
                }
                if (!expectedFile.isNullOrBlank() && existing.file != expectedFile) {
                    return RemovalOutcome(RemovalStatus.SKIPPED)
                }
                val a = JSONArray()
                tracks.values.forEach { if (it.trackId != trackId) a.put(it.toJson()) }
                Quad(existing, root, a.toString(), lyricsFile(trackId))
            }

            val persisted = runCatching {
                persistIndexOrThrow(dir, nextJson)
                val verified = readIndex(File(dir, "index.json"))
                if (verified == null || !verified.complete || verified.tracks.any { it.trackId == trackId }) {
                    throw java.io.IOException("Offline index verification failed after removal of $trackId")
                }
            }
            if (persisted.isFailure) {
                app.myspoti.host.android.Logbook.log("offline: verified remove failed for $trackId: ${persisted.exceptionOrNull()?.message}")
                return RemovalOutcome(RemovalStatus.FAILED)
            }

            synchronized(lock) {
                tracks.remove(trackId)
                status.remove(trackId)
            }

            val deleter = deleteFileForTest ?: { f: File -> f.delete() }
            var reclaimed = 0L
            val audio = File(File(dir, "audio"), current.file)
            if (audio.isFile) {
                val size = audio.length()
                deleter(audio)
                if (!audio.exists()) reclaimed += size
            }
            if (current.cover.isNotBlank()) {
                val cover = File(File(dir, "covers"), current.cover)
                if (cover.isFile) {
                    val size = cover.length()
                    deleter(cover)
                    if (!cover.exists()) reclaimed += size
                }
            }
            if (lyrics != null && lyrics.isFile) {
                val size = lyrics.length()
                deleter(lyrics)
                if (!lyrics.exists()) reclaimed += size
            }
            removedTrack = current
            reclaimedBytes = reclaimed
        }
        deleted(listOf(removedTrack))
        return RemovalOutcome(RemovalStatus.REMOVED, reclaimedBytes)
    }

    /**
     * Batch verified download removal:
     * - Writes recoverable `pending-deletes.json` before deleting files.
     * - Checks [isCancelled] before each file deletion so cancelling mid-batch preserves all
     *   remaining files and leaves them intact in `index.json`.
     * - Persists and verifies AT MOST ONE final `index.json` snapshot per batch for all actually
     *   removed entries, reporting exact committed/skipped/failed counts and verified reclaimed bytes.
     * - If interrupted before final index persistence, [load] on reopen reconciles removed files
     *   without losing retained ones.
     */
    internal fun removeBatchVerified(
        requests: List<RemovalRequest>,
        isCancelled: () -> Boolean = { false },
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): BatchRemovalOutcome {
        if (requests.isEmpty()) return BatchRemovalOutcome()
        if (!::root.isInitialized || !isIndexHealthy()) {
            return BatchRemovalOutcome(failed = requests.size)
        }
        val deletedTracks = ArrayList<OfflineTrack>()
        var skipped = 0
        var failed = 0
        var reclaimedBytes = 0L
        var wasCancelled = false

        synchronized(diskLock) {
            val dir = root
            val eligible = ArrayList<OfflineTrack>(requests.size)
            val seenIds = HashSet<String>(requests.size)
            synchronized(lock) {
                for (req in requests) {
                    if (!seenIds.add(req.trackId)) {
                        skipped++
                        continue
                    }
                    val existing = tracks[req.trackId]
                    if (existing == null ||
                        (req.expectedAddedAt != null && req.expectedAddedAt > 0L && existing.addedAt != req.expectedAddedAt) ||
                        (!req.expectedFile.isNullOrBlank() && existing.file != req.expectedFile)
                    ) {
                        skipped++
                        continue
                    }
                    eligible += existing
                }
            }
            if (eligible.isEmpty()) {
                return BatchRemovalOutcome(skipped = skipped)
            }

            // Record recoverable pending removals before deleting any audio bytes.
            val pendingArr = JSONArray()
            eligible.forEach { t ->
                pendingArr.put(
                    JSONObject()
                        .put("trackId", t.trackId)
                        .put("file", t.file)
                        .put("cover", t.cover),
                )
            }
            runCatching { com.music.spotui.data.writeTextSafely(pendingDeletesFile, pendingArr.toString(), sync = false) }

            val deleter = deleteFileForTest ?: { f: File -> f.delete() }
            val total = eligible.size
            for ((idx, current) in eligible.withIndex()) {
                if (isCancelled()) {
                    wasCancelled = true
                    skipped += (total - idx)
                    break
                }
                val audio = File(File(dir, "audio"), current.file)
                var trackReclaimed = 0L
                val audioDeleted = if (audio.isFile) {
                    val size = audio.length()
                    deleter(audio)
                    if (!audio.exists()) {
                        trackReclaimed += size
                        true
                    } else {
                        false
                    }
                } else {
                    true
                }
                if (!audioDeleted) {
                    failed++
                    onProgress?.invoke(idx + 1, total)
                    continue
                }
                if (current.cover.isNotBlank()) {
                    val cover = File(File(dir, "covers"), current.cover)
                    if (cover.isFile) {
                        val size = cover.length()
                        deleter(cover)
                        if (!cover.exists()) trackReclaimed += size
                    }
                }
                val lyrics = lyricsFile(current.trackId)
                if (lyrics != null && lyrics.isFile) {
                    val size = lyrics.length()
                    deleter(lyrics)
                    if (!lyrics.exists()) trackReclaimed += size
                }
                deletedTracks += current
                reclaimedBytes += trackReclaimed
                onProgress?.invoke(idx + 1, total)
            }

            if (deletedTracks.isEmpty()) {
                pendingDeletesFile.delete()
                return BatchRemovalOutcome(
                    committed = 0,
                    skipped = skipped,
                    failed = failed,
                    actualReclaimedBytes = 0L,
                    cancelled = wasCancelled,
                )
            }

            val removedIds = deletedTracks.mapTo(HashSet(deletedTracks.size)) { it.trackId }
            val nextJson = synchronized(lock) {
                val a = JSONArray()
                tracks.values.forEach { if (it.trackId !in removedIds) a.put(it.toJson()) }
                a.toString()
            }

            val persisted = runCatching {
                persistIndexOrThrow(dir, nextJson)
                val verified = readIndex(File(dir, "index.json"))
                if (verified == null || !verified.complete || verified.tracks.any { it.trackId in removedIds }) {
                    throw java.io.IOException("Offline index batch verification failed")
                }
            }
            if (persisted.isFailure) {
                app.myspoti.host.android.Logbook.log("offline: batch index persist failed: ${persisted.exceptionOrNull()?.message}")
                // Leave pending-deletes.json on disk so reopen reconciles removed files cleanly.
                return BatchRemovalOutcome(
                    committed = 0,
                    skipped = skipped,
                    failed = failed + deletedTracks.size,
                    actualReclaimedBytes = 0L,
                    cancelled = wasCancelled,
                )
            }

            synchronized(lock) {
                for (id in removedIds) {
                    tracks.remove(id)
                    status.remove(id)
                }
            }
            pendingDeletesFile.delete()
        }

        deleted(deletedTracks)
        return BatchRemovalOutcome(
            committed = deletedTracks.size,
            skipped = skipped,
            failed = failed,
            actualReclaimedBytes = reclaimedBytes,
            cancelled = wasCancelled,
        )
    }

    fun removeAll() {
        val (all, dir, json) = synchronized(lock) {
            val list = tracks.values.toList()
            tracks.clear()
            status.clear()
            Triple(list, root, snapshotIndexJson())
        }
        scheduleDisk {
            File(dir, "audio").listFiles()?.forEach { it.delete() }
            File(dir, "covers").listFiles()?.forEach { it.delete() }
            File(dir, "lyrics").listFiles()?.forEach { it.delete() }
            persistIndex(dir, json)
        }
        deleted(all)
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun scheduleDisk(work: () -> Unit) {
        if (com.music.spotui.data.AppHttp.isMainThread()) {
            io.execute { synchronized(diskLock) { work() } }
        } else {
            synchronized(diskLock) { work() }
        }
    }

    /**
     * Downloads [gone] were deleted: the local player's queue stops pointing at their files (see
     * LocalPlayer.downloadsDeleted), on the main thread. Their file, and the song each one is.
     */
    private fun deleted(gone: List<OfflineTrack>) {
        if (gone.isEmpty()) return
        val songs = gone.associate { Uri.fromFile(audioFile(it)).toString() to toSong(it) }
        android.os.Handler(android.os.Looper.getMainLooper()).post { com.music.spotui.di.LocalPlayer.downloadsDeleted(songs) }
    }

    fun totalBytes(): Long = tracks.values.sumOf { it.bytes }

    /** A working internet connection (else downloaded songs play from the phone). */
    fun isOnline(context: Context): Boolean {
        // The data saver on mobile data: the app behaves as offline.
        if (com.music.spotui.data.DataSaver.active) return false
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        // Not "validated" is not offline: some VPNs, private DNS and Wi-Fi networks never pass
        // Android's check, and treating them as offline played only the downloaded songs of a
        // list, skipping all the others (issue #10).
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Downloaded songs, newest first. */
    fun list(): List<OfflineTrack> = tracks.values.sortedByDescending { it.addedAt }

    fun audioFile(t: OfflineTrack) = File(audioDir, t.file)
    fun coverFile(t: OfflineTrack): File? = t.cover.takeIf { it.isNotBlank() }?.let { File(coverDir, it) }?.takeIf { it.isFile }

    /** For the local player (player, mini player, notification…). */
    fun toLocalTrack(t: OfflineTrack) = LocalTrack(
        id = localIdOf(t.trackId),
        uri = Uri.fromFile(audioFile(t)),
        title = t.title,
        artist = t.artist,
        album = t.album,
        durationMs = t.durationMs,
        artUri = coverFile(t)?.let { Uri.fromFile(it) } ?: Uri.parse(app.myspoti.host.android.Covers.large(t.coverUrl)),
        speech = t.isEpisode,
    )

    fun toSong(t: OfflineTrack) = SongsModel(
        id = "track:${t.trackId}".hashCode() and 0x7fffffff,
        title = t.title, album = t.album, singer = t.artist,
        coverUri = coverFile(t)?.let { Uri.fromFile(it).toString() } ?: t.coverUrl,
        // An episode is keyed "episode:<id>" and must keep that url (playback, download state);
        // it has no Spotify track id, and giving it one would send it down the track paths.
        url = if (t.isEpisode) t.trackId else "spotify:track:${t.trackId}",
        spotifyTrackId = if (t.isEpisode) "" else t.trackId,
        durationMs = t.durationMs.toInt(), albumId = t.albumId,
    )

    /** Negative, so it never collides with a MediaStore id (Local Files). */
    fun localIdOf(trackId: String): Long = -1L - (trackId.hashCode().toLong() and 0x7fffffffL)

    /** The downloaded track a local id plays, or null for files outside the downloads. */
    fun byLocalId(id: Long): OfflineTrack? =
        tracks.values.firstOrNull { localIdOf(it.trackId) == id }

    /** All stable playback identifiers that refer to [track] in listen history or play-start logs. */
    fun stablePlayIds(track: OfflineTrack): Set<String> {
        val id = track.trackId.trim()
        if (id.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>(3)
        out += id
        if (!track.isEpisode) {
            out += "spotify:track:$id"
        }
        out += "local:${localIdOf(id)}"
        return out
    }

    /** An index read from [file]; [complete] is false when some entries could not be read. */
    internal class IndexRead(val file: File, val tracks: List<OfflineTrack>, val complete: Boolean)

    /** [file] read, an empty index when it does not exist, null when it cannot be parsed. */
    internal fun readIndex(file: File): IndexRead? {
        if (!file.exists()) return if (file == indexFile && !backupFile.exists()) IndexRead(file, emptyList(), true) else null
        return runCatching {
            val a = JSONArray(file.readText())
            val all = (0 until a.length()).map { runCatching { OfflineTrack.fromJson(a.getJSONObject(it)) }.getOrNull() }
            IndexRead(file, all.filterNotNull(), all.none { it == null })
        }.getOrNull()
    }

    private fun snapshotIndexJson(): String {
        val a = JSONArray()
        tracks.values.forEach { a.put(it.toJson()) }
        return a.toString()
    }

    private fun persistIndexOrThrow(dir: File, json: String) {
        val idx = File(dir, "index.json")
        val bak = File(dir, "index.json.bak")
        if (idx.exists() && readIndex(idx)?.complete == true) idx.copyTo(bak, overwrite = true)
        val writer = indexWriterForTest
        if (writer != null) writer(idx, json) else com.music.spotui.data.writeTextSafely(idx, json)
    }

    private fun persistIndex(dir: File, json: String) {
        // A failed write keeps the last good index (and its backup) rather than a half-moved one.
        runCatching { persistIndexOrThrow(dir, json) }
            .onFailure { app.myspoti.host.android.Logbook.log("offline: index not saved: ${it.message}") }
    }
}
