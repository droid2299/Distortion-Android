package com.music.spotui.data.local

import android.content.Context
import android.net.Uri
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import kotlin.math.abs

/**
 * Tri-state URI existence check so transient permission or provider failures
 * ([UNKNOWN]) are never mistaken for confirmed-deleted files ([MISSING]).
 */
enum class UriPresence {
    EXISTS,
    MISSING,
    UNKNOWN,
}

enum class DuplicateMatchKind {
    /** Same canonical URI appears multiple times in the same playlist. */
    EXACT_URI,
    /** Different URIs share normalized title and artist; requires user verification. */
    POSSIBLE_METADATA,
}

data class DuplicatePlaylistEntry(
    val playlistId: String,
    val playlistName: String,
    val itemKey: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val uri: String = "",
    val sourceLabel: String = "",
    val durationMs: Long = 0L,
    val occurrenceIndex: Int = 1,
    val matchKind: DuplicateMatchKind = DuplicateMatchKind.EXACT_URI,
)

data class MissingPlaylistEntry(
    val playlistId: String,
    val playlistName: String,
    val itemKey: String,
    val title: String,
    val artist: String,
    val uri: String,
)

data class StaleDownloadEntry(
    val trackId: String,
    val title: String,
    val artist: String,
    val bytes: Long,
    val ageDays: Int,
)

data class DuplicateLocalGroup(
    val title: String,
    val artist: String,
    val paths: List<String>,
)

data class HygieneReport(
    val duplicatePlaylistTracks: List<DuplicatePlaylistEntry>,
    val missingPlaylistEntries: List<MissingPlaylistEntry>,
    val staleDownloads: List<StaleDownloadEntry>,
    val duplicateLocalFiles: List<DuplicateLocalGroup>,
    val scannedPlaylists: Int,
    val scannedDownloads: Int,
    val scannedLocalFiles: Int,
) {
    val exactDuplicatePlaylistTracks: List<DuplicatePlaylistEntry>
        get() = duplicatePlaylistTracks.filter { it.matchKind == DuplicateMatchKind.EXACT_URI }

    val possibleDuplicatePlaylistTracks: List<DuplicatePlaylistEntry>
        get() = duplicatePlaylistTracks.filter { it.matchKind == DuplicateMatchKind.POSSIBLE_METADATA }

    val totalIssues: Int
        get() = duplicatePlaylistTracks.size +
            missingPlaylistEntries.size +
            staleDownloads.size +
            duplicateLocalFiles.size

    val reclaimableBytes: Long
        get() = staleDownloads.sumOf { it.bytes.coerceAtLeast(0L) }

    val healthScore: Int
        get() = (100 - (duplicatePlaylistTracks.size * 5) - (missingPlaylistEntries.size * 8) -
            (staleDownloads.size * 3) - (duplicateLocalFiles.size * 4)).coerceIn(0, 100)
}

/**
 * 100% on-device Library Hygiene & Smart Storage Cleaner.
 *
 * Audits local playlists, local audio files, and (in Signed-In mode) offline downloads without
 * deleting user media files silently or touching remote cloud playlists.
 */
object LibraryHygieneEngine {
    const val STALE_DAYS_THRESHOLD = 60
    private const val DAY_MS = 86_400_000L
    private const val DUPLICATE_DURATION_TOLERANCE_MS = 3_000L

    private val NON_ALNUM_RE = Regex("""[^\p{L}\p{Nd}\s]""")
    private val MULTISPACE_RE = Regex("""\s+""")

    /**
     * Conservative title normalization: folds case, punctuation, and whitespace only.
     * Deliberately preserves edition markers (Live, Radio Edit, Remastered, Acoustic, Remix, etc.)
     * so distinct recordings are never collapsed as duplicates.
     */
    fun normalizeTitle(raw: String): String {
        val s = NON_ALNUM_RE.replace(raw.trim(), " ")
        return MULTISPACE_RE.replace(s, " ").trim().lowercase()
    }

    fun normalizeArtist(raw: String): String {
        val s = NON_ALNUM_RE.replace(raw.trim(), " ")
        return MULTISPACE_RE.replace(s, " ").trim().lowercase()
    }

    internal fun fingerprint(title: String, artist: String): String =
        "${normalizeArtist(artist)}::${normalizeTitle(title)}"

    suspend fun scan(context: Context, isGuest: Boolean): HygieneReport = withContext(Dispatchers.IO) {
        LocalPlaylists.awaitLoaded()
        val playlists = LocalPlaylists.list()
        val offlineTracks = if (isGuest) emptyList() else OfflineStore.tracks.values.toList()
        val localTracks = runCatching { LocalMusic.tracks(context) }.getOrDefault(emptyList())
        val listens = runCatching {
            if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
        }.getOrDefault(emptyList())

        audit(
            playlists = playlists,
            offlineTracks = offlineTracks,
            localTracks = localTracks,
            listens = listens,
            isGuest = isGuest,
            nowMs = System.currentTimeMillis(),
            uriPresence = { uriStr -> checkUriPresence(context, uriStr) },
        )
    }

    /** Pure deterministic audit for unit tests and background scans. */
    fun audit(
        playlists: List<LocalPlaylist>,
        offlineTracks: List<OfflineTrack>,
        localTracks: List<LocalTrack>,
        listens: List<ListenHistory.Listen>,
        isGuest: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        uriPresence: (String) -> UriPresence = { UriPresence.EXISTS },
    ): HygieneReport {
        val dupPlaylistEntries = mutableListOf<DuplicatePlaylistEntry>()
        val missingEntries = mutableListOf<MissingPlaylistEntry>()

        for (playlist in playlists) {
            val seenUris = HashSet<String>()
            val seenByFingerprint = HashMap<String, MutableList<Long>>()
            playlist.items.forEachIndexed { idx, item ->
                val uriStr = item.uri.trim()
                if (uriStr.startsWith("file://") || uriStr.startsWith("content://")) {
                    if (uriPresence(uriStr) == UriPresence.MISSING) {
                        missingEntries += MissingPlaylistEntry(
                            playlistId = playlist.id,
                            playlistName = playlist.name,
                            itemKey = item.key,
                            title = item.title,
                            artist = item.artist,
                            uri = uriStr,
                        )
                        return@forEachIndexed
                    }
                }
                val canonUri = canonicalUri(uriStr)
                val fp = fingerprint(item.title, item.artist)
                val isExactUriDup = canonUri.isNotEmpty() && !seenUris.add(canonUri)
                if (isExactUriDup) {
                    dupPlaylistEntries += DuplicatePlaylistEntry(
                        playlistId = playlist.id,
                        playlistName = playlist.name,
                        itemKey = item.key,
                        title = item.title,
                        artist = item.artist,
                        album = item.album,
                        uri = uriStr,
                        sourceLabel = sourceLabelForUri(uriStr),
                        durationMs = item.durationMs,
                        occurrenceIndex = idx + 1,
                        matchKind = DuplicateMatchKind.EXACT_URI,
                    )
                    return@forEachIndexed
                }
                if (fp != "::") {
                    val prevDurations = seenByFingerprint.getOrPut(fp) { mutableListOf() }
                    val possibleMatch = prevDurations.any { prevMs ->
                        item.durationMs <= 0L || prevMs <= 0L ||
                            abs(item.durationMs - prevMs) <= DUPLICATE_DURATION_TOLERANCE_MS
                    }
                    if (possibleMatch) {
                        dupPlaylistEntries += DuplicatePlaylistEntry(
                            playlistId = playlist.id,
                            playlistName = playlist.name,
                            itemKey = item.key,
                            title = item.title,
                            artist = item.artist,
                            album = item.album,
                            uri = uriStr,
                            sourceLabel = sourceLabelForUri(uriStr),
                            durationMs = item.durationMs,
                            occurrenceIndex = idx + 1,
                            matchKind = DuplicateMatchKind.POSSIBLE_METADATA,
                        )
                    } else {
                        prevDurations += item.durationMs
                    }
                }
            }
        }

        val staleDownloads = if (isGuest) {
            emptyList()
        } else {
            val playedIds = HashSet<String>()
            val playedFingerprints = HashSet<String>()
            for (listen in listens) {
                if (listen.spotifyTrackId.isNotBlank()) playedIds += listen.spotifyTrackId
                if (listen.key.isNotBlank()) playedIds += listen.key
                playedFingerprints += fingerprint(listen.title, listen.artist)
            }

            offlineTracks.mapNotNull { track ->
                val ageDays = ((nowMs - track.addedAt).coerceAtLeast(0L) / DAY_MS).toInt()
                if (ageDays < STALE_DAYS_THRESHOLD) return@mapNotNull null
                val wasPlayed = track.trackId in playedIds ||
                    fingerprint(track.title, track.artist) in playedFingerprints
                if (wasPlayed) return@mapNotNull null
                StaleDownloadEntry(
                    trackId = track.trackId,
                    title = track.title,
                    artist = track.artist,
                    bytes = track.bytes,
                    ageDays = ageDays,
                )
            }.sortedByDescending { it.bytes }
        }

        // Group local device files by normalized (artist, title) with ±3s duration match.
        val dupLocalGroups = mutableListOf<DuplicateLocalGroup>()
        val byFingerprint = localTracks
            .filter { !it.isRadio && it.title.isNotBlank() }
            .groupBy { fingerprint(it.title, it.artist) }
        for ((fp, tracks) in byFingerprint) {
            if (fp == "::" || tracks.size < 2) continue
            val sorted = tracks.sortedBy { it.durationMs }
            val cluster = mutableListOf(sorted.first())
            for (i in 1 until sorted.size) {
                val prev = cluster.last()
                val curr = sorted[i]
                if (abs(curr.durationMs - prev.durationMs) <= DUPLICATE_DURATION_TOLERANCE_MS) {
                    cluster += curr
                } else {
                    if (cluster.size >= 2) {
                        dupLocalGroups += toLocalGroup(cluster)
                    }
                    cluster.clear()
                    cluster += curr
                }
            }
            if (cluster.size >= 2) {
                dupLocalGroups += toLocalGroup(cluster)
            }
        }

        return HygieneReport(
            duplicatePlaylistTracks = dupPlaylistEntries,
            missingPlaylistEntries = missingEntries,
            staleDownloads = staleDownloads,
            duplicateLocalFiles = dupLocalGroups,
            scannedPlaylists = playlists.size,
            scannedDownloads = if (isGuest) 0 else offlineTracks.size,
            scannedLocalFiles = localTracks.size,
        )
    }

    private fun toLocalGroup(cluster: List<LocalTrack>): DuplicateLocalGroup {
        val sample = cluster.first()
        val paths = cluster.map { track ->
            val folder = track.folder.trimEnd('/')
            if (folder.isNotEmpty()) "$folder/${track.title}" else track.uri.toString()
        }
        return DuplicateLocalGroup(
            title = sample.title,
            artist = sample.artist,
            paths = paths,
        )
    }

    internal fun canonicalUri(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return trimmed
        if (parsed.scheme == "file") {
            val path = parsed.path?.takeIf { it.isNotBlank() } ?: return trimmed
            val normalized = runCatching { File(path).canonicalPath }.getOrElse { File(path).path }
            return "file://$normalized"
        }
        return parsed.toString()
    }

    internal fun sourceLabelForUri(raw: String): String {
        val scheme = runCatching { Uri.parse(raw.trim()).scheme?.lowercase() }.getOrNull()
        return when (scheme) {
            "file" -> "Local file"
            "content" -> "Device library"
            "spotify" -> "Spotify"
            "extension" -> "Extension"
            else -> "Local"
        }
    }

    internal fun checkUriPresence(context: Context, uriStr: String): UriPresence {
        val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return UriPresence.UNKNOWN
        return when (uri.scheme) {
            "file" -> {
                val path = uri.path ?: return UriPresence.UNKNOWN
                try {
                    val file = File(path)
                    if (file.exists()) {
                        UriPresence.EXISTS
                    } else {
                        val parent = file.parentFile
                        // Only treat as confirmed missing if we can actually read the parent directory;
                        // otherwise a storage permission gap could masquerade as a missing file.
                        if (parent != null && parent.exists() && parent.canRead()) {
                            UriPresence.MISSING
                        } else {
                            UriPresence.UNKNOWN
                        }
                    }
                } catch (_: SecurityException) {
                    UriPresence.UNKNOWN
                } catch (_: Throwable) {
                    UriPresence.UNKNOWN
                }
            }
            "content" -> {
                if (uri.authority == "media" && !LocalMusic.hasPermission(context)) {
                    return UriPresence.UNKNOWN
                }
                try {
                    val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
                    if (afd != null) {
                        afd.use { UriPresence.EXISTS }
                    } else {
                        UriPresence.UNKNOWN
                    }
                } catch (_: FileNotFoundException) {
                    UriPresence.MISSING
                } catch (_: SecurityException) {
                    UriPresence.UNKNOWN
                } catch (_: Throwable) {
                    UriPresence.UNKNOWN
                }
            }
            else -> UriPresence.EXISTS
        }
    }

    /** Safe user-triggered cleanup: removes only the identified duplicate item keys from local playlists. */
    fun cleanDuplicatePlaylistEntries(entries: List<DuplicatePlaylistEntry>): Int {
        var removed = 0
        for (entry in entries) {
            LocalPlaylists.remove(entry.playlistId, entry.itemKey)
            removed++
        }
        return removed
    }

    /** Safe user-triggered cleanup: prunes broken local URI entries from local playlists. */
    fun cleanMissingPlaylistEntries(entries: List<MissingPlaylistEntry>): Int {
        var removed = 0
        for (entry in entries) {
            LocalPlaylists.remove(entry.playlistId, entry.itemKey)
            removed++
        }
        return removed
    }

    /** Safe user-triggered cleanup: deletes stale offline downloads via OfflineStore. */
    fun cleanStaleDownloads(entries: List<StaleDownloadEntry>): Int {
        var removed = 0
        for (entry in entries) {
            OfflineStore.remove(entry.trackId)
            removed++
        }
        return removed
    }
}
