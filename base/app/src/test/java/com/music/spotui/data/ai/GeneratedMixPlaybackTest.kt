package com.music.spotui.data.ai

import com.music.spotui.data.local.ListenHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeneratedMixPlaybackTest {
    private fun track(id: String) = DailyMixTrack(
        key = id, title = id, artist = "Artist", artists = listOf("Artist"), album = "Album",
        coverUri = "", spotifyTrackId = id, source = ListenHistory.Source.SPOTIFY,
        playCount = 1, score = 1.0,
    )

    @Test fun selectingLaterTrackUsesPlayableContextAndKeepsOrder() {
        val request = requireNotNull(LocalMixPlayback.spotifyRequest(listOf(track("first"), track("second")), 1))
        assertEquals("spotify:track:second", request.contextUri)
        assertEquals("spotify:track:second", request.selected.url)
        assertEquals(listOf("spotify:track:first", "spotify:track:second"), request.order)
    }

    @Test fun localOnlyOrOutOfRangeSelectionDoesNotStartAnotherSong() {
        val tracks = listOf(track(""), track("second"))
        assertNull(LocalMixPlayback.spotifyRequest(tracks, 0))
        assertNull(LocalMixPlayback.spotifyRequest(tracks, 2))
    }

    @Test fun spotifyTrackIdsForSaveDeduplicatesAndReportsOmittedLocalTracks() {
        val tracks = listOf(
            track("sp1"),
            track(""),
            track("sp2"),
            track("sp1"),
            track(""),
        )
        val ids = LocalMixPlayback.spotifyTrackIdsForSave(tracks)
        assertEquals(listOf("sp1", "sp2"), ids)
        assertEquals(3, tracks.size - ids.size)
    }

    @Test fun reg003A_selectingRow3SendsRealPlayableContextPreservesOrderAndRejectsSyntheticFault() {
        val tracks = listOf(track("row1"), track("row2"), track("row3"), track("row4"))
        val request = requireNotNull(LocalMixPlayback.spotifyRequest(tracks, 2))
        assertEquals("spotify:track:row3", request.contextUri)
        assertEquals("spotify:track:row3", request.selected.url)
        assertEquals(
            listOf("spotify:track:row1", "spotify:track:row2", "spotify:track:row3", "spotify:track:row4"),
            request.order,
        )

        // Characterize the original pre-#86 fault: synthetic distortion:* contexts must be rejected.
        var rejectedSynthetic = false
        try {
            GeneratedPlaybackPlan.SpotifyQueue(
                contextUri = "distortion:daily_mix:morning",
                selected = request.selected,
                songs = request.songs,
                order = request.order,
                selectedOrderIndex = 2,
                mixTitle = "Morning Mix",
                sessionRevision = "rev-fault",
            )
        } catch (_: IllegalArgumentException) {
            rejectedSynthetic = true
        }
        org.junit.Assert.assertTrue("Synthetic distortion:* Spotify context must be rejected", rejectedSynthetic)
    }

    @Test fun reg003_isTrackCurrentMatchesExactRowIdentityAcrossSpotifyLocalAndVolumes() {
        val spTrack = track("row3")
        val primaryLocal = DailyMixTrack(
            key = "local:ms:42",
            title = "Primary 42",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Album",
            coverUri = "",
            spotifyTrackId = "",
            source = ListenHistory.Source.LOCAL,
            playCount = 1,
            score = 1.0,
            mediaUri = "content://media/external/audio/media/42",
            mediaStoreId = 42L,
        )
        val sdcardLocal = primaryLocal.copy(
            key = "local:uri:content://media/sdcard/audio/media/42",
            title = "SDCard 42",
            mediaUri = "content://media/sdcard/audio/media/42",
        )

        org.junit.Assert.assertTrue(LocalMixPlayback.isTrackCurrent(spTrack, "spotify:track:row3"))
        org.junit.Assert.assertFalse(LocalMixPlayback.isTrackCurrent(spTrack, "spotify:track:row1"))
        org.junit.Assert.assertTrue(LocalMixPlayback.isTrackCurrent(primaryLocal, "local:42"))
        org.junit.Assert.assertTrue(
            LocalMixPlayback.isTrackCurrent(
                primaryLocal,
                currentUri = "local:42",
                currentMediaUri = "content://media/external_primary/audio/media/42",
            ),
        )
        org.junit.Assert.assertFalse(
            "Distinct volume sharing numeric ID 42 must not falsely highlight",
            LocalMixPlayback.isTrackCurrent(
                sdcardLocal,
                currentUri = "local:42",
                currentMediaUri = "content://media/external_primary/audio/media/42",
            ),
        )
        org.junit.Assert.assertTrue(
            LocalMixPlayback.isTrackCurrent(
                sdcardLocal,
                currentUri = "local:42",
                currentMediaUri = "content://media/sdcard/audio/media/42",
            ),
        )
    }
}
