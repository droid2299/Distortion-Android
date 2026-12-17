package com.music.spotui.data.local

import android.content.Context

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestoreCapacityTest {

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
    fun oversizedReplaceRejectsBeforeMutation() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(ctx)
        ListenHistory.record(sampleListen("keep"), guest = true)
        val rows = (1..2500).map {
            ListenHistory.serialize(sampleListen("song$it").copy(album = "x".repeat(1000)))
        }
        expectInvalid(ctx, rows, BackupRestoreMode.REPLACE)
        assertEquals("keep", ListenHistory.allGuest().single().title)
    }

    @Test
    fun mergeCountsUtf8AndNewlinesAfterDeduplication() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val listen = sampleListen("boundary")
        val overhead = ListenHistory.serialize(listen.copy(album = "")).toByteArray().size + 1
        val room = ListenHistory.MAX_BYTES.toInt() - overhead
        val album = "界".repeat(room / 3) + "x".repeat(room % 3)
        val row = ListenHistory.serialize(listen.copy(album = album))
        val payload = BackupPayload(isGuestScope = true, guestListens = listOf(row))
        ListeningBackup.restoreSnapshot(ctx, payload, true, BackupRestoreMode.REPLACE)
        ListeningBackup.restoreSnapshot(ctx, payload, true, BackupRestoreMode.MERGE)
        expectInvalid(ctx, listOf(ListenHistory.serialize(sampleListen("extra"))), BackupRestoreMode.MERGE)
        assertEquals(album, ListenHistory.allGuest().single().album)
    }

    private suspend fun expectInvalid(ctx: Context, rows: List<String>, mode: BackupRestoreMode) {
        val payload = BackupPayload(isGuestScope = true, guestListens = rows)
        try {
            ListeningBackup.restoreSnapshot(ctx, payload, true, mode)
            fail("Expected capacity rejection")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
        }
    }
}
