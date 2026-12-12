package com.music.spotui.data.ai

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalTrack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
