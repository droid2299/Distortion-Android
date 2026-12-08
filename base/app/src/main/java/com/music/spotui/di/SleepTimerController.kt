package com.music.spotui.di

import android.os.Handler
import android.os.SystemClock
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow

/**
 * Sleep timer state machine extracted from [SongPlayer]: manages fixed-duration countdowns
 * (with an exponential -40 dB fade-out over the final [fadeDurationMs]) and end-of-track stop.
 */
internal class SleepTimerController(
    private val main: Handler,
    private val scope: CoroutineScope,
    private val fadeDurationMs: Long,
    private val endOfTrackMarginMs: Long,
    private val isPlaying: () -> Boolean,
    private val currentTrackKey: () -> String,
    private val getDuration: () -> Long,
    private val getCurrentPosition: () -> Long,
    private val isLocalActive: () -> Boolean,
    private val pauseRemoteSlowly: suspend (Long) -> Unit,
    private val pauseSilently: (send: Boolean) -> Unit,
    private val isCastActive: () -> Boolean,
    private val castVolume: () -> Float,
    private val setCastVolume: (Float) -> Unit,
    private val setLocalGain: (Float) -> Unit,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val onActiveChanged: (Boolean) -> Unit = {},
) {
    private val _endsAt = mutableStateOf<Long?>(null) // elapsedRealtime, or END_OF_TRACK (-1L)
    val endsAt: State<Long?> get() = _endsAt

    private var fadeJob: Job? = null
    private var trackId: String? = null

    private val expireRunnable = Runnable {
        _endsAt.value = null
        onActiveChanged(false)
        // The fade ends in the pause itself.
        if (fadeJob?.isActive != true) pauseSilently(true)
    }

    private val fadeRunnable = Runnable { startFade() }

    /** "End of track": pauses just before the item ends, or as soon as another one plays. */
    private val endOfTrackWatch = object : Runnable {
        override fun run() {
            val target = trackId ?: return
            val triggered = shouldStopAtEndOfTrack(
                targetTrackKey = target,
                currentTrackKey = currentTrackKey(),
                isPlaying = isPlaying(),
                positionMs = getCurrentPosition(),
                durationMs = getDuration(),
                marginMs = endOfTrackMarginMs,
            )
            if (triggered) {
                trackId = null
                _endsAt.value = null
                onActiveChanged(false)
                pauseSilently(true)
                return
            }
            main.postDelayed(this, END_OF_TRACK_POLL_MS)
        }
    }

    /** [minutes] null = off, 0 = at the end of the current track. */
    fun set(minutes: Int?) {
        cancelPending()
        when {
            minutes == null -> {
                _endsAt.value = null
                onActiveChanged(false)
            }
            minutes == 0 -> {
                trackId = currentTrackKey()
                _endsAt.value = END_OF_TRACK
                onActiveChanged(false)
                main.post(endOfTrackWatch)
            }
            else -> {
                val durationMs = minutes * 60_000L
                scheduleCountdown(durationMs)
            }
        }
    }

    /** Extends an active timed countdown by [extraMinutes], cancelling any in-progress fade. */
    fun extend(extraMinutes: Int): Boolean {
        if (extraMinutes <= 0) return false
        val currentEnd = _endsAt.value ?: return false
        if (currentEnd == END_OF_TRACK) return false
        val remaining = (currentEnd - elapsedRealtime()).coerceAtLeast(0L)
        cancelPending()
        scheduleCountdown(remaining + extraMinutes * 60_000L)
        return true
    }

    private fun scheduleCountdown(durationMs: Long) {
        val safeMs = durationMs.coerceAtLeast(1_000L)
        _endsAt.value = elapsedRealtime() + safeMs
        main.postDelayed(expireRunnable, safeMs)
        main.postDelayed(fadeRunnable, (safeMs - fadeDurationMs).coerceAtLeast(0L))
        onActiveChanged(true)
    }

    /** Clears all timers, fades, and UI state (e.g. on session reset). */
    fun clear() {
        cancelPending()
        _endsAt.value = null
        onActiveChanged(false)
    }

    private fun cancelPending() {
        main.removeCallbacks(expireRunnable)
        main.removeCallbacks(fadeRunnable)
        main.removeCallbacks(endOfTrackWatch)
        fadeJob?.cancel()
        fadeJob = null
        trackId = null
    }

    private fun startFade() {
        if (!isPlaying()) return
        fadeJob?.cancel()
        fadeJob = scope.launch {
            if (isLocalActive()) {
                fadeLocalOut(fadeDurationMs)
                return@launch
            }
            runCatching { pauseRemoteSlowly(fadeDurationMs) }
                .onFailure { if (it is CancellationException) throw it }
            if (isPlaying()) {
                _endsAt.value = null
                onActiveChanged(false)
                pauseSilently(false)
            }
        }
    }

    private suspend fun fadeLocalOut(ms: Long) {
        val cast = isCastActive()
        val base = if (cast) castVolume() else 1f
        fun setGain(gain: Float) = if (cast) setCastVolume(base * gain) else setLocalGain(gain)
        val startedAt = elapsedRealtime()
        try {
            while (true) {
                if (!isPlaying()) return // paused meanwhile: only the volume to put back
                val t = ((elapsedRealtime() - startedAt).toFloat() / ms).coerceIn(0f, 1f)
                if (t >= 1f) break
                setGain(fadeGain(t))
                delay(if (cast) 1_000L else 250L)
            }
            _endsAt.value = null
            onActiveChanged(false)
            pauseSilently(true)
            delay(300L) // the tail of the buffer is not heard at the old level
        } finally {
            withContext(NonCancellable) { setGain(1f) }
        }
    }

    companion object {
        const val END_OF_TRACK = -1L
        private const val END_OF_TRACK_POLL_MS = 250L

        /** Perceptual ear-curve fade gain from 1.0 (0 dB) down to 0.01 (-40 dB). */
        internal fun fadeGain(progress: Float): Float {
            val t = progress.coerceIn(0f, 1f)
            return 10.0.pow(-2.0 * t).toFloat()
        }

        internal fun shouldStopAtEndOfTrack(
            targetTrackKey: String,
            currentTrackKey: String,
            isPlaying: Boolean,
            positionMs: Long,
            durationMs: Long,
            marginMs: Long,
        ): Boolean {
            val moved = currentTrackKey.isNotBlank() && currentTrackKey != targetTrackKey
            val atEnd = durationMs > 0L && isPlaying && positionMs >= durationMs - marginMs
            return moved || atEnd
        }
    }
}
