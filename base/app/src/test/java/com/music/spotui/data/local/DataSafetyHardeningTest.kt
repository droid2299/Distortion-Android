package com.music.spotui.data.local

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.catalogue.CatalogueEntry
import com.music.spotui.data.catalogue.CatalogueKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataSafetyHardeningTest {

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

    private fun sampleTrack(id: Long, title: String) = LocalTrack(
        id = id,
        uri = Uri.parse("content://music/$id"),
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = 180_000L,
        artUri = Uri.EMPTY,
    )

    @Test
    fun parkKeepsOwnerStampWhenMoveIntoFails() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir
        File(filesDir, "listen-history").deleteRecursively()
        ListenHistory.init(ctx)
        ListenHistory.clear()
        ListenHistory.claim("acct-a")
        ListenHistory.record(sampleListen("Account A Track"))

        // Block parking target by placing a non-empty directory at listen-history/acct-a.jsonl
        val blocker = File(filesDir, "listen-history/acct-a.jsonl").apply {
            mkdirs()
            File(this, "keep").writeText("block")
        }
        try {
            ListenHistory.park("acct-a")
            // Owner stamp MUST remain acct-a since the file could not be parked!
            assertEquals("acct-a", ListenHistory.currentOwnerKey())
            assertTrue(File(filesDir, "listen_history.jsonl").exists())
        } finally {
            blocker.deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun recordSwallowsIoFailureWithoutCrashingPlayback() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val historyFile = File(ctx.filesDir, "listen_history.jsonl")
        ListenHistory.init(ctx)
        ListenHistory.clear()
        historyFile.mkdirs()
        try {
            // Must not throw IOException into playback state handlers
            ListenHistory.record(sampleListen("Should Not Crash"))
        } finally {
            historyFile.deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun localPlaylistsKeepOrderedWritesAcrossThreadsAndBatchAddAll() {
        val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "pl_order_${System.nanoTime()}").apply { mkdirs() }
        val file = File(dir, "local_playlists.json")
        LocalPlaylists.resetForTest(file)
        try {
            val p = LocalPlaylists.create("Initial")
            val bg = Thread {
                LocalPlaylists.rename(p.id, "Background Newer")
                LocalPlaylists.addAll(p.id, listOf(sampleTrack(1, "One"), sampleTrack(2, "Two"), sampleTrack(3, "Three")))
            }
            bg.start()
            bg.join()
            LocalPlaylists.flushPendingWrites()

            // Reload fresh from disk to confirm the newest snapshot won
            LocalPlaylists.resetForTest(file)
            runBlocking { LocalPlaylists.awaitLoaded() }
            val loaded = LocalPlaylists.list()
            assertEquals(1, loaded.size)
            assertEquals("Background Newer", loaded.first().name)
            assertEquals(listOf("One", "Two", "Three"), loaded.first().items.map { it.title })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun localPlaylistsDoNotOverwriteCorruptFileOnLaterEdit() {
        val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "pl_corrupt_${System.nanoTime()}").apply { mkdirs() }
        val file = File(dir, "local_playlists.json").apply { writeText("{corrupt json") }
        LocalPlaylists.resetForTest(file)
        try {
            LocalPlaylists.create("Should Not Clobber")
            LocalPlaylists.flushPendingWrites()
            assertEquals("{corrupt json", file.readText())

            // Explicit replace import recovers cleanly
            val validJson = """{"version":1,"playlists":[{"id":"p1","name":"Restored","created":10,"items":[]}],"additions":{}}"""
            assertEquals(1, LocalPlaylists.importJson(validJson, replace = true))
            assertTrue(file.readText().contains("Restored"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun guestSavedLibraryRefusesClobberOnCorruptFileAndThrowsOnWriteFailure() = runBlocking {
        val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "gsl_${System.nanoTime()}").apply { mkdirs() }
        val corruptFile = File(dir, "guest_saved_library.json").apply { writeText("not-json") }
        val entry = CatalogueEntry("spotify:track:1234567890123456789012", "Song", "Artist", "", CatalogueKind.TRACK)
        try {
            val store = GuestSavedLibraryStore(corruptFile, null)
            assertFalse(store.setSaved(entry, true))
            assertEquals("not-json", corruptFile.readText())

            // Write failure on importEntries throws IOException instead of reporting false success
            val parentFileBlocker = File(dir, "not_a_dir").apply { writeText("block") }
            val unwritableTarget = File(parentFileBlocker, "guest_saved_library.json")
            val failingStore = GuestSavedLibraryStore(unwritableTarget, null)
            try {
                failingStore.importEntries(listOf(entry), replace = true)
                fail("Expected IOException when backing file cannot be written")
            } catch (_: IOException) {
                // expected
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun exportAndDecryptEnforceSizeLimitsAndValidArchiveRoundTrips() {
        val hugeLine = "x".repeat(1024 * 1024)
        val oversized = BackupPayload(accountListens = List(17) { hugeLine })
        try {
            ListeningBackup.encrypt(oversized, "strong-passphrase")
            fail("Expected FILE_TOO_LARGE on oversized export")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.FILE_TOO_LARGE, e.code)
        }

        // Oversize encrypted archive (> 16 MiB) must be rejected before decryption work.
        val oversizedArchive = ByteArray(16 * 1024 * 1024 + 1)
        try {
            ListeningBackup.decrypt(oversizedArchive, "strong-passphrase")
            fail("Expected FILE_TOO_LARGE on oversized encrypted archive")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.FILE_TOO_LARGE, e.code)
        }

        // Valid archive within limits round-trips identically.
        val valid = BackupPayload(
            exportedAtMs = 1_735_000_000_000L,
            isGuestScope = false,
            accountOwnerHash = ListeningBackup.hashAccountOwner("acct-boundary"),
            accountListens = List(250) { i -> ListenHistory.serialize(sampleListen("Track $i", at = 1_700_000_000_000L + i * 60_000L)) },
            moodTagsJson = """{"k1":["ENERGETIC"]}""",
        )
        val archive = ListeningBackup.encrypt(valid, "strong-passphrase", iterations = 10_000)
        assertTrue(archive.size <= 16 * 1024 * 1024)
        assertEquals(valid, ListeningBackup.decrypt(archive, "strong-passphrase"))
    }

    @Test
    fun mixedMainAndBackgroundLocalPlaylistEditsPersistLastAcknowledgedState() {
        val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "pl_mixed_${System.nanoTime()}").apply { mkdirs() }
        val file = File(dir, "local_playlists.json")
        LocalPlaylists.resetForTest(file)
        try {
            val p = LocalPlaylists.create("Step 0")
            val bg = Thread {
                for (i in 1..10) {
                    LocalPlaylists.rename(p.id, "BG-$i")
                }
            }
            bg.start()
            for (i in 1..10) {
                LocalPlaylists.add(p.id, sampleTrack(i.toLong(), "Main-$i"))
            }
            bg.join()
            // Final acknowledged edit after concurrency settles must win on disk.
            LocalPlaylists.rename(p.id, "Final Acknowledged")
            LocalPlaylists.flushPendingWrites()

            LocalPlaylists.resetForTest(file)
            runBlocking { LocalPlaylists.awaitLoaded() }
            val loaded = LocalPlaylists.list()
            assertEquals(1, loaded.size)
            assertEquals("Final Acknowledged", loaded.first().name)
            assertEquals(10, loaded.first().items.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun signedInAccountMismatchIsRejectedWithoutModifyingHistory() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(ctx)
        ListenHistory.clear()
        ListenHistory.claim("acct-owner-one")
        ListenHistory.record(sampleListen("Owner One Track"))
        try {
            val foreignPayload = BackupPayload(
                isGuestScope = false,
                accountOwnerHash = ListeningBackup.hashAccountOwner("acct-owner-two"),
                accountListens = listOf(ListenHistory.serialize(sampleListen("Owner Two Track"))),
            )
            try {
                ListeningBackup.restoreSnapshot(ctx, foreignPayload, isGuest = false, mode = BackupRestoreMode.REPLACE)
                fail("Expected ACCOUNT_MISMATCH")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
            }
            assertEquals(listOf("Owner One Track"), ListenHistory.all().map { it.title })
        } finally {
            ListenHistory.clear()
        }
    }

    @Test
    fun restoreRollsBackEarlierStoresWhenLaterStepFails() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(ctx)
        ListenHistory.clear()
        ListenHistory.claim("acct-rollback")
        ListenHistory.record(sampleListen("Original Track"))
        val dir = File(ctx.cacheDir, "rb_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        LocalPlaylists.resetForTest(plFile)
        LocalPlaylists.create("Original Playlist")
        LocalPlaylists.flushPendingWrites()

        try {
            val failingPayload = BackupPayload(
                isGuestScope = false,
                accountOwnerHash = ListeningBackup.hashAccountOwner("acct-rollback"),
                accountListens = listOf(ListenHistory.serialize(sampleListen("New Track"))),
                localPlaylistsJson = """{"version":1,"playlists":[{"id":"new","name":"New Playlist","created":1,"items":[]}],"additions":{}}""",
                moodTagsJson = "{malformed mood json",
            )
            try {
                ListeningBackup.restoreSnapshot(ctx, failingPayload, isGuest = false, mode = BackupRestoreMode.REPLACE)
                fail("Expected IO_ERROR on malformed mood tags failure")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.IO_ERROR, e.code)
            }
            // Earlier stores must be rolled back to their pre-restore state!
            assertEquals(listOf("Original Track"), ListenHistory.all().map { it.title })
            assertEquals(listOf("Original Playlist"), LocalPlaylists.list().map { it.name })
        } finally {
            dir.deleteRecursively()
            ListenHistory.clear()
        }
    }
}
