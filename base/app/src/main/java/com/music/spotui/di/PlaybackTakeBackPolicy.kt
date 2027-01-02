package com.music.spotui.di

/**
 * Pure policy helpers for [SongPlayer] device take-back and transport timing,
 * isolated from Android `Looper`/`Handler` static initialization so JVM unit tests run directly.
 */
internal object PlaybackTakeBackPolicy {

    /**
     * Whether [SongPlayer.transport] may defer [SongPlayer.takeBackPlayback] until after dispatching
     * a command (Issue #115):
     * - Never defer on cold start or right after "Restart the player" ([devicesPrimed] == false),
     *   or while another Connect/Cast device or an ad is active, so `resume()` cannot be routed
     *   to a foreign paused `CAST_AUDIO` ad.
     * - Defer only when playback is already primed on this phone with no active remote device or ad.
     */
    fun shouldDeferTakeBackCheck(
        pullBack: Boolean,
        checkAfter: Boolean,
        activeRemote: Boolean,
        playsElsewhere: Boolean,
        adPlaying: Boolean,
        devicesPrimed: Boolean,
    ): Boolean = pullBack && checkAfter && !activeRemote && !playsElsewhere && !adPlaying && devicesPrimed
}
