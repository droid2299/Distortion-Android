package com.music.spotui.data.ai

import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.music.spotui.data.GuestSession
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.LocalPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GeneratedRuntimeDeviceTest {
    @Test
    fun actualLocalRunAdvancesBeforeManualPrevious() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName.endsWith(".automixlab"))
        val guest = GuestSession.active
        val files = listOf("tone16.flac", "tone24.flac").map { name ->
            File.createTempFile("generated", ".flac", context.cacheDir).also { file ->
                instrumentation.context.assets.open(name).use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            }
        }
        // Android 15 grants audio focus only to a foreground app or playback service.
        val activity = instrumentation.startActivitySync(
            Intent(context, app.myspoti.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            withContext(Dispatchers.Main) { GuestSession.set(context, true) }
            val items = files.mapIndexed { index, file ->
                val track = LocalTrack(index + 1L, Uri.fromFile(file), file.name, "", "", 6000L, Uri.EMPTY)
                GeneratedTrackItem(file.name, file.name, "", "", "", localTrack = track)
            } + GeneratedTrackItem("remote", "Remote", "", "", "", spotifyTrackId = "fixture")
            val plan = GeneratedPlaybackEngine.plan(
                "VM", items, 0, items.map { it.localTrack }, isGuest = false,
            ) as GeneratedPlaybackPlan.MixedQueue
            val result = GeneratedPlaybackEngine.dispatchMixedEntry(context, plan, 0)
            assertTrue(result.toString(), result.started)
            val rejected = GeneratedPlaybackEngine.dispatchMixedEntry(context, plan, -1)
            assertTrue(rejected is PlaybackStartResult.Unavailable)
            withContext(Dispatchers.Main) {
                withTimeout(15000) {
                    while (GeneratedSessionTracker.activeMixedIndex != 1) delay(25)
                }
                assertEquals(Uri.fromFile(files.last()), LocalPlayer.current()?.uri)
                assertTrue(GeneratedPlaybackEngine.tryHandleMixedStep(context, -1))
                withTimeout(5000) {
                    while (LocalPlayer.current()?.uri != Uri.fromFile(files.first())) delay(25)
                }
                assertEquals(0, GeneratedSessionTracker.activeMixedIndex)
            }
        } finally {
            withContext(Dispatchers.Main) {
                GeneratedPlaybackEngine.cancelSession()
                LocalPlayer.stop()
                GuestSession.set(context, guest)
                activity.finish()
            }
            files.forEach { it.delete() }
        }
        Unit
    }

    @Test
    fun pausedOrWrongMediaCannotAcknowledgeStart() = runBlocking {
        val result = GeneratedPlaybackEngine.awaitStartupAck(
            "request", "vm", { true },
            { GeneratedPlaybackEngine.matchesPlayback("expected", "expected", false) },
            timeoutMs = 120, pollIntervalMs = 20,
        )
        assertTrue(result is PlaybackStartResult.TimedOut)
        assertFalse(GeneratedPlaybackEngine.matchesPlayback("expected", "previous", true))
    }
}
