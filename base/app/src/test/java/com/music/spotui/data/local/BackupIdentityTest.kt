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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupIdentityTest {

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
    fun rejectDuplicateIdsAndOccurrenceKeysButKeepRepeatedTracks() {
        val first = """{"key":"1","uri":"content://music/1"}"""
        val second = """{"key":"2","uri":"content://music/1"}"""
        fun list(id: String, items: String) = """{"id":"$id","items":[$items]}"""
        fun parse(lists: String, additions: String = "{}") = LocalPlaylists.parseStrict(
            """{"version":1,"playlists":[$lists],"additions":$additions}""",
        )
        val a = list("a", "$first,$second")
        val b = list("b", first)
        assertTrue(runCatching { parse("$a,$a") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { parse(list("a", "$first,$first")) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { parse(a, """{"b":[$first,$first]}""") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(listOf(2, 1), parse("$a,$b").playlists.map { it.items.size })
    }

    @Test
    fun conflictingHistoryIsRejectedBeforeReplaceAndExactRepeatsCollapse() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(ctx)
        ListenHistory.record(sampleListen("keep"), guest = true)
        val row = sampleListen("song")
        suspend fun restore(other: ListenHistory.Listen) = ListeningBackup.restoreSnapshot(
            ctx,
            BackupPayload(isGuestScope = true, guestListens = listOf(row, other).map(ListenHistory::serialize)),
            true,
            BackupRestoreMode.REPLACE,
        )
        try {
            restore(row.copy(title = "conflict"))
            fail("Expected duplicate rejection")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
        }
        assertEquals("keep", ListenHistory.allGuest().single().title)
        assertEquals(1, restore(row).listensInStore)
    }
}
