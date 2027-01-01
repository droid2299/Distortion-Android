package com.music.spotui.di

/**
 * Pure policy helpers for [SongPlayer] transport preemption, pre-tap device check caching,
 * and adaptive pending hold on spotty mobile networks.
 */
internal object PlaybackTransportPolicy {

    const val TRANSPORT_STUCK_MS = 3_000L
    const val PENDING_NORMAL_MS = 6_000L
    const val PENDING_SLOW_NETWORK_MS = 12_000L

    /**
     * Whether a new transport command should cancel an already-running transport immediately:
     * - Explicit song picks (`preempt = true`) always supersede an older in-flight play/check so
     *   rapid taps on spotty mobile data never queue behind a 3-15s hanging request.
     * - Other commands cancel the active transport only once it has been stuck for [TRANSPORT_STUCK_MS].
     */
    fun shouldCancelInFlight(preempt: Boolean, activeJobRunning: Boolean, heldMs: Long): Boolean =
        activeJobRunning && (preempt || heldMs >= TRANSPORT_STUCK_MS)

    /**
     * Whether `playSong()` may defer [SongPlayer.takeBackPlayback] until after dispatching
     * `player.play` so normal phone taps do not stall behind a 2s device-list round trip.
     */
    fun shouldDeferPlaySongDeviceCheck(
        nowElapsedMs: Long,
        devicesFreshUntilMs: Long,
        activeRemote: Boolean,
        playsElsewhere: Boolean,
        adPlaying: Boolean,
    ): Boolean = !activeRemote && !playsElsewhere && !adPlaying && nowElapsedMs < devicesFreshUntilMs

    /**
     * Pending UI hold duration before reconciling back to old page state: extended while a
     * transport is actively in flight so spotty mobile data does not prematurely snap the UI
     * back to the previous track before the selected track starts.
     */
    fun pendingHoldMs(defaultHoldMs: Long, transportInFlight: Boolean): Long =
        if (transportInFlight) maxOf(defaultHoldMs, PENDING_SLOW_NETWORK_MS) else defaultHoldMs
}
