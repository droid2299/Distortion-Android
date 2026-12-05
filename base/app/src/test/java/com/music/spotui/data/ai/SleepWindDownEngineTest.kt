package com.music.spotui.data.ai

import android.os.Handler
import android.os.Looper
import com.music.spotui.di.SleepTimerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SleepWindDownEngineTest {

    @Test
    fun windDownOrdersFromWarmOpenerDownToDeepestCalm() {
        val pool = listOf(
            WindDownTrack("hype", "Sprint Rave", "DJ Volt", "Club", "", bpm = 154.0, energy = 0.92f),
            WindDownTrack("mid", "Evening Groove", "Smooth Trio", "Dusk", "", bpm = 108.0, energy = 0.52f),
            WindDownTrack("soft", "Rain Piano", "Calm Keys", "Night", "", bpm = 78.0, energy = 0.22f),
            WindDownTrack("deep", "Midnight Ambient Lullaby", "Drift", "Sleep", "", bpm = 64.0, energy = 0.10f, lateNightPlays = 4),
            WindDownTrack("mellow", "Soft Acoustic", "Porch", "Home", "", bpm = 86.0, energy = 0.30f),
            WindDownTrack("warm", "Warm Sunset", "Breeze", "Evening", "", bpm = 98.0, energy = 0.42f),
        )
        val queue = SleepWindDownEngine.buildWindDownQueue(pool, targetMinutes = 15)
        assertEquals(5, queue.size)
        assertFalse("High-energy hype track should be excluded from calm top-5", queue.any { it.key == "hype" })
        // Calm scores must rise along the queue (energy winds down to calmest last).
        assertTrue(queue.last().calmScore >= queue.first().calmScore)
        assertEquals("deep", queue.last().key)
    }

    @Test
    fun shakeDetectorRespectsThresholdAndDebounce() {
        // Resting at 1g gravity -> no shake.
        assertFalse(SleepShakeWatcher.isShakeDetected(0f, 9.81f, 0f, 0L, 1_000L))
        // Deliberate shake (~18 m/s^2 -> net ~8.2 >= 6.8) -> detected.
        assertTrue(SleepShakeWatcher.isShakeDetected(12f, 13.5f, 0f, 0L, 5_000L))
        // Immediate repeat inside 2.5s debounce window -> ignored.
        assertFalse(SleepShakeWatcher.isShakeDetected(12f, 13.5f, 0f, 5_000L, 6_000L))
        // After debounce window -> triggers again.
        assertTrue(SleepShakeWatcher.isShakeDetected(12f, 13.5f, 0f, 5_000L, 8_000L))
    }

    @Test
    fun sleepTimerExtendAddsMinutesAndNotifiesActiveState() {
        var now = 100_000L
        val activeEvents = mutableListOf<Boolean>()
        val controller = SleepTimerController(
            main = Handler(Looper.getMainLooper()),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            fadeDurationMs = 15_000L,
            endOfTrackMarginMs = 1_000L,
            isPlaying = { true },
            currentTrackKey = { "track:1" },
            getDuration = { 180_000L },
            getCurrentPosition = { 10_000L },
            isLocalActive = { true },
            pauseRemoteSlowly = {},
            pauseSilently = {},
            isCastActive = { false },
            castVolume = { 1f },
            setCastVolume = {},
            setLocalGain = {},
            elapsedRealtime = { now },
            onActiveChanged = { activeEvents.add(it) },
        )

        assertFalse(controller.extend(10))
        controller.set(10)
        assertEquals(now + 600_000L, controller.endsAt.value)
        assertTrue(activeEvents.last())

        now += 60_000L
        assertTrue(controller.extend(5))
        assertEquals(now + 540_000L + 300_000L, controller.endsAt.value)

        controller.clear()
        assertFalse(activeEvents.last())
    }
}
