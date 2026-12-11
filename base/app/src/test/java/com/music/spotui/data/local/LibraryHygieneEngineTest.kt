package com.music.spotui.data.local

import android.net.Uri
import com.music.spotui.data.offline.OfflineTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryHygieneEngineTest {

    @Test
    fun normalizeTitleStripsRemasterDeluxeAndFeatMarkers() {
        assertEquals("bohemian rhapsody", LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody (Remastered 2011)"))
        assertEquals("bohemian rhapsody", LibraryHygieneEngine.normalizeTitle("Bohemian Rhapsody - Radio Edit"))
        assertEquals("starboy", LibraryHygieneEngine.normalizeTitle("Starboy [Deluxe] feat. Daft Punk"))
    }

    @Test
    fun auditDetectsDuplicatesMissingLinksStaleDownloadsAndLocalDupes() {
        val now = 1_800_000_000_000L
        val oldMs = now - 90L * 86_400_000L
        val recentMs = now - 10L * 86_400_000L

        val playlist = LocalPlaylist(
            id = "p1",
            name = "Road Trip",
            createdAt = now,
            items = listOf(
                LocalItem("k1", "file:///music/a.flac", "Dreams", "Fleetwood Mac", "Rumours", 257_000L, ""),
                LocalItem("k2", "file:///music/a_remaster.flac", "Dreams (Remastered 2004)", "Fleetwood Mac", "Rumours", 257_500L, ""),
                LocalItem("k3", "file:///music/deleted.mp3", "Ghost Track", "Unknown", "", 180_000L, ""),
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
            LocalTrack(2L, Uri.parse("content://media/2"), "Dreams (Remastered)", "Fleetwood Mac", "Rumours", 258_000L, Uri.EMPTY, folder = "Music/B"),
        )

        val report = LibraryHygieneEngine.audit(
            playlists = listOf(playlist),
            offlineTracks = offline,
            localTracks = locals,
            listens = listens,
            isGuest = false,
            nowMs = now,
            uriExists = { it != "file:///music/deleted.mp3" },
        )

        assertEquals(1, report.duplicatePlaylistTracks.size)
        assertEquals("k2", report.duplicatePlaylistTracks.first().itemKey)
        assertEquals(1, report.missingPlaylistEntries.size)
        assertEquals("k3", report.missingPlaylistEntries.first().itemKey)
        assertEquals(1, report.staleDownloads.size)
        assertEquals("t_stale", report.staleDownloads.first().trackId)
        assertEquals(10L * 1024L * 1024L, report.reclaimableBytes)
        assertEquals(1, report.duplicateLocalFiles.size)
        assertTrue(report.healthScore in 1..99)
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
