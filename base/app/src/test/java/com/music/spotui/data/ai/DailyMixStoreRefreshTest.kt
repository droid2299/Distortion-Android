package com.music.spotui.data.ai

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.myspoti.automix.TrackAnalysis
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class DailyMixStoreRefreshTest {
    @Test fun fullGuestHistoryRecomputesWhenAnItemIsReplaced() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        GuestListening.init(context)
        DailyMixStore.invalidate()
        fun track(id: Int) = LocalTrack(id.toLong(), Uri.parse("content://music/$id"), "Song $id", "Artist $id", "", 120_000, Uri.EMPTY)
        (1..50).forEach { GuestListening.record(track(it)) }
        val first = DailyMixStore.ensureLoaded(context, isGuest = true, featureLookup = { _, _, _ -> null })
        GuestListening.record(track(51))
        assertEquals(50, GuestListening.recent.value.size)
        val updated = DailyMixStore.ensureLoaded(context, isGuest = true, featureLookup = { _, _, _ -> null })
        assertNotSame(first, updated)
    }

    @Test fun slowerEarlierComputationCannotOverwriteNewerSnapshot() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        GuestListening.init(context)
        DailyMixStore.invalidate()
        fun track(id: Int) = LocalTrack(id.toLong(), Uri.parse("content://music/race-$id"), "Race Song $id", "Race Artist $id", "", 120_000, Uri.EMPTY)
        (1..6).forEach { GuestListening.record(track(it)) }

        val slowEntered = CountDownLatch(1)
        val allowSlowToFinish = CountDownLatch(1)
        val slowDeferred = async(Dispatchers.IO) {
            DailyMixStore.ensureLoaded(context, isGuest = true, force = true, featureLookup = { _, _, _ ->
                slowEntered.countDown()
                allowSlowToFinish.await(5, TimeUnit.SECONDS)
                null
            })
        }
        assertTrue("Slow computation should start", slowEntered.await(5, TimeUnit.SECONDS))

        // Record a new track and let a newer fast request finish first.
        GuestListening.record(track(99))
        val newer = DailyMixStore.ensureLoaded(context, isGuest = true, force = true, featureLookup = { _, _, _ -> null })
        assertSame(newer, DailyMixStore.snapshot.value)

        // Release the slower earlier request; it must NOT replace the newer snapshot.
        allowSlowToFinish.countDown()
        val slowResult = slowDeferred.await()
        assertSame(newer, DailyMixStore.snapshot.value)
        assertSame(newer, slowResult)
    }

    @Test fun audioFeatureIndexDoesNotPermanentlyCacheNullMisses() {
        LocalAudioFeatureIndex.clear()
        val track = LocalTrack(77L, Uri.parse("content://music/77"), "Analyzed Later", "Artist", "", 180_000, Uri.EMPTY)
        var calls = AtomicInteger(0)
        var available: TrackAnalysis? = null

        val first = LocalAudioFeatureIndex.lookup("local:77", localTrack = track) {
            calls.incrementAndGet()
            available
        }
        assertNull(first)
        assertEquals(1, calls.get())

        // Analysis becomes available later -> must not stay stuck on cached null.
        available = TrackAnalysis(
            duration = 180.0,
            contentStart = 0.0,
            contentEnd = 180.0,
            loudnessDb = -9.5,
            key = 2,
            keyStrength = 0.8,
            bpm = 124.0,
            steady = true,
            head = null,
            tail = null,
            beats = doubleArrayOf(0.0, 0.5, 1.0, 1.5),
            barStarts = doubleArrayOf(0.0, 2.0),
            barDb = floatArrayOf(-10f, -9f),
            barLowDb = floatArrayOf(-12f, -10f),
            barHighDb = floatArrayOf(-20f, -18f),
            barCentre = floatArrayOf(0f, 0f),
            barNovelty = floatArrayOf(0.1f, 0.2f),
            phraseOffset = 0,
            stereo = true,
            headDown = Double.NaN,
            tailDown = Double.NaN,
            barVocalRisk = floatArrayOf(0.4f, 0.5f),
        )
        val second = LocalAudioFeatureIndex.lookup("local:77", localTrack = track) {
            calls.incrementAndGet()
            available
        }
        assertNotNull(second)
        assertEquals(124.0, second!!.bpm, 0.01)
        assertEquals(2, calls.get())

        // Subsequent lookup hits cache without re-reading analysis.
        val third = LocalAudioFeatureIndex.lookup("local:77", localTrack = track) {
            calls.incrementAndGet()
            null
        }
        assertEquals(second, third)
        assertEquals(2, calls.get())
    }
}
