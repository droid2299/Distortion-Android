package com.music.spotui.di

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlayerResiliencePolicyTest {

    @Test
    fun bufferDurationsAreOrderedAndResilientForSpottyCellular() {
        assertTrue(LocalPlayerResiliencePolicy.BUFFER_FOR_PLAYBACK_MS <= LocalPlayerResiliencePolicy.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertTrue(LocalPlayerResiliencePolicy.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS <= LocalPlayerResiliencePolicy.MIN_BUFFER_MS)
        assertTrue(LocalPlayerResiliencePolicy.MIN_BUFFER_MS < LocalPlayerResiliencePolicy.MAX_BUFFER_MS)
        assertTrue(LocalPlayerResiliencePolicy.MIN_BUFFER_MS >= 20_000)
    }

    @Test
    fun transientNetworkErrorsReconnectWhilePermanentErrorsFailFast() {
        assertTrue(LocalPlayerResiliencePolicy.isTransientNetworkError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null))
        assertTrue(LocalPlayerResiliencePolicy.isTransientNetworkError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null))
        assertTrue(LocalPlayerResiliencePolicy.isTransientNetworkError(PlaybackException.ERROR_CODE_TIMEOUT, null))
        assertTrue(LocalPlayerResiliencePolicy.isTransientNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 503))

        // Permanent failures must NOT loop reconnects.
        assertFalse(LocalPlayerResiliencePolicy.isTransientNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404))
        assertFalse(LocalPlayerResiliencePolicy.isTransientNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403))
        assertFalse(LocalPlayerResiliencePolicy.isTransientNetworkError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null))
    }

    @Test
    fun backoffGrowsExponentiallyWithinBounds() {
        assertEquals(1_000L, LocalPlayerResiliencePolicy.backoffMs(1))
        assertEquals(2_000L, LocalPlayerResiliencePolicy.backoffMs(2))
        assertEquals(4_000L, LocalPlayerResiliencePolicy.backoffMs(3))
        assertEquals(4_000L, LocalPlayerResiliencePolicy.backoffMs(10))
    }
}
