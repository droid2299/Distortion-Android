package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTransportPolicyTest {

    @Test
    fun rapidSongSelectionPreemptsInFlightTransportImmediately() {
        // Explicit song pick (preempt = true) cancels an in-flight slow request even at 50ms.
        assertTrue(PlaybackTransportPolicy.shouldCancelInFlight(preempt = true, activeJobRunning = true, heldMs = 50L))
        assertFalse(PlaybackTransportPolicy.shouldCancelInFlight(preempt = true, activeJobRunning = false, heldMs = 50L))

        // Non-preempting commands only cancel once stuck >= TRANSPORT_STUCK_MS.
        assertFalse(PlaybackTransportPolicy.shouldCancelInFlight(preempt = false, activeJobRunning = true, heldMs = 1_500L))
        assertTrue(PlaybackTransportPolicy.shouldCancelInFlight(preempt = false, activeJobRunning = true, heldMs = PlaybackTransportPolicy.TRANSPORT_STUCK_MS))
    }

    @Test
    fun freshLocalDeviceListDefersPreTapDeviceRoundTripWhileRemoteOrAdStillPreChecks() {
        // Primed & fresh local phone playback: defer device refresh so tap dispatches immediately.
        assertTrue(
            PlaybackTransportPolicy.shouldDeferPlaySongDeviceCheck(
                nowElapsedMs = 5_000L,
                devicesFreshUntilMs = 10_000L,
                activeRemote = false,
                playsElsewhere = false,
                adPlaying = false,
            ),
        )
        // Stale device list (expired or cold start = 0): pre-check before play.
        assertFalse(
            PlaybackTransportPolicy.shouldDeferPlaySongDeviceCheck(
                nowElapsedMs = 10_000L,
                devicesFreshUntilMs = 10_000L,
                activeRemote = false,
                playsElsewhere = false,
                adPlaying = false,
            ),
        )
        // Active remote or ad state: always pre-check.
        assertFalse(
            PlaybackTransportPolicy.shouldDeferPlaySongDeviceCheck(
                nowElapsedMs = 5_000L,
                devicesFreshUntilMs = 10_000L,
                activeRemote = true,
                playsElsewhere = false,
                adPlaying = false,
            ),
        )
        assertFalse(
            PlaybackTransportPolicy.shouldDeferPlaySongDeviceCheck(
                nowElapsedMs = 5_000L,
                devicesFreshUntilMs = 10_000L,
                activeRemote = false,
                playsElsewhere = true,
                adPlaying = false,
            ),
        )
        assertFalse(
            PlaybackTransportPolicy.shouldDeferPlaySongDeviceCheck(
                nowElapsedMs = 5_000L,
                devicesFreshUntilMs = 10_000L,
                activeRemote = false,
                playsElsewhere = false,
                adPlaying = true,
            ),
        )
    }

    @Test
    fun slowNetworkPendingHoldExtendsWhileTransportIsInFlight() {
        assertEquals(
            PlaybackTransportPolicy.PENDING_SLOW_NETWORK_MS,
            PlaybackTransportPolicy.pendingHoldMs(defaultHoldMs = 6_000L, transportInFlight = true),
        )
        assertEquals(
            6_000L,
            PlaybackTransportPolicy.pendingHoldMs(defaultHoldMs = 6_000L, transportInFlight = false),
        )
    }

    @Test
    fun playCheckExitsImmediatelyWhenOfflineOrSuperseded() {
        assertTrue(PlaybackTransportPolicy.shouldRetryPlayCheck(attempt = 0, isLatest = true, isOnline = true))
        assertFalse(PlaybackTransportPolicy.shouldRetryPlayCheck(attempt = 0, isLatest = true, isOnline = false))
        assertFalse(PlaybackTransportPolicy.shouldRetryPlayCheck(attempt = 0, isLatest = false, isOnline = true))
        assertFalse(PlaybackTransportPolicy.shouldRetryPlayCheck(attempt = 1, isLatest = true, isOnline = true))
    }

    @Test
    fun deviceListOnlyMarkedFreshWhenRefreshSucceededWithNoRemoteActive() {
        assertTrue(PlaybackTransportPolicy.shouldMarkDevicesFresh(refreshSucceeded = true, hasRemoteActive = false))
        assertFalse(PlaybackTransportPolicy.shouldMarkDevicesFresh(refreshSucceeded = false, hasRemoteActive = false))
        assertFalse(PlaybackTransportPolicy.shouldMarkDevicesFresh(refreshSucceeded = true, hasRemoteActive = true))
    }
}
