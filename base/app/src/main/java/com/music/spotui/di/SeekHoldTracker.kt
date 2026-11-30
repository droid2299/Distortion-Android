package com.music.spotui.di

import android.os.SystemClock

/**
 * Tracks an in-flight optimistic seek so stale engine polls do not snap the progress bar back
 * before the player confirms the requested position.
 */
internal class SeekHoldTracker(
    private val holdMs: Long,
    private val nearMs: Long,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
) {
    @Volatile private var uri = ""
    @Volatile private var targetMs = 0L
    @Volatile private var startedAtMs = 0L
    @Volatile private var untilMs = 0L

    val currentUri: String get() = uri

    fun begin(itemUri: String, targetPositionMs: Long, nowElapsedMs: Long = elapsedRealtime()) {
        uri = itemUri
        targetMs = targetPositionMs
        startedAtMs = nowElapsedMs
        untilMs = nowElapsedMs + holdMs
    }

    fun isHeld(itemUri: String, nowElapsedMs: Long = elapsedRealtime()): Boolean =
        itemUri == uri && nowElapsedMs < untilMs

    /** True when the reported engine position matches the requested seek target (accounting for elapsed playback). */
    fun hasLanded(itemUri: String?, reportedPositionMs: Long, nowElapsedMs: Long = elapsedRealtime()): Boolean {
        if (itemUri != uri) return false
        val played = (nowElapsedMs - startedAtMs).coerceAtLeast(0L)
        return reportedPositionMs >= targetMs - nearMs && reportedPositionMs <= targetMs + played + nearMs
    }

    fun release() {
        untilMs = 0L
    }

    fun clear() {
        untilMs = 0L
        uri = ""
    }
}
