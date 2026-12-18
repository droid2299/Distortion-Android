package com.music.spotui.data.local

import android.content.Context

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestoreVerificationTest {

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
    fun deletedOutputRollsBack() = verifyRollback { check(it.delete()) }

    @Test
    fun replacedOutputRollsBack() = verifyRollback { it.writeText("corrupt") }

    @Test
    fun commitUsesWriterOrderEvenIfPublishedMapReordersKeys() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        LocalPlaylists.init(ctx)
        LocalPlaylists.awaitLoaded()
        val extra = """{"legacy":[{"key":"k","uri":"content://music/1"}]}"""
        LocalPlaylists.importJson("""{"version":1,"playlists":[],"additions":$extra}""", true)
        val lists = listOf("z", "q", "c", "a").joinToString(",") { """{"id":"$it","items":[]}""" }
        val payload = BackupPayload(
            isGuestScope = true,
            localPlaylistsJson = """{"version":1,"playlists":[$lists],"additions":{}}""",
        )
        val result = ListeningBackup.restoreSnapshot(ctx, payload, true, BackupRestoreMode.REPLACE)
        assertEquals(4, result.playlistsInStore)
        assertTrue(LocalPlaylists.exportJson().contains("legacy"))
    }

    private fun verifyRollback(tamper: (File) -> Unit) = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(ctx)
        ListenHistory.record(sampleListen("old"), guest = true)
        val file = File(ctx.filesDir, "guest_listen_history.jsonl")
        val original = file.readBytes()
        var injected = false
        ListeningBackup.onFaultPointForTest = {
            if (it == ListeningBackup.RestoreFaultPoint.AFTER_MOODS_WRITE_BEFORE_COMMIT) {
                tamper(file)
                injected = true
            }
        }
        try {
            val rows = listOf(ListenHistory.serialize(sampleListen("new")))
            val payload = BackupPayload(isGuestScope = true, guestListens = rows)
            ListeningBackup.restoreSnapshot(ctx, payload, true, BackupRestoreMode.REPLACE)
            fail("Restore must not accept damaged output")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.IO_ERROR, e.code)
        } finally {
            ListeningBackup.onFaultPointForTest = null
        }
        assertTrue(injected)
        assertTrue(original.contentEquals(file.readBytes()))
        assertEquals("old", ListenHistory.allGuest().single().title)
    }
}
