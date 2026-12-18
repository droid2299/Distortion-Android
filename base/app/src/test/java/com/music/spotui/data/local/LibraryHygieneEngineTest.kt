package com.music.spotui.data.local

import android.net.Uri
import com.music.spotui.data.offline.OfflineTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryHygieneEngineTest {

    @Test
    fun normalizeTitlePreservesDistinctEditionsLikeLiveRadioEditAndRemastered() {
        val studio = LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody")
        val live = LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody (Live)")
        val radioEdit = LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody - Radio Edit")
        val remaster = LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody (Remastered 2011)")

        assertEquals("bohemian rhapsody", studio)
        assertNotEquals(studio, live)
        assertNotEquals(studio, radioEdit)
        assertNotEquals(studio, remaster)
        // Case/punctuation differences alone still normalize cleanly.
        assertEquals(studio, LibraryHygieneEngine.normalizeTitle("  Bohemian   Rhapsody! "))
    }

    @Test
    fun auditPreservesLiveAndRemasterVariantsAndIgnoresUnknownUriErrors() {
        val now = 1_800_000_000_000L
        val oldMs = now - 90L * 86_400_000L
        val recentMs = now - 10L * 86_400_000L

        val playlist = LocalPlaylist(
            id = "p1",
            name = "Road Trip",
            createdAt = now,
            items = listOf(
                LocalItem("k1", "file:///music/dreams.flac", "Dreams", "Fleetwood Mac", "Rumours", 257_000L, ""),
                // Exact duplicate (same title/artist/duration) -> flagged
                LocalItem("k2", "file:///music/dreams_copy.flac", "dreams!", "Fleetwood Mac", "Rumours", 257_500L, ""),
                // Distinct Live & Remastered editions -> MUST NOT be flagged as duplicates
                LocalItem("k_live", "file:///music/dreams_live.flac", "Dreams (Live)", "Fleetwood Mac", "Live", 290_000L, ""),
                LocalItem("k_remaster", "file:///music/dreams_2004.flac", "Dreams (Remastered 2004)", "Fleetwood Mac", "Rumours", 257_000L, ""),
                // Confirmed missing file -> flagged
                LocalItem("k3", "file:///music/deleted.mp3", "Ghost Track", "Unknown", "", 180_000L, ""),
                // Permission/provider error (UNKNOWN) -> MUST NOT be flagged as missing
                LocalItem("k4", "content://media/external/audio/media/999", "Permission Gated", "Artist", "", 200_000L, ""),
            ),
        )

        val offline = listOf(
            OfflineTrack(
                trackId = "t_stale", title = "Forgotten Song", artist = "Old Artist", album = "", albumId = "",
                durationMs = 200_000L, coverUrl = "", file = "a.ogg", cover = "", source = "ext",
                verified = true, bytes = 10L * 1024L * 1024L, addedAt = oldMs,
            ),
            OfflineTrack(
                trackId = "t_played", title = "Played Song", artist = "Fav Artist", album = "", albumId = "",
                durationMs = 200_000L, coverUrl = "", file = "b.ogg", cover = "", source = "ext",
                verified = true, bytes = 8L * 1024L * 1024L, addedAt = oldMs,
            ),
            OfflineTrack(
                trackId = "t_fresh", title = "Fresh Song", artist = "New Artist", album = "", albumId = "",
                durationMs = 200_000L, coverUrl = "", file = "c.ogg", cover = "", source = "ext",
                verified = true, bytes = 5L * 1024L * 1024L, addedAt = recentMs,
            ),
        )

        val listens = listOf(
            ListenHistory.Listen(
                atMs = recentMs, key = "t_played", title = "Played Song", artist = "Fav Artist",
                album = "", cover = "", playedMs = 120_000L, source = ListenHistory.Source.DOWNLOAD,
                spotifyTrackId = "t_played",
            ),
        )

        val locals = listOf(
            LocalTrack(1L, Uri.parse("content://media/1"), "Dreams", "Fleetwood Mac", "Rumours", 257_000L, Uri.EMPTY, folder = "Music/A"),
            LocalTrack(2L, Uri.parse("content://media/2"), "Dreams", "Fleetwood Mac", "Rumours", 258_000L, Uri.EMPTY, folder = "Music/B"),
            LocalTrack(3L, Uri.parse("content://media/3"), "Dreams (Live)", "Fleetwood Mac", "Live", 258_000L, Uri.EMPTY, folder = "Music/C"),
        )

        val report = LibraryHygieneEngine.audit(
            playlists = listOf(playlist),
            offlineTracks = offline,
            localTracks = locals,
            listens = listens,
            isGuest = false,
            nowMs = now,
            uriPresence = { uri ->
                when (uri) {
                    "file:///music/deleted.mp3" -> UriPresence.MISSING
                    "content://media/external/audio/media/999" -> UriPresence.UNKNOWN
                    else -> UriPresence.EXISTS
                }
            },
        )

        assertEquals(listOf("k2"), report.duplicatePlaylistTracks.map { it.itemKey })
        // Different URIs with matching title/artist/duration must be POSSIBLE_METADATA, never EXACT_URI.
        assertEquals(emptyList<String>(), report.exactDuplicatePlaylistTracks.map { it.itemKey })
        assertEquals(listOf("k2"), report.possibleDuplicatePlaylistTracks.map { it.itemKey })
        assertEquals(listOf("k3"), report.missingPlaylistEntries.map { it.itemKey })
        assertEquals(listOf("t_stale"), report.staleDownloads.map { it.trackId })
        assertEquals(10L * 1024L * 1024L, report.reclaimableBytes)
        assertEquals(1, report.duplicateLocalFiles.size)
        assertEquals(2, report.duplicateLocalFiles.first().paths.size)
        assertTrue(report.healthScore in 1..99)
    }

    @Test
    fun separatesRepeatedCanonicalUriFromDistinctAlbumMetadataSuggestionsAndKeepsFirstOccurrence() {
        val now = 1_800_000_000_000L
        val playlist = LocalPlaylist(
            id = "p_sep",
            name = "Classics",
            createdAt = now,
            items = listOf(
                // Original first occurrence (#1)
                LocalItem("k1", "file:///music/dreams.flac", "Dreams", "Fleetwood Mac", "Rumours", 257_000L, ""),
                // Repeated identical canonical URI (#2) -> EXACT_URI (first occurrence k1 kept)
                LocalItem("k2", "file:///music/dreams.flac", "Dreams", "Fleetwood Mac", "Rumours", 257_000L, ""),
                // Different file, different album, 1s duration delta (#3) -> POSSIBLE_METADATA, never EXACT_URI
                LocalItem("k3", "file:///music/dreams_gh.flac", "Dreams", "Fleetwood Mac", "Greatest Hits", 258_000L, ""),
                // Clean & Explicit with missing duration (0ms) (#4, #5) -> never EXACT_URI
                LocalItem("k4", "file:///music/song_clean.mp3", "Midnight", "Artist X", "Album Clean", 0L, ""),
                LocalItem("k5", "file:///music/song_explicit.mp3", "Midnight", "Artist X", "Album Explicit", 0L, ""),
                // Live and Radio Edit -> distinct titles, NOT flagged at all
                LocalItem("k6", "file:///music/dreams_live.flac", "Dreams (Live)", "Fleetwood Mac", "Live 1977", 290_000L, ""),
                LocalItem("k7", "file:///music/dreams_radio.flac", "Dreams - Radio Edit", "Fleetwood Mac", "Single", 210_000L, ""),
            ),
        )

        val report = LibraryHygieneEngine.audit(
            playlists = listOf(playlist),
            offlineTracks = emptyList(),
            localTracks = emptyList(),
            listens = emptyList(),
            isGuest = true,
            nowMs = now,
        )

        assertEquals(listOf("k2"), report.exactDuplicatePlaylistTracks.map { it.itemKey })
        val exact = report.exactDuplicatePlaylistTracks.single()
        assertEquals(DuplicateMatchKind.EXACT_URI, exact.matchKind)
        assertEquals(2, exact.occurrenceIndex)
        assertEquals("Rumours", exact.album)
        assertEquals("Local file", exact.sourceLabel)
        assertEquals(257_000L, exact.durationMs)

        // Different-album 1s-delta (k3) and missing-duration (k5) are POSSIBLE_METADATA only; Live/Radio Edit unflagged.
        assertEquals(listOf("k3", "k5"), report.possibleDuplicatePlaylistTracks.map { it.itemKey })
        val diffAlbum = report.possibleDuplicatePlaylistTracks.first { it.itemKey == "k3" }
        assertEquals(DuplicateMatchKind.POSSIBLE_METADATA, diffAlbum.matchKind)
        assertEquals("Greatest Hits", diffAlbum.album)
        assertEquals(258_000L, diffAlbum.durationMs)
        assertEquals(3, diffAlbum.occurrenceIndex)

        val missingDur = report.possibleDuplicatePlaylistTracks.first { it.itemKey == "k5" }
        assertEquals(DuplicateMatchKind.POSSIBLE_METADATA, missingDur.matchKind)
        assertEquals("Album Explicit", missingDur.album)
        assertEquals(0L, missingDur.durationMs)
        assertEquals(5, missingDur.occurrenceIndex)
    }

    @Test
    fun guestModeSkipsOfflineDownloadAudit() {
        val now = 1_800_000_000_000L
        val oldMs = now - 100L * 86_400_000L
        val offline = listOf(
            OfflineTrack(
                trackId = "t_stale", title = "Forgotten Song", artist = "Old Artist", album = "", albumId = "",
                durationMs = 200_000L, coverUrl = "", file = "a.ogg", cover = "", source = "ext",
                verified = true, bytes = 12L * 1024L * 1024L, addedAt = oldMs,
            ),
        )

        val guestReport = LibraryHygieneEngine.audit(
            playlists = emptyList(),
            offlineTracks = offline,
            localTracks = emptyList(),
            listens = emptyList(),
            isGuest = true,
            nowMs = now,
        )

        assertEquals(0, guestReport.staleDownloads.size)
        assertEquals(0L, guestReport.reclaimableBytes)
        assertEquals(100, guestReport.healthScore)
    }
}
