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
}
