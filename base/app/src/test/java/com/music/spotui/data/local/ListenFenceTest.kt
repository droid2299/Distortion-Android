package com.music.spotui.data.local

import android.content.Context
import com.music.spotui.di.ListenTracker
import com.music.spotui.data.entity.SongsModel
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListenFenceTest {

    private fun sampleListen(title: String, at: Long = 1_700_000_000_000L) = ListenHistory.Listen(
        atMs = at,
        key = "spotify:track:$title",
        title = title,
        artist = "Artist",
        album = "Album",
        cover = "",
        playedMs = 60_000L,
        source = ListenHistory.Source.SPOTIFY,
    )

    @Test
    fun switchDuringRestoreFlushesOnce() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(ctx)
        assertTrue(ListenHistory.claim("A"))
        var now = 100L
        val tracker = ListenTracker(
            elapsedRealtime = { now },
            currentOwnerKey = { "A" },
            requireVerifiedOwner = true,
            onRecordForOwner = { listen, guest, owner -> ListenHistory.record(listen, guest, owner) },
        )
        val song = SongsModel(1, "A", "album", "artist", "", "spotify:track:1")
        tracker.update(song.url, song, ListenHistory.Source.SPOTIFY, true, false)
        now += 42000L
        BackupWriteFence.withRestoreFence {
            tracker.seal(0L, true, "A")
            ListenHistory.markSessionUnverified()
            ListenHistory.record(sampleListen("stale"), false, "A")
        }
        assertTrue(ListenHistory.all().isEmpty())
        assertTrue(ListenHistory.claim("B"))
        assertTrue(ListenHistory.all().isEmpty())
        assertTrue(ListenHistory.claim("A"))
        assertEquals(42_000L, ListenHistory.all().single().playedMs)
        tracker.resetAndDrain()
        assertEquals("eligible switched listen disappeared", 1, ListenHistory.all().size)
    }


    @Test
    fun recoveryDefersUntilVerifiedAndRejectsStaleOwner() {
        ListenHistory.init(ApplicationProvider.getApplicationContext<Context>())
        assertTrue(ListenHistory.claim("A"))
        try {
            BackupWriteFence.withRestoreFence {
                ListenHistory.record(sampleListen("wrong"), false, "B")
                ListenHistory.record(sampleListen("right"), false, "A")
                BackupWriteFence.markRecoveryRequired(false)
            }
            ListenHistory.record(sampleListen("later"), false, "A")
            assertTrue(ListenHistory.all().isEmpty())
        } finally {
            BackupWriteFence.withRestoreFence { BackupWriteFence.clearRecoveryRequired() }
        }
        assertEquals(listOf("right", "later"), ListenHistory.all().map { it.title })
    }
}
