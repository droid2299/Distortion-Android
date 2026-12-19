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

/**
 * Per-source health reported by [LibraryHygieneEngine.scan] so unreadable, corrupted,
 * truncated, unverified, or permission-denied inputs never masquerade as empty data or
 * authorize destructive cleanup suggestions.
 */
enum class HygieneSourceHealth {
    OK,
    PERMISSION_DENIED,
    READ_ERROR,
    CORRUPTED_LINES,
    TRUNCATED,
    UNVERIFIED_OWNERSHIP,
    UNAVAILABLE,
    SKIPPED,
}

data class HygieneScanHealth(
    val playlists: HygieneSourceHealth = HygieneSourceHealth.OK,
    val localMedia: HygieneSourceHealth = HygieneSourceHealth.OK,
    val offlineIndex: HygieneSourceHealth = HygieneSourceHealth.OK,
    val listenHistory: HygieneSourceHealth = HygieneSourceHealth.OK,
    val malformedHistoryLines: Int = 0,
) {
    val isPartial: Boolean
        get() = playlists != HygieneSourceHealth.OK ||
            localMedia != HygieneSourceHealth.OK ||
            (offlineIndex != HygieneSourceHealth.OK && offlineIndex != HygieneSourceHealth.SKIPPED) ||
            (listenHistory != HygieneSourceHealth.OK && listenHistory != HygieneSourceHealth.SKIPPED)

    /**
     * Stale download suggestions are permitted ONLY when the scan is complete and both
     * offline index and listen history were read cleanly without malformed or truncated evidence.
     */
    val staleEvidenceTrusted: Boolean
        get() = !isPartial &&
            offlineIndex == HygieneSourceHealth.OK &&
            listenHistory == HygieneSourceHealth.OK &&
            malformedHistoryLines == 0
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
    val presence: UriPresence = UriPresence.MISSING,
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
    val scanHealth: HygieneScanHealth = HygieneScanHealth(),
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

    val isIncomplete: Boolean
        get() = scanHealth.isPartial

    val downloadsProtected: Boolean
        get() = scannedDownloads > 0 && !scanHealth.staleEvidenceTrusted

    val isSpotless: Boolean
        get() = !isIncomplete && totalIssues == 0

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
    const val STALE_WINDOW_MS = STALE_DAYS_THRESHOLD * DAY_MS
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

    /** Test hooks for deterministic media permission, track, and clock simulation in unit tests. */
    internal var hasMediaPermissionForTest: (() -> Boolean)? = null
    internal var localTracksProviderForTest: ((Context) -> List<LocalTrack>)? = null
    internal var localTracksRefreshProviderForTest: (suspend (Context, Boolean) -> List<LocalTrack>)? = null
    internal var clockForTest: (() -> Long)? = null

    internal fun checkMediaPermission(context: Context): Boolean =
        hasMediaPermissionForTest?.invoke() ?: LocalMusic.hasPermission(context)

    suspend fun scan(
        context: Context,
        isGuest: Boolean,
        refresh: Boolean = false,
    ): HygieneReport = withContext(Dispatchers.IO) {
        // Snapshot the wall clock once per scan so all recency decisions share a single timebase.
        val nowMs = clockForTest?.invoke() ?: System.currentTimeMillis()
        val playlists: List<LocalPlaylist>
        val playlistsHealth: HygieneSourceHealth
        if (BackupWriteFence.isRecoveryRequired()) {
            playlists = emptyList()
            playlistsHealth = HygieneSourceHealth.UNAVAILABLE
        } else {
            LocalPlaylists.awaitLoaded()
            if (LocalPlaylists.isReadFailed()) {
                playlists = emptyList()
                playlistsHealth = HygieneSourceHealth.READ_ERROR
            } else {
                playlists = LocalPlaylists.list()
                playlistsHealth = HygieneSourceHealth.OK
            }
        }

        val offlineTracks: List<OfflineTrack>
        val offlineHealth: HygieneSourceHealth
        if (isGuest) {
            offlineTracks = emptyList()
            offlineHealth = HygieneSourceHealth.SKIPPED
        } else {
            OfflineStore.awaitLoaded()
            offlineTracks = OfflineStore.tracks.values.toList()
            offlineHealth = if (OfflineStore.isIndexHealthy()) {
                HygieneSourceHealth.OK
            } else {
                HygieneSourceHealth.READ_ERROR
            }
        }

        val hasMediaPerm = checkMediaPermission(context)
        val localTracks: List<LocalTrack>
        val localMediaHealth: HygieneSourceHealth
        if (!hasMediaPerm) {
            LocalMusic.invalidateCache()
            localTracks = emptyList()
            localMediaHealth = HygieneSourceHealth.PERMISSION_DENIED
        } else {
            val mediaRes = try {
                val tracks = when {
                    localTracksRefreshProviderForTest != null -> localTracksRefreshProviderForTest!!.invoke(context, refresh)
                    localTracksProviderForTest != null -> localTracksProviderForTest!!.invoke(context)
                    else -> LocalMusic.tracks(context, refresh = refresh)
                }
                Result.success(tracks)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            val permAfterRead = checkMediaPermission(context)
            if (!permAfterRead) {
                LocalMusic.invalidateCache()
                localTracks = emptyList()
                localMediaHealth = HygieneSourceHealth.PERMISSION_DENIED
            } else if (mediaRes.isSuccess) {
                localTracks = mediaRes.getOrThrow()
                localMediaHealth = HygieneSourceHealth.OK
            } else {
                localTracks = emptyList()
                localMediaHealth = if (mediaRes.exceptionOrNull() is SecurityException) {
                    LocalMusic.invalidateCache()
                    HygieneSourceHealth.PERMISSION_DENIED
                } else {
                    HygieneSourceHealth.READ_ERROR
                }
            }
        }

        val listens: List<ListenHistory.Listen>
        val playbackStarts: Map<String, Long>
        val historyHealth: HygieneSourceHealth
        val malformedHistoryLines: Int
        if (isGuest) {
            listens = emptyList()
            playbackStarts = emptyMap()
            historyHealth = HygieneSourceHealth.SKIPPED
            malformedHistoryLines = 0
        } else {
            ListenHistory.init(context)
            val historyResult = ListenHistory.readWithHealth(guest = false)
            listens = historyResult.listens
            playbackStarts = historyResult.playbackStarts
            malformedHistoryLines = historyResult.malformedLineCount
            historyHealth = when (historyResult.status) {
                ListenHistory.HistoryReadStatus.OK -> HygieneSourceHealth.OK
                ListenHistory.HistoryReadStatus.READ_ERROR -> HygieneSourceHealth.READ_ERROR
                ListenHistory.HistoryReadStatus.CORRUPTED_LINES -> HygieneSourceHealth.CORRUPTED_LINES
                ListenHistory.HistoryReadStatus.TRUNCATED -> HygieneSourceHealth.TRUNCATED
                ListenHistory.HistoryReadStatus.UNVERIFIED_OWNERSHIP -> HygieneSourceHealth.UNVERIFIED_OWNERSHIP
                ListenHistory.HistoryReadStatus.RECOVERY_BLOCKED -> HygieneSourceHealth.UNAVAILABLE
            }
        }

        val scanHealth = HygieneScanHealth(
            playlists = playlistsHealth,
            localMedia = localMediaHealth,
            offlineIndex = offlineHealth,
            listenHistory = historyHealth,
            malformedHistoryLines = malformedHistoryLines,
        )

        audit(
            playlists = playlists,
            offlineTracks = offlineTracks,
            localTracks = localTracks,
            listens = listens,
            isGuest = isGuest,
            nowMs = nowMs,
            uriPresence = { uriStr -> checkUriPresence(context, uriStr) },
            scanHealth = scanHealth,
            playbackStarts = playbackStarts,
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
        scanHealth: HygieneScanHealth = HygieneScanHealth(),
        playbackStarts: Map<String, Long> = emptyMap(),
    ): HygieneReport {
        val effectiveHealth = if (isGuest) {
            scanHealth.copy(
                offlineIndex = HygieneSourceHealth.SKIPPED,
                listenHistory = HygieneSourceHealth.SKIPPED,
            )
        } else {
            scanHealth
        }
        val dupPlaylistEntries = mutableListOf<DuplicatePlaylistEntry>()
        val missingEntries = mutableListOf<MissingPlaylistEntry>()
        val activePlaylists = if (effectiveHealth.playlists == HygieneSourceHealth.OK) playlists else emptyList()

        for (playlist in activePlaylists) {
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

        val staleDownloads = if (isGuest || !effectiveHealth.staleEvidenceTrusted) {
            emptyList()
        } else {
            val lastPlayedById = HashMap<String, Long>()
            fun recordPlay(id: String, atMs: Long) {
                val clean = id.trim()
                if (clean.isEmpty() || atMs <= 0L) return
                val prev = lastPlayedById[clean]
                if (prev == null || atMs > prev) lastPlayedById[clean] = atMs
            }
            for (listen in listens) {
                recordPlay(listen.spotifyTrackId, listen.atMs)
                recordPlay(listen.key, listen.atMs)
            }
            for ((id, startAtMs) in playbackStarts) {
                recordPlay(id, startAtMs)
            }

            offlineTracks.mapNotNull { track ->
                // Missing or future download timestamp -> unknown, protect from deletion.
                if (track.addedAt <= 0L || track.addedAt > nowMs) return@mapNotNull null
                val ids = OfflineStore.stablePlayIds(track)
                if (ids.isEmpty()) return@mapNotNull null

                var verifiedLastPlayAt: Long? = null
                for (id in ids) {
                    val ts = lastPlayedById[id] ?: continue
                    if (verifiedLastPlayAt == null || ts > verifiedLastPlayAt) {
                        verifiedLastPlayAt = ts
                    }
                }
                // Future playback timestamp -> clock skew / unknown, protect from deletion.
                if (verifiedLastPlayAt != null && verifiedLastPlayAt > nowMs) return@mapNotNull null

                val lastActivityMs = maxOf(track.addedAt, verifiedLastPlayAt ?: Long.MIN_VALUE)
                val idleMs = nowMs - lastActivityMs
                if (idleMs < STALE_WINDOW_MS) return@mapNotNull null

                StaleDownloadEntry(
                    trackId = track.trackId,
                    title = track.title,
                    artist = track.artist,
                    bytes = track.bytes,
                    ageDays = (idleMs / DAY_MS).toInt(),
                )
            }.sortedByDescending { it.bytes }
        }

        // Group local device files by normalized (artist, title) with ±3s duration match.
        val activeLocalTracks = if (effectiveHealth.localMedia == HygieneSourceHealth.OK) localTracks else emptyList()
        val dupLocalGroups = mutableListOf<DuplicateLocalGroup>()
        val byFingerprint = activeLocalTracks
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
            scannedPlaylists = activePlaylists.size,
            scannedDownloads = if (isGuest) 0 else offlineTracks.size,
            scannedLocalFiles = activeLocalTracks.size,
            scanHealth = effectiveHealth,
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
                        // Only treat as confirmed missing if we can actually read and list the parent
                        // directory; otherwise a storage permission gap could masquerade as missing.
                        if (parent != null && parent.exists() && parent.isDirectory && parent.canRead() && parent.list() != null) {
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
                val hasMediaPerm = hasMediaPermissionForTest?.invoke() ?: LocalMusic.hasPermission(context)
                if (uri.authority == "media" && !hasMediaPerm) {
                    return UriPresence.UNKNOWN
                }
                checkContentUriPresence(context, uri)
            }
            else -> UriPresence.EXISTS
        }
    }

    /**
     * Checks a `content://` URI without letting a single transient [FileNotFoundException]
     * authorize removal. Returns [UriPresence.MISSING] only when BOTH independent provider
     * metadata query confirms 0 rows AND a second open attempt also fails with
     * [FileNotFoundException]. Any uncertainty or transient failure maps to [UriPresence.EXISTS]
     * (if retry succeeds) or [UriPresence.UNKNOWN].
     */
    private fun checkContentUriPresence(context: Context, uri: Uri): UriPresence {
        val resolver = context.contentResolver
        val firstOpen = tryOpenContentUri(resolver, uri)
        if (firstOpen == UriPresence.EXISTS) return UriPresence.EXISTS
        if (firstOpen == UriPresence.UNKNOWN) return UriPresence.UNKNOWN

        val rowPresence = queryContentRowPresence(resolver, uri)
        return when (rowPresence) {
            UriPresence.EXISTS, UriPresence.UNKNOWN -> {
                if (tryOpenContentUri(resolver, uri) == UriPresence.EXISTS) {
                    UriPresence.EXISTS
                } else {
                    UriPresence.UNKNOWN
                }
            }
            UriPresence.MISSING -> {
                when (tryOpenContentUri(resolver, uri)) {
                    UriPresence.EXISTS -> UriPresence.EXISTS
                    UriPresence.MISSING -> UriPresence.MISSING
                    UriPresence.UNKNOWN -> UriPresence.UNKNOWN
                }
            }
        }
    }

    private fun tryOpenContentUri(resolver: android.content.ContentResolver, uri: Uri): UriPresence =
        try {
            val afd = resolver.openAssetFileDescriptor(uri, "r")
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

    private fun queryContentRowPresence(resolver: android.content.ContentResolver, uri: Uri): UriPresence =
        try {
            val cursor = resolver.query(uri, arrayOf(android.provider.BaseColumns._ID), null, null, null)
                ?: return UriPresence.UNKNOWN
            cursor.use { c ->
                if (c.moveToFirst() || c.count > 0) UriPresence.EXISTS else UriPresence.MISSING
            }
        } catch (_: SecurityException) {
            UriPresence.UNKNOWN
        } catch (_: Throwable) {
            UriPresence.UNKNOWN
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

    /**
     * Safe user-triggered cleanup: re-queries each entry's URI presence immediately before
     * pruning and removes ONLY entries confirmed [UriPresence.MISSING]. Entries whose
     * re-check returns [UriPresence.EXISTS] or [UriPresence.UNKNOWN] are preserved.
     */
    suspend fun cleanMissingPlaylistEntries(
        context: Context,
        entries: List<MissingPlaylistEntry>,
        uriPresence: (String) -> UriPresence = { uriStr -> checkUriPresence(context, uriStr) },
    ): Int = withContext(Dispatchers.IO) {
        var removed = 0
        for (entry in entries) {
            if (entry.presence != UriPresence.MISSING) continue
            val currentItem = LocalPlaylists.playlists[entry.playlistId]?.items?.firstOrNull { it.key == entry.itemKey }
                ?: continue
            if (uriPresence(currentItem.uri.trim()) == UriPresence.MISSING) {
                LocalPlaylists.remove(entry.playlistId, entry.itemKey)
                val stillPresent = LocalPlaylists.playlists[entry.playlistId]?.items?.any { it.key == entry.itemKey } == true
                if (!stillPresent) {
                    removed++
                }
            }
        }
        removed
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
