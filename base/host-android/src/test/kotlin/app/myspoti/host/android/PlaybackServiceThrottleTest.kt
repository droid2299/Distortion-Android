package app.myspoti.host.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackServiceThrottleTest {
    private fun info(posMs: Long, playing: Boolean = true, title: String = "Song") = NowPlayingInfo(
        id = "track-1",
        title = title,
        artist = "Artist",
        album = "Album",
        coverUrl = null,
        durationMs = 180_000L,
        positionMs = posMs,
        playing = playing,
    )

    @Test fun firstStateAlwaysPublishes() {
        assertTrue(NowPlayingInfo.shouldPublish(null, info(0L)))
    }

    @Test fun smallPositionTicksStayThrottledUntilTenSecondsSinceLastPublish() {
        val published = info(1_000L)
        assertFalse(NowPlayingInfo.shouldPublish(published, info(2_000L)))
        assertFalse(NowPlayingInfo.shouldPublish(published, info(9_500L)))
        assertFalse(NowPlayingInfo.shouldPublish(published, info(10_999L)))
        // Once 10s have elapsed since lastPublished (even across 1s ticks), it republishes.
        assertTrue(NowPlayingInfo.shouldPublish(published, info(11_000L)))
    }

    @Test fun stateChangeAlwaysPublishesImmediately() {
        val published = info(1_000L, playing = true)
        assertTrue(NowPlayingInfo.shouldPublish(published, info(1_500L, playing = false)))
        assertTrue(NowPlayingInfo.shouldPublish(published, info(1_500L, title = "Next Song")))
    }
}
