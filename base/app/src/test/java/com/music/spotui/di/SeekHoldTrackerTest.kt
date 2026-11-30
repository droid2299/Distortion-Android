package com.music.spotui.di

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekHoldTrackerTest {
    @Test
    fun holdsWithinWindowAndDetectsLandedPosition() {
        var now = 10_000L
        val tracker = SeekHoldTracker(holdMs = 4_000L, nearMs = 2_000L, elapsedRealtime = { now })

        tracker.begin("spotify:track:abc", targetPositionMs = 60_000L, nowElapsedMs = now)
        assertTrue(tracker.isHeld("spotify:track:abc"))
        assertFalse(tracker.isHeld("spotify:track:other"))

        // Old position before seek does not land.
        now += 500L
        assertFalse(tracker.hasLanded("spotify:track:abc", reportedPositionMs = 10_000L))
        // Wrong track never lands.
        assertFalse(tracker.hasLanded("spotify:track:other", reportedPositionMs = 60_500L))
        // Position near target + elapsed playback lands.
        assertTrue(tracker.hasLanded("spotify:track:abc", reportedPositionMs = 60_600L))

        tracker.release()
        assertFalse(tracker.isHeld("spotify:track:abc"))
    }

    @Test
    fun expiresAfterHoldWindowAndClearResetsUri() {
        var now = 5_000L
        val tracker = SeekHoldTracker(holdMs = 3_000L, nearMs = 1_500L, elapsedRealtime = { now })

        tracker.begin("spotify:track:xyz", targetPositionMs = 30_000L)
        now += 2_999L
        assertTrue(tracker.isHeld("spotify:track:xyz"))
        now += 1L
        assertFalse(tracker.isHeld("spotify:track:xyz"))

        tracker.clear()
        assertFalse(tracker.hasLanded("spotify:track:xyz", reportedPositionMs = 30_000L))
    }
}
