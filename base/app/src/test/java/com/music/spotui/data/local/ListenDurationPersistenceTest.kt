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
        // Barrier confirming all listen writes submitted through BackupWriteFence have completed.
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

    @Test
    fun tcBug016B_mergeHistoryBytesSafelyFoldsOccurrenceCheckpointsAndHandlesEventKeyCollision() {
        val (ctx, dir) = isolatedContext("tc16b_merge_bytes")
        try {
            ListenHistory.init(ctx)
            ListenHistory.clear()
            ListenHistory.allowFastRenameForTest = false
            assertTrue(ListenHistory.claim("acct-merge"))

            val baseAt = 1_780_000_000_000L
            // Pre-seed parked history with:
            // (a) legacy row (blank occ) at (baseAt, spotify:track:collide)
            // (b) checkpoint 1 of occ-shared (35000ms)
            // (c) an unrelated listen that must never be overwritten!
            val parkedDir = File(dir, "listen-history").apply { mkdirs() }
            val parkedFile = File(parkedDir, "acct-merge.jsonl")
            val legacyCollide = ListenHistory.Listen(baseAt, "spotify:track:collide", "Legacy Row", "A", "", "", 40_000L, ListenHistory.Source.SPOTIFY)
            val occPart1 = ListenHistory.Listen(baseAt + 1_000L, "spotify:track:shared", "Shared Song", "B", "", "", 35_000L, ListenHistory.Source.SPOTIFY, occurrenceId = "occ-shared")
            val unrelated = ListenHistory.Listen(baseAt + 2_000L, "spotify:track:keep", "Keep Me Safe", "C", "", "", 90_000L, ListenHistory.Source.SPOTIFY)
            parkedFile.writeText(
                listOf(legacyCollide, occPart1, unrelated).joinToString("\n", postfix = "\n", transform = ListenHistory::serialize),
            )

            // Active file for acct-merge has:
            // (d) colliding (baseAt, spotify:track:collide) with occ = "occ-collide" (skipped by seenEventKeys!)
            // (e) another row with occ = "occ-collide" (previously triggered IndexOutOfBoundsException / overwrite!)
            // (f) checkpoint 2 of occ-shared (110000ms)
            val activeFile = File(dir, "listen_history.jsonl")
            val collideWithOcc1 = legacyCollide.copy(playedMs = 45_000L, occurrenceId = "occ-collide")
            val collideWithOcc2 = legacyCollide.copy(atMs = baseAt + 500L, playedMs = 55_000L, occurrenceId = "occ-collide")
            val occPart2 = occPart1.copy(playedMs = 110_000L)
            activeFile.writeText(
                listOf(collideWithOcc1, collideWithOcc2, occPart2).joinToString("\n", postfix = "\n", transform = ListenHistory::serialize),
            )

            // Park triggers moveInto -> mergeHistoryBytes (with allowFastRenameForTest = false).
            ListenHistory.park("acct-merge")
            assertTrue(ListenHistory.claim("acct-merge"))

            val merged = ListenHistory.all()
            assertTrue("Unrelated listen must survive merge intact", merged.any { it.key == "spotify:track:keep" && it.playedMs == 90_000L })
            val sharedRows = merged.filter { it.occurrenceId == "occ-shared" }
            assertEquals("Shared occurrence checkpoints must fold into 1 record", 1, sharedRows.size)
            assertEquals(110_000L, sharedRows.single().playedMs)
            assertEquals(baseAt + 1_000L, sharedRows.single().atMs)
        } finally {
            ListenHistory.allowFastRenameForTest = true
            ListenHistory.clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun tcBug016B_compactionFoldsDuplicateOccurrenceLinesBeforeTrimming() {
        val (ctx, dir) = isolatedContext("tc16b_compact")
        try {
            ListenHistory.init(ctx)
            val target = File(dir, "guest_listen_history.jsonl")
            val t0 = 1_785_000_000_000L
            val older = ListenHistory.Listen(t0, "spotify:track:old", "Older Valid", "Art", "", "", 60_000L, ListenHistory.Source.SPOTIFY, occurrenceId = "occ-old")
            val cp1 = ListenHistory.Listen(t0 + 10_000L, "spotify:track:dup", "Checkpointed", "Art", "", "", 35_000L, ListenHistory.Source.SPOTIFY, occurrenceId = "occ-dup")
            val cp2 = cp1.copy(playedMs = 80_000L)
            val cp3 = cp1.copy(playedMs = 120_000L)
            // 4 raw lines > maxEntries(2), but only 2 distinct folded occurrences!
            target.writeText(
                listOf(older, cp1, cp2, cp3).joinToString("\n", postfix = "\n", transform = ListenHistory::serialize),
            )

            val kept = ListenHistory.compactIfNeeded(target, maxEntries = 2, maxBytes = 1024 * 1024L)
            assertEquals(2, kept?.size)
            assertEquals("Older Valid", kept!![0].title)
            assertEquals("Checkpointed", kept[1].title)
            assertEquals(120_000L, kept[1].playedMs)
            assertEquals(t0 + 10_000L, kept[1].atMs)

            // Verify disk file is folded to 2 lines and NOT falsely marked truncated.
            assertEquals(2, target.readLines().filter { it.isNotBlank() }.size)
            val health = ListenHistory.readWithHealth(guest = true)
            assertEquals(ListenHistory.HistoryReadStatus.OK, health.status)
            assertEquals(2, health.listens.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tcBug016B_backupMergeModeFoldsOlderAndNewerCheckpointsMonotonically() = runBlocking {
        val (ctx, dir) = isolatedContext("tc16b_backup_merge")
        try {
            ListenHistory.init(ctx)
            LocalPlaylists.init(ctx)
            val t0 = 1_790_000_000_000L
            val localMid = ListenHistory.Listen(t0, "spotify:track:m1", "Merged Song", "Band", "", "", 80_000L, ListenHistory.Source.SPOTIFY, occurrenceId = "occ-m1")
            ListenHistory.importListens(listOf(localMid), guest = true, replace = true)

            // Incoming older checkpoint (35s) must NOT downgrade local 80s.
            val olderPayload = BackupPayload(
                isGuestScope = true,
                guestListens = listOf(ListenHistory.serialize(localMid.copy(playedMs = 35_000L))),
            )
            ListeningBackup.restoreSnapshot(ctx, olderPayload, isGuest = true, mode = BackupRestoreMode.MERGE)
            assertEquals(1, ListenHistory.allGuest().size)
            assertEquals(80_000L, ListenHistory.allGuest().single().playedMs)

            // Incoming newer checkpoint (150s) MUST upgrade local 80s while keeping single record & original atMs.
            val newerPayload = BackupPayload(
                isGuestScope = true,
                guestListens = listOf(ListenHistory.serialize(localMid.copy(playedMs = 150_000L))),
            )
            ListeningBackup.restoreSnapshot(ctx, newerPayload, isGuest = true, mode = BackupRestoreMode.MERGE)
            val merged = ListenHistory.allGuest()
            assertEquals(1, merged.size)
            assertEquals(150_000L, merged.single().playedMs)
            assertEquals(t0, merged.single().atMs)
        } finally {
            dir.deleteRecursively()
        }
    }
}
