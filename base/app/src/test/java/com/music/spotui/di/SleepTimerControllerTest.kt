package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class SleepTimerControllerTest {
    @Test
    fun fadeGainFollowsPerceptualCurveAndClampsBounds() {
        assertEquals(1.0f, SleepTimerController.fadeGain(-0.5f), 1e-4f)
        assertEquals(1.0f, SleepTimerController.fadeGain(0.0f), 1e-4f)
        assertEquals(0.1f, SleepTimerController.fadeGain(0.5f), 1e-4f)
        assertEquals(0.01f, SleepTimerController.fadeGain(1.0f), 1e-4f)
        assertEquals(0.01f, SleepTimerController.fadeGain(2.0f), 1e-4f)
    }

    @Test
    fun endOfTrackPredicateDetectsTrackChangeAndEndMargin() {
        assertFalse(
            SleepTimerController.shouldStopAtEndOfTrack(
                targetTrackKey = "spotify:track:a",
                currentTrackKey = "spotify:track:a",
                isPlaying = true,
                positionMs = 100_000L,
                durationMs = 200_000L,
                marginMs = 700L,
            )
        )
        assertTrue(
            SleepTimerController.shouldStopAtEndOfTrack(
                targetTrackKey = "spotify:track:a",
                currentTrackKey = "spotify:track:a",
                isPlaying = true,
                positionMs = 199_400L,
                durationMs = 200_000L,
                marginMs = 700L,
            )
        )
        assertFalse(
            SleepTimerController.shouldStopAtEndOfTrack(
                targetTrackKey = "spotify:track:a",
                currentTrackKey = "spotify:track:a",
                isPlaying = false,
                positionMs = 199_900L,
                durationMs = 200_000L,
                marginMs = 700L,
            )
        )
        assertTrue(
            SleepTimerController.shouldStopAtEndOfTrack(
                targetTrackKey = "spotify:track:a",
                currentTrackKey = "spotify:track:b",
                isPlaying = true,
                positionMs = 1_000L,
                durationMs = 200_000L,
                marginMs = 700L,
            )
        )
    }

    @Test
    fun setAndClearUpdateEndsAtState() {
        val now = 50_000L
        val controller = SleepTimerController(
            main = Handler(Looper.getMainLooper()),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            fadeDurationMs = 10_000L,
            endOfTrackMarginMs = 700L,
            isPlaying = { true },
            currentTrackKey = { "spotify:track:a" },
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
        )

        assertNull(controller.endsAt.value)
        controller.set(0)
        assertEquals(SleepTimerController.END_OF_TRACK, controller.endsAt.value)
        controller.set(15)
        assertEquals(now + 15 * 60_000L, controller.endsAt.value)
        controller.set(null)
        assertNull(controller.endsAt.value)
        controller.set(5)
        controller.clear()
        assertNull(controller.endsAt.value)
    }
}
