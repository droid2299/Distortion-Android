package com.music.spotui.di

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongPlayerTakeBackPolicyTest {

    @Test
    fun issue115_neverDefersTakeBackCheckAfterRestartOrDuringRemoteOrAdState() {
        // Cold start / right after "Restart the player" (devicesPrimed = false): must check BEFORE resume!
        assertFalse(
            PlaybackTakeBackPolicy.shouldDeferTakeBackCheck(
                pullBack = true,
                checkAfter = true,
                activeRemote = false,
                playsElsewhere = false,
                adPlaying = false,
                devicesPrimed = false,
            ),
        )
        // Foreign CAST_AUDIO active (playsElsewhere = true): must pull back BEFORE resume!
        assertFalse(
            PlaybackTakeBackPolicy.shouldDeferTakeBackCheck(
                pullBack = true,
                checkAfter = true,
                activeRemote = false,
                playsElsewhere = true,
                adPlaying = false,
                devicesPrimed = true,
            ),
        )
        // Ad playing flag active: must check BEFORE resume!
        assertFalse(
            PlaybackTakeBackPolicy.shouldDeferTakeBackCheck(
                pullBack = true,
                checkAfter = true,
                activeRemote = false,
                playsElsewhere = false,
                adPlaying = true,
                devicesPrimed = true,
            ),
        )
        // Normal phone playback with primed local device list: may defer checkAfter for zero tap latency.
        assertTrue(
            PlaybackTakeBackPolicy.shouldDeferTakeBackCheck(
                pullBack = true,
                checkAfter = true,
                activeRemote = false,
                playsElsewhere = false,
                adPlaying = false,
                devicesPrimed = true,
            ),
        )
    }
}
