package com.music.spotui.data.local

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.ListenTracker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * End-to-end disk persistence and cold-reload tests for BUG-016: Resumed duration lost.
 *
 * Covers:
 * - TC-BUG-016A: Play 35s -> pause -> resume 180s -> change item -> exactly ONE 215000ms record
 *   with original timestamp after cold reload (ignoring paused time and seeks).
 * - TC-BUG-016B: Play 20s -> pause -> resume 15s -> pause (process death yields 35000ms) ->
 *   resume 45s -> complete yields ONE 80000ms record with original timestamp after cold reload.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListenDurationPersistenceTest {

    private fun isolatedContext(label: String): Pair<Context, File> {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(base.cacheDir, "bug016_${label}_${System.nanoTime()}").apply { mkdirs() }
        val wrapper = object : ContextWrapper(base) {
            override fun getFilesDir(): File = dir
            override fun getApplicationContext(): Context = this
        }
        return wrapper to dir
    }

    private fun song(id: Int, title: String) = SongsModel(
        id = id,
        title = title,
        album = "Album $id",
        singer = "Artist $id",
        coverUri = "",
        url = "spotify:track:id$id",
        spotifyTrackId = "id$id",
    )

    private fun flushListenQueue() {
        // Enqueue a no-op barrier on BackupWriteFence's single-threaded listen executor via drain.
        val done = java.util.concurrent.CountDownLatch(1)
        BackupWriteFence.submitListen { done.countDown() }
        assertTrue("Listen write queue should drain cleanly", done.await(5, java.util.concurrent.TimeUnit.SECONDS))
    }

    // ── TC-BUG-016A: 35s + pause + 180s + change item -> exactly one 215000ms record after reload ──

    @Test
    fun tcBug016A_play35sPauseResume180sAndSwitchPersistsSingle215000msRecordAfterColdReload() {
        val (ctx, dir) = isolatedContext("tc16a")
        try {
            ListenHistory.init(ctx)
            var elapsed = 10_000L
            val originalWall = 1_750_000_000_000L
            var wall = originalWall

            val tracker = ListenTracker(
                elapsedRealtime = { elapsed },
                currentTimeMillis = { wall },
                onRecord = { listen, guest -> ListenHistory.record(listen, guest = guest) },
            )
            val track1 = song(1, "Long Odyssey")
            val track2 = song(2, "Next Song")

            // 1. Play 35s -> pause (persists 35000ms checkpoint).
            tracker.update("spotify:track:1", track1, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
            elapsed += 35_000L
            wall += 35_000L
            tracker.update("spotify:track:1", track1, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = true)
            flushListenQueue()

            // 2. Sit paused for 120s (paused time MUST NOT be counted).
            elapsed += 120_000L
            wall += 120_000L

            // 3. Resume for 180s (including mid-play seek/state ticks — seeks MUST NOT distort elapsed time).
            tracker.update("spotify:track:1", track1, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
            elapsed += 60_000L
            wall += 60_000L
            tracker.update("spotify:track:1", track1, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
            // Monotonic guard: backward clock jitter adds 0ms, never subtracts.
            elapsed -= 5_000L
            tracker.update("spotify:track:1", track1, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
            elapsed += 125_000L // net +120s after the earlier +60s = +180s total resumed playing time
            wall += 120_000L

            // 4. Switch to track 2 -> replaces checkpoint with cumulative 215000ms keeping originalWall.
            tracker.update("spotify:track:2", track2, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
            flushListenQueue()

            // Verify in-memory view immediately.
            val live = ListenHistory.allGuest()
            assertEquals("Expected exactly 1 record in memory", 1, live.size)
            assertEquals(215_000L, live.single().playedMs)
            assertEquals(originalWall, live.single().atMs)

            // Cold reload from disk (simulate process restart).
            ListenHistory.reloadAfterRecovery()
            val reloaded = ListenHistory.allGuest()
            assertEquals("Expected exactly 1 record after cold reload", 1, reloaded.size)
            assertEquals("Long Odyssey", reloaded.single().title)
            assertEquals(215_000L, reloaded.single().playedMs)
            assertEquals("Original start timestamp must be preserved", originalWall, reloaded.single().atMs)

            // Verify raw JSONL file on disk also has exactly 1 line (no orphan checkpoint line).
            val rawLines = File(dir, "guest_listen_history.jsonl").readLines().filter { it.isNotBlank() }
            assertEquals(1, rawLines.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── TC-BUG-016B: 20s + 15s + 45s + process death after 2nd pause -> 35000ms if killed, 80000ms if completed ──

    @Test
    fun tcBug016B_20sThen15sThen45sGives35000msOnEarlyProcessDeathAnd80000msOnCompletion() = runBlocking {
        val (ctx, dir) = isolatedContext("tc16b")
        try {
            ListenHistory.init(ctx)
            var elapsed = 5_000L
            val originalWall = 1_760_000_000_000L
            var wall = originalWall

            val tracker = ListenTracker(
                elapsedRealtime = { elapsed },
                currentTimeMillis = { wall },
                onRecord = { listen, guest -> ListenHistory.record(listen, guest = guest) },
            )
            val track1 = song(10, "Resumed Anthem")
            val track2 = song(11, "Afterwards")

            // Segment 1: 20s -> pause (under 30s threshold -> nothing persisted yet).
            tracker.update("spotify:track:10", track1, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
            elapsed += 20_000L
            wall += 20_000L
            tracker.update("spotify:track:10", track1, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = true)
            flushListenQueue()
            assertTrue(ListenHistory.allGuest().isEmpty())

            // Paused 30s (ignored).
            elapsed += 30_000L
            wall += 30_000L

            // Segment 2: 15s -> pause (cumulative 35000ms >= threshold -> checkpoint persisted!).
            tracker.update("spotify:track:10", track1, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
            elapsed += 15_000L
            wall += 15_000L
            tracker.update("spotify:track:10", track1, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = true)
            flushListenQueue()

            // Simulate process death right after 2nd pause by reloading from disk.
            ListenHistory.reloadAfterRecovery()
            val afterSecondPause = ListenHistory.allGuest()
            assertEquals("Process death after 2nd pause must retain exactly 1 record", 1, afterSecondPause.size)
            assertEquals(35_000L, afterSecondPause.single().playedMs)
            assertEquals(originalWall, afterSecondPause.single().atMs)

            // Now continue without death: paused 10s (ignored), then Segment 3: 45s -> pause & switch.
            elapsed += 10_000L
            wall += 10_000L
            tracker.update("spotify:track:10", track1, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
            elapsed += 45_000L
            wall += 45_000L
            tracker.update("spotify:track:10", track1, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = true)
            tracker.update("spotify:track:11", track2, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
            flushListenQueue()

            // Cold reload must see ONE 80000ms final event with original timestamp.
            ListenHistory.reloadAfterRecovery()
            val completed = ListenHistory.allGuest()
            assertEquals("Completed listen must produce exactly ONE record", 1, completed.size)
            assertEquals(80_000L, completed.single().playedMs)
            assertEquals(originalWall, completed.single().atMs)

            // Verify ListeningBackup export + restore round-trip preserves the checkpointed record cleanly.
            LocalPlaylists.init(ctx)
            val snapshot = ListeningBackup.createSnapshot(ctx, isGuest = true)
            val encrypted = ListeningBackup.encrypt(snapshot, "bug016-pass", iterations = 10_000)
            ListenHistory.importListens(emptyList(), guest = true, replace = true)
            val decrypted = ListeningBackup.decrypt(encrypted, "bug016-pass")
            ListeningBackup.restoreSnapshot(ctx, decrypted, isGuest = true, mode = BackupRestoreMode.REPLACE)
            val restored = ListenHistory.allGuest()
            assertEquals(1, restored.size)
            assertEquals(80_000L, restored.single().playedMs)
            assertEquals(originalWall, restored.single().atMs)
            assertTrue(restored.single().occurrenceId.isNotBlank())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tcBug016B_accountScopedCheckpointReplacesInPlaceAcrossPauseAndResume() {
        val (ctx, dir) = isolatedContext("tc16b_acct")
        try {
            ListenHistory.init(ctx)
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct-16"))

            var elapsed = 1_000L
            val originalWall = 1_770_000_000_000L
            var wall = originalWall

            val tracker = ListenTracker(
                elapsedRealtime = { elapsed },
                currentTimeMillis = { wall },
                currentGeneration = { 1L },
                currentOwnerKey = { "acct-16" },
                requireVerifiedOwner = true,
                onRecordForOwner = { listen, guest, owner ->
                    ListenHistory.record(listen, guest = guest, expectedOwnerKey = owner)
                },
            )
            val songA = song(21, "Account Track")

            tracker.update("spotify:track:21", songA, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
            elapsed += 35_000L
            wall += 35_000L
            tracker.update("spotify:track:21", songA, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
            flushListenQueue()

            elapsed += 20_000L // paused
            wall += 20_000L
            tracker.update("spotify:track:21", songA, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
            elapsed += 55_000L
            wall += 55_000L
            tracker.seal(retiredGeneration = 1L, flushEligible = true, fallbackOwnerKey = "acct-16")
            flushListenQueue()

            ListenHistory.reloadAfterRecovery()
            val acctListens = ListenHistory.all()
            assertEquals(1, acctListens.size)
            assertEquals(90_000L, acctListens.single().playedMs)
            assertEquals(originalWall, acctListens.single().atMs)
        } finally {
            ListenHistory.clear()
            dir.deleteRecursively()
        }
    }
}
