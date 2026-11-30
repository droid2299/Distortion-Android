package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTrackerTest {
    private fun song(id: Int, title: String) = SongsModel(
        id = id,
        title = title,
        album = "Album $id",
        singer = "Artist $id",
        coverUri = "",
        url = "spotify:track:id$id",
        spotifyTrackId = "id$id",
    )

    @Test
    fun accumulatesOnlyPlayingTimeAndFlushesOnTrackOrModeChange() {
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        val recorded = mutableListOf<Pair<ListenHistory.Listen, Boolean>>()
        val tracker = ListenTracker(
            elapsedRealtime = { elapsed },
            currentTimeMillis = { wall },
            onRecord = { listen, guest -> recorded += listen to guest },
        )

        val first = song(1, "Track One")
        val second = song(2, "Track Two")

        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 20_000L
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        // Paused for 60s: must not count toward playedMs.
        elapsed += 60_000L
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 15_000L
        // Switch track -> flushes Track One with 35s played.
        wall += 95_000L
        tracker.update("spotify:track:2", second, ListenHistory.Source.DOWNLOAD, isPlaying = true, isGuest = false)

        assertEquals(1, recorded.size)
        assertEquals("Track One", recorded[0].first.title)
        assertEquals(35_000L, recorded[0].first.playedMs)
        assertEquals(ListenHistory.Source.SPOTIFY, recorded[0].first.source)
        assertFalse(recorded[0].second)

        // Switching from account to guest flushes Track Two under account, then starts guest listen.
        elapsed += 40_000L
        tracker.update("spotify:track:2", second, ListenHistory.Source.DOWNLOAD, isPlaying = true, isGuest = true)
        assertEquals(2, recorded.size)
        assertEquals("Track Two", recorded[1].first.title)
        assertEquals(40_000L, recorded[1].first.playedMs)
        assertFalse(recorded[1].second)

        elapsed += 32_000L
        tracker.update("", null, ListenHistory.Source.LOCAL, isPlaying = false, isGuest = true)
        assertEquals(3, recorded.size)
        assertEquals(32_000L, recorded[2].first.playedMs)
        assertTrue(recorded[2].second)
    }
}
