package com.music.spotui.data.local

import android.content.Context

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryTransferTest {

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
    fun interruptedLegacyTransferNeverAssignsUnknownBytes() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(ctx)
        val bytes = ListenHistory.serialize(sampleListen("B")) + "\n"
        File(ctx.filesDir, "listen_history.jsonl").writeText(bytes)
        assertTrue(ListenHistory.all().isEmpty())
        assertTrue(ListenHistory.claim("A"))
        assertTrue(ListenHistory.all().isEmpty())
        assertEquals(bytes, File(ctx.filesDir, "unclaimed-history").listFiles()!!.single().readText())
    }

    @Test
    fun restartAfterReservationLeavesParkedBytesForCorrectOwner() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val parked = File(ctx.filesDir, "listen-history/B.jsonl")
        parked.parentFile!!.mkdirs()
        parked.writeText(ListenHistory.serialize(sampleListen("B")) + "\n")
        File(ctx.filesDir, "listen_history.owner").writeText("B")
        ListenHistory.init(ctx)
        assertTrue(ListenHistory.claim("A"))
        assertTrue(ListenHistory.all().isEmpty())
        assertTrue(ListenHistory.claim("B"))
        assertEquals(listOf("B"), ListenHistory.all().map { it.title })
        assertFalse(parked.exists())
    }

    @Test
    fun failedClearPreservesStampAndNextAccountIsEmpty() {
        ListenHistory.init(ApplicationProvider.getApplicationContext<Context>())
        assertTrue(ListenHistory.claim("A"))
        ListenHistory.record(sampleListen("private"))
        try {
            ListenHistory.deleteFileForTest = { false }
            ListenHistory.clearForAccount("A")
            assertEquals("A", ListenHistory.currentOwnerKey())
            assertFalse(ListenHistory.isOwnerVerified())
        } finally {
            ListenHistory.deleteFileForTest = { it.delete() }
        }
        assertTrue(ListenHistory.claim("B"))
        assertTrue(ListenHistory.all().isEmpty())
    }
}
