package com.music.spotui.di

import androidx.media3.common.PlaybackException

/**
 * Pure resilience policy for [LocalPlayer] buffering and transient network error recovery on
 * spotty mobile data connections.
 */
internal object LocalPlayerResiliencePolicy {

    /** Larger forward buffer (20s..90s) absorbs brief cellular dead zones without stuttering. */
    const val MIN_BUFFER_MS = 20_000
    const val MAX_BUFFER_MS = 90_000
    /** Keep initial startup snappy (1.5s) while giving rebuffer enough headroom (3s). */
    const val BUFFER_FOR_PLAYBACK_MS = 1_500
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 3_000

    /** Max bounded retries for a streamed extension track on transient network dropouts. */
    const val STREAM_RECONNECT_MAX_TRIES = 3

    /** True only for transient connectivity/timeout/5xx errors (never 404/403/codec errors). */
    fun isTransientNetworkError(errorCode: Int, httpStatus: Int?): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_TIMEOUT -> true
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> httpStatus != null && httpStatus >= 500
        else -> false
    }

    /** Bounded exponential backoff (1s, 2s, 4s) for attempt 1..[STREAM_RECONNECT_MAX_TRIES]. */
    fun backoffMs(attempt: Int): Long {
        val clamped = attempt.coerceIn(1, STREAM_RECONNECT_MAX_TRIES)
        return (1_000L shl (clamped - 1)).coerceAtMost(8_000L)
    }
}
