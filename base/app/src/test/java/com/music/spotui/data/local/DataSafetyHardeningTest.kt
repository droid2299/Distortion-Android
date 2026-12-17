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
        check(ListenHistory.claim("test-account"))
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
        val ownerOneKey = com.music.spotui.data.offline.OfflineAccounts.keyOf("acct-owner-one")
        val ownerTwoKey = com.music.spotui.data.offline.OfflineAccounts.keyOf("acct-owner-two")
        com.music.spotui.data.api.ProfileCache.setIdForTest("acct-owner-one")
        ListenHistory.claim(ownerOneKey)
        ListenHistory.record(sampleListen("Owner One Track"))
        try {
            val foreignPayload = BackupPayload(
                isGuestScope = false,
                accountOwnerHash = ListeningBackup.hashAccountOwner(ownerTwoKey),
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
            com.music.spotui.data.api.ProfileCache.setIdForTest(null)
            ListenHistory.clear()
        }
    }

    @Test
    fun restoreRollsBackEarlierStoresWhenLaterStepFails() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(ctx)
        ListenHistory.clear()
        val rollbackOwnerKey = com.music.spotui.data.offline.OfflineAccounts.keyOf("acct-rollback")
        com.music.spotui.data.api.ProfileCache.setIdForTest("acct-rollback")
        ListenHistory.claim(rollbackOwnerKey)
        ListenHistory.record(sampleListen("Original Track"))
        val dir = File(ctx.cacheDir, "rb_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        LocalPlaylists.resetForTest(plFile)
        LocalPlaylists.create("Original Playlist")
        LocalPlaylists.flushPendingWrites()

        val moodBlocker = File(ctx.filesDir, "mood_tags.json")
        try {
            // Block mood_tags.json with a non-empty directory so a valid backup fails on real I/O
            // AFTER listens and playlists have been written, verifying rollback of earlier stores.
            moodBlocker.delete()
            moodBlocker.mkdirs()
            File(moodBlocker, "lock").writeText("block")
            val failingPayload = BackupPayload(
                isGuestScope = false,
                accountOwnerHash = ListeningBackup.hashAccountOwner(rollbackOwnerKey),
                accountListens = listOf(ListenHistory.serialize(sampleListen("New Track"))),
                localPlaylistsJson = """{"version":1,"playlists":[{"id":"new","name":"New Playlist","created":1,"items":[]}],"additions":{}}""",
                moodTagsJson = """{"k1":["CHILL"]}""",
            )
            try {
                ListeningBackup.restoreSnapshot(ctx, failingPayload, isGuest = false, mode = BackupRestoreMode.REPLACE)
                fail("Expected IO_ERROR when mood tags persistence fails")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.IO_ERROR, e.code)
            }
            // Earlier stores must be rolled back to their pre-restore state!
            assertEquals(listOf("Original Track"), ListenHistory.all().map { it.title })
            assertEquals(listOf("Original Playlist"), LocalPlaylists.list().map { it.name })
        } finally {
            moodBlocker.deleteRecursively()
            com.music.spotui.data.api.ProfileCache.setIdForTest(null)
            dir.deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun failedClaimBlocksNewAccountReadsAndWritesAndPreservesExactBytesForOriginalOwner() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir
        File(filesDir, "listen-history").deleteRecursively()
        ListenHistory.init(ctx)
        ListenHistory.clear()
        assertTrue(ListenHistory.claim("acct-a"))
        ListenHistory.record(sampleListen("Account A Track 1", at = 1_700_000_000_000L))
        ListenHistory.record(sampleListen("Account A Track 2", at = 1_700_000_120_000L))
        val activeFile = File(filesDir, "listen_history.jsonl")
        val originalBytesA = activeFile.readBytes()

        // Block parking target for acct-a during A -> B switch.
        val blocker = File(filesDir, "listen-history/acct-a.jsonl").apply {
            mkdirs()
            File(this, "keep").writeText("block")
        }
        try {
            assertFalse(ListenHistory.claim("acct-b"))
            assertTrue(ListenHistory.hasPendingClaimRetry())
            assertFalse(ListenHistory.isOwnerVerified())
            assertEquals("acct-a", ListenHistory.currentOwnerKey())

            // Account B must read ZERO Account A events in both all() and recap().
            assertEquals(emptyList<ListenHistory.Listen>(), ListenHistory.all())
            assertEquals(0, ListenHistory.recap(0L).listens)

            // Account B writes must be blocked and must not alter Account A's bytes.
            ListenHistory.record(sampleListen("Account B Intruder", at = 1_700_000_240_000L))
            assertTrue(originalBytesA.contentEquals(activeFile.readBytes()))

            // Re-calling ListenHistory.init(ctx) or ListeningBackup.inspectLocalCounts() on the same
            // filesDir must NOT bypass the ownership gate or clear pending retry state.
            ListenHistory.init(ctx)
            val inspected = runBlocking { ListeningBackup.inspectLocalCounts(ctx, isGuest = false) }
            assertEquals(0, inspected.listenCount)
            assertTrue(ListenHistory.hasPendingClaimRetry())
            assertFalse(ListenHistory.isOwnerVerified())
            assertEquals(emptyList<ListenHistory.Listen>(), ListenHistory.all())
            assertTrue(originalBytesA.contentEquals(activeFile.readBytes()))

            // Unblock and retry B's claim: A's exact bytes park cleanly, B gets a clean slate.
            blocker.deleteRecursively()
            assertTrue(ListenHistory.retryClaim())
            assertFalse(ListenHistory.hasPendingClaimRetry())
            assertTrue(ListenHistory.isOwnerVerified())
            assertEquals("acct-b", ListenHistory.currentOwnerKey())
            assertEquals(0, ListenHistory.recap(0L).listens)
            ListenHistory.record(sampleListen("Account B Own Track", at = 1_700_000_360_000L))
            assertEquals(listOf("Account B Own Track"), ListenHistory.all().map { it.title })

            // Switch back to Account A: recovers exact original bytes.
            assertTrue(ListenHistory.claim("acct-a"))
            assertTrue(originalBytesA.contentEquals(activeFile.readBytes()))
            assertEquals(listOf("Account A Track 1", "Account A Track 2"), ListenHistory.all().map { it.title })
        } finally {
            blocker.deleteRecursively()
            File(filesDir, "listen-history").deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun failedSourceDeleteOrOwnerStampOnClaimRetriesWithoutDuplicatesOrUnstampedFile() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir
        File(filesDir, "listen-history").deleteRecursively()
        ListenHistory.init(ctx)
        ListenHistory.clear()
        val activeFile = File(filesDir, "listen_history.jsonl")
        val ownerFile = File(filesDir, "listen_history.owner")
        try {
            // Seed Account A and Account B with distinct listens.
            assertTrue(ListenHistory.claim("acct-a"))
            ListenHistory.record(sampleListen("A One", at = 1_700_001_000_000L))
            ListenHistory.record(sampleListen("A Two", at = 1_700_001_060_000L))
            val originalBytesA = activeFile.readBytes()

            // Part 1: Force copy path and fail source deletion of activeFile when parking A for B.
            ListenHistory.allowFastRenameForTest = false
            ListenHistory.deleteFileForTest = { f -> if (f == activeFile) false else f.delete() }
            assertFalse(ListenHistory.claim("acct-b"))
            assertEquals("acct-a", ListenHistory.currentOwnerKey())
            assertEquals(0, ListenHistory.all().size)

            // Retry once after deletion works: no duplicate events in parked A and B is verified.
            ListenHistory.deleteFileForTest = { it.delete() }
            assertTrue(ListenHistory.retryClaim())
            assertEquals("acct-b", ListenHistory.currentOwnerKey())
            val parkedA = File(filesDir, "listen-history/acct-a.jsonl")
            assertTrue(parkedA.isFile)
            assertTrue(originalBytesA.contentEquals(parkedA.readBytes()))
            ListenHistory.record(sampleListen("B One", at = 1_700_002_000_000L))
            val originalBytesB = activeFile.readBytes()

            // Park B cleanly so parked/acct-b.jsonl holds B's bytes.
            ListenHistory.park("acct-b")
            val parkedB = File(filesDir, "listen-history/acct-b.jsonl")
            assertTrue(parkedB.isFile)
            assertTrue(originalBytesB.contentEquals(parkedB.readBytes()))

            // Part 2: Fail source deletion of parkedB during restore into activeFile.
            ListenHistory.deleteFileForTest = { f -> if (f == parkedB) false else f.delete() }
            assertFalse(ListenHistory.claim("acct-b"))
            // Must NOT leave an unstamped readable active file on disk.
            assertFalse(activeFile.exists())
            assertEquals(0, ListenHistory.all().size)

            // Retry once: B recovers exact single copy with verified stamp.
            ListenHistory.deleteFileForTest = { it.delete() }
            assertTrue(ListenHistory.retryClaim())
            assertEquals("acct-b", ListenHistory.currentOwnerKey())
            assertTrue(originalBytesB.contentEquals(activeFile.readBytes()))
            assertEquals(listOf("B One"), ListenHistory.all().map { it.title })

            // Part 3: Fail owner stamp write during switch back to A -> no unstamped active file, retry succeeds with exact A bytes.
            ListenHistory.park("acct-b")
            ownerFile.mkdirs()
            File(ownerFile, "block").writeText("block")
            assertFalse(ListenHistory.claim("acct-a"))
            assertFalse(activeFile.exists())
            assertEquals(0, ListenHistory.all().size)

            ownerFile.deleteRecursively()
            assertTrue(ListenHistory.retryClaim())
            assertEquals("acct-a", ListenHistory.currentOwnerKey())
            assertTrue(originalBytesA.contentEquals(activeFile.readBytes()))
            assertEquals(listOf("A One", "A Two"), ListenHistory.all().map { it.title })
        } finally {
            ListenHistory.allowFastRenameForTest = true
            ListenHistory.deleteFileForTest = { it.delete() }
            ownerFile.deleteRecursively()
            File(filesDir, "listen-history").deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug004A_directAccountSwitchBeforePauseRetainsListenForAAndLeaksNoneToB() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = context.filesDir
        ListenHistory.init(context)
        ListenHistory.clear()
        File(filesDir, "listen-history").deleteRecursively()

        var elapsed = 1_000L
        var wall = 1_700_005_000_000L
        var gen = 1L
        var currentOwner: String? = "acct-a"
        val tracker = com.music.spotui.di.ListenTracker(
            elapsedRealtime = { elapsed },
            currentTimeMillis = { wall },
            currentGeneration = { gen },
            currentOwnerKey = { currentOwner },
            requireVerifiedOwner = true,
            onRecordForOwner = { listen, guest, ownerKey ->
                ListenHistory.record(listen, guest = guest, expectedOwnerKey = ownerKey)
            },
        )
        val songA = com.music.spotui.data.entity.SongsModel(
            id = 101,
            title = "Account A Song",
            album = "Album A",
            singer = "Artist A",
            coverUri = "",
            url = "spotify:track:acctA1",
            spotifyTrackId = "acctA1",
        )
        val songB = com.music.spotui.data.entity.SongsModel(
            id = 202,
            title = "Account B Song",
            album = "Album B",
            singer = "Artist B",
            coverUri = "",
            url = "spotify:track:acctB1",
            spotifyTrackId = "acctB1",
        )

        try {
            assertTrue(ListenHistory.claim("acct-a"))
            // Play A for 42s with NO pause callback before switching directly to B.
            tracker.update("spotify:track:acctA1", songA, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
            elapsed += 42_000L
            wall += 42_000L

            // Switch A -> B: seal tracker BEFORE parking A's history.
            val leavingGen = gen
            gen++
            tracker.seal(retiredGeneration = leavingGen, flushEligible = true, fallbackOwnerKey = "acct-a")
            ListenHistory.park("acct-a")

            // Claim B and inject a late callback from A's retired generation before starting B.
            currentOwner = "acct-b"
            assertTrue(ListenHistory.claim("acct-b"))
            tracker.update(
                "spotify:track:acctA1",
                songA,
                ListenHistory.Source.SPOTIFY,
                isPlaying = false,
                isGuest = false,
                generation = leavingGen,
                ownerKey = "acct-a",
            )
            // Start B.
            elapsed += 15_000L
            wall += 15_000L
            tracker.update("spotify:track:acctB1", songB, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)

            // B must have zero listens from A.
            assertTrue("Account B must see none of Account A's listens", ListenHistory.all().isEmpty())

            // Switch back to A -> A retains exactly one eligible listen (42s).
            val leavingB = gen
            gen++
            tracker.seal(retiredGeneration = leavingB, flushEligible = true, fallbackOwnerKey = "acct-b")
            ListenHistory.park("acct-b")
            currentOwner = "acct-a"
            assertTrue(ListenHistory.claim("acct-a"))
            val listensA = ListenHistory.all()
            assertEquals(1, listensA.size)
            assertEquals("Account A Song", listensA[0].title)
            assertEquals(42_000L, listensA[0].playedMs)
        } finally {
            File(filesDir, "listen-history").deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug004B_forgetADuringPendingFlushNeverResurrectsAAndStartsBAtZeroForSameUri() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = context.filesDir
        ListenHistory.init(context)
        ListenHistory.clear()
        File(filesDir, "listen-history").deleteRecursively()

        var elapsed = 2_000L
        var wall = 1_700_006_000_000L
        var gen = 1L
        var currentOwner: String? = "acct-a"
        val tracker = com.music.spotui.di.ListenTracker(
            elapsedRealtime = { elapsed },
            currentTimeMillis = { wall },
            currentGeneration = { gen },
            currentOwnerKey = { currentOwner },
            requireVerifiedOwner = true,
            onRecordForOwner = { listen, guest, ownerKey ->
                ListenHistory.record(listen, guest = guest, expectedOwnerKey = ownerKey)
            },
        )
        val sharedSong = com.music.spotui.data.entity.SongsModel(
            id = 303,
            title = "Shared Track",
            album = "Shared Album",
            singer = "Shared Artist",
            coverUri = "",
            url = "spotify:track:shared99",
            spotifyTrackId = "shared99",
        )

        try {
            assertTrue(ListenHistory.claim("acct-a"))
            tracker.update("spotify:track:shared99", sharedSong, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
            elapsed += 42_000L
            wall += 42_000L

            // Forget A while its 42s listen is pending in the tracker.
            val leavingGen = gen
            gen++
            tracker.seal(retiredGeneration = leavingGen, flushEligible = false, fallbackOwnerKey = "acct-a")
            ListenHistory.clearForAccount("acct-a")

            // Stale owner-scoped record after forget must NOT resurrect A's history.
            ListenHistory.record(
                sampleListen("Resurrected A", at = wall),
                guest = false,
                expectedOwnerKey = "acct-a",
            )
            assertFalse("Active history file must not be resurrected after forget", File(filesDir, "listen_history.jsonl").exists())
            assertFalse("Parked history file for A must not exist after forget", File(filesDir, "listen-history/acct-a.jsonl").exists())

            // Claim B and play the EXACT SAME URI for 10s -> must start at zero (not inherit A's 42s).
            currentOwner = "acct-b"
            assertTrue(ListenHistory.claim("acct-b"))
            elapsed += 30_000L
            wall += 30_000L
            tracker.update("spotify:track:shared99", sharedSong, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
            elapsed += 10_000L
            wall += 10_000L
            tracker.update("spotify:track:shared99", sharedSong, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
            assertEquals(0, ListenHistory.all().size)

            // Verify clearForAccount for another owner, blank, or null cannot delete B's verified
            // history OR disturb B's verified ownership state (no re-claim needed!).
            ListenHistory.record(sampleListen("B Own Song", at = wall + 1_000L), guest = false, expectedOwnerKey = "acct-b")
            ListenHistory.clearForAccount("acct-a")
            ListenHistory.clearForAccount("")
            ListenHistory.clearForAccount(null)
            assertTrue(ListenHistory.isOwnerVerified())
            assertEquals("acct-b", ListenHistory.verifiedOwnerKey())
            assertEquals(listOf("B Own Song"), ListenHistory.all().map { it.title })

            // Re-claiming A confirms A was never resurrected.
            ListenHistory.park("acct-b")
            assertTrue(ListenHistory.claim("acct-a"))
            assertTrue("Forgotten account A must have zero listens", ListenHistory.all().isEmpty())
        } finally {
            File(filesDir, "listen-history").deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug004_verifiedOwnerDeletionAndSessionLostIsolationNeverExposeForeignHistory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = context.filesDir
        ListenHistory.init(context)
        ListenHistory.clear()
        File(filesDir, "listen-history").deleteRecursively()

        val blocker = File(filesDir, "listen-history/acct-a.jsonl")
        try {
            // 1. Blank/null/unverified clearForAccount must NOT delete an unstamped active file.
            // Legacy bytes must survive, but an unclaimed session can no longer create or read them.
            val legacy = ListenHistory.serialize(sampleListen("Unstamped Track", at = 1_700_007_000_000L)) + "\n"
            val activeFile = File(filesDir, "listen_history.jsonl")
            activeFile.writeText(legacy)
            assertTrue(activeFile.isFile)
            ListenHistory.clearForAccount(null)
            ListenHistory.clearForAccount("   ")
            ListenHistory.clearForAccount("acct-unknown")
            assertTrue("Unverified clearForAccount must not delete unstamped history", activeFile.isFile)
            assertEquals(legacy, activeFile.readText())
            assertTrue(ListenHistory.all().isEmpty())

            // 2. Failed-claim isolation: if claim("acct-b") fails while acct-a's file stays on disk,
            // clearForAccount("acct-b") must keep acct-a's file intact AND keep access BLOCKED.
            ListenHistory.clear()
            assertTrue(ListenHistory.claim("acct-a"))
            ListenHistory.record(sampleListen("A Protected", at = 1_700_007_060_000L), guest = false, expectedOwnerKey = "acct-a")
            blocker.mkdirs()
            File(blocker, "lock").writeText("block")
            assertFalse(ListenHistory.claim("acct-b"))
            assertFalse(ListenHistory.isOwnerVerified())

            ListenHistory.clearForAccount("acct-b")
            assertTrue("Account A active file must survive clearing failed-claim Account B", activeFile.isFile)
            assertFalse("Clearing B after failed claim must NOT unblock reads of A's file", ListenHistory.isOwnerVerified())
            assertTrue("Account A events must remain hidden after clearing failed-claim B", ListenHistory.all().isEmpty())

            // Unblock and reclaim A -> A recovers intact.
            blocker.deleteRecursively()
            assertTrue(ListenHistory.claim("acct-a"))
            assertEquals(listOf("A Protected"), ListenHistory.all().map { it.title })

            // 3. sessionLost isolation: markSessionUnverified blocks verifiedOwnerKey() and writes
            // until the next account claims, preventing Account B from writing into Account A's file.
            ListenHistory.markSessionUnverified()
            assertFalse(ListenHistory.isOwnerVerified())
            assertEquals(null, ListenHistory.verifiedOwnerKey())
            assertTrue(ListenHistory.all().isEmpty())

            var elapsed = 1_000L
            val tracker = com.music.spotui.di.ListenTracker(
                elapsedRealtime = { elapsed },
                currentTimeMillis = { 1_700_007_120_000L },
                currentGeneration = { 2L },
                currentOwnerKey = { ListenHistory.verifiedOwnerKey() },
                requireVerifiedOwner = true,
                onRecordForOwner = { listen, guest, ownerKey ->
                    ListenHistory.record(listen, guest = guest, expectedOwnerKey = ownerKey)
                },
            )
            val bSong = com.music.spotui.data.entity.SongsModel(
                id = 404,
                title = "B Before Claim",
                album = "Album",
                singer = "Artist",
                coverUri = "",
                url = "spotify:track:bUnverified",
                spotifyTrackId = "bUnverified",
            )
            tracker.update("spotify:track:bUnverified", bSong, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
            elapsed += 45_000L
            tracker.update("spotify:track:bUnverified", bSong, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)

            // Re-confirming A shows ONLY A's original track, zero leakage from unverified B playback.
            assertTrue(ListenHistory.claim("acct-a"))
            assertTrue(ListenHistory.isOwnerVerified())
            assertEquals("acct-a", ListenHistory.verifiedOwnerKey())
            assertEquals(listOf("A Protected"), ListenHistory.all().map { it.title })
        } finally {
            blocker.deleteRecursively()
            File(filesDir, "listen-history").deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug002A_unverifiedOrOwnerlessSignedInBackupMakesZeroMutationsAndBlocksOwnerlessExport() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        ListenHistory.init(ctx)
        ListenHistory.clear()
        File(filesDir, "listen-history").deleteRecursively()
        com.music.spotui.data.api.ProfileCache.setIdForTest(null)

        val dir = File(ctx.cacheDir, "bug002a_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.create("Existing Playlist")
            LocalPlaylists.flushPendingWrites()
        }
        val moodFile = File(filesDir, "mood_tags.json").apply { writeText("""{"existing-mood":["CHILL"]}""") }
        val initialMoodBytes = moodFile.readBytes()
        val initialPlaylistBytes = plFile.readBytes()

        try {
            // 1. Account A creates a verified backup archive.
            val keyA = com.music.spotui.data.offline.OfflineAccounts.keyOf("user-a")
            com.music.spotui.data.api.ProfileCache.setIdForTest("user-a")
            assertTrue(ListenHistory.claim(keyA))
            ListenHistory.record(sampleListen("Account A Track", at = 1_700_008_000_000L))
            val archiveA = ListeningBackup.createSnapshot(ctx, isGuest = false)
            assertEquals(ListeningBackup.hashAccountOwner(keyA), archiveA.accountOwnerHash)

            // 1b. Cold-start / uninitialized ProfileCache (id == null) WITH stale on-disk owner stamp
            // MUST still be rejected as unready (zero mutations and blocked export).
            val historyBytesWithA = File(filesDir, "listen_history.jsonl").readBytes()
            com.music.spotui.data.api.ProfileCache.setIdForTest(null)
            assertFalse(com.music.spotui.data.api.ProfileCache.isAccountReady())
            try {
                ListeningBackup.createSnapshot(ctx, isGuest = false)
                fail("Expected ACCOUNT_MISMATCH when ProfileCache.id is null with stale disk stamp")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
            }
            for (mode in listOf(BackupRestoreMode.REPLACE, BackupRestoreMode.MERGE)) {
                try {
                    ListeningBackup.restoreSnapshot(ctx, archiveA, isGuest = false, mode = mode)
                    fail("Expected ACCOUNT_MISMATCH when ProfileCache.id is null with stale disk stamp (mode=$mode)")
                } catch (e: BackupException) {
                    assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
                }
            }
            assertTrue(historyBytesWithA.contentEquals(File(filesDir, "listen_history.jsonl").readBytes()))
            assertTrue(initialPlaylistBytes.contentEquals(plFile.readBytes()))
            assertTrue(initialMoodBytes.contentEquals(File(filesDir, "mood_tags.json").readBytes()))

            // 2. Park A -> active stamp is now empty while Account B profile is initializing.
            ListenHistory.park(keyA)
            com.music.spotui.data.api.ProfileCache.setIdForTest(null)
            assertEquals(null, ListenHistory.currentOwnerKey())

            // Direct signed-in importListens without an on-disk owner stamp must fail with IOException.
            try {
                ListenHistory.importListens(listOf(sampleListen("Unstamped Import")), guest = false, replace = true)
                fail("Expected IOException when importing signed-in listens without owner stamp")
            } catch (_: java.io.IOException) {
                // expected
            }
            assertFalse(File(filesDir, "listen_history.jsonl").exists())

            // Restoring A's archive with empty active stamp (both before and during B ProfileCache init)
            // MUST throw ACCOUNT_MISMATCH and make ZERO mutations to any store.
            for (profileId in listOf(null, "user-b")) {
                com.music.spotui.data.api.ProfileCache.setIdForTest(profileId)
                for (mode in listOf(BackupRestoreMode.REPLACE, BackupRestoreMode.MERGE)) {
                    try {
                        ListeningBackup.restoreSnapshot(ctx, archiveA, isGuest = false, mode = mode)
                        fail("Expected ACCOUNT_MISMATCH during B init (profile=$profileId, mode=$mode)")
                    } catch (e: BackupException) {
                        assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
                    }
                }
                // Ownerless signed-in export MUST also be blocked while unverified.
                try {
                    ListeningBackup.createSnapshot(ctx, isGuest = false)
                    fail("Expected ACCOUNT_MISMATCH blocking ownerless export (profile=$profileId)")
                } catch (e: BackupException) {
                    assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
                }
            }
            assertFalse(File(filesDir, "listen_history.jsonl").exists())
            assertTrue(initialPlaylistBytes.contentEquals(plFile.readBytes()))
            assertTrue(initialMoodBytes.contentEquals(File(filesDir, "mood_tags.json").readBytes()))

            // 3. Ready Account B claims cleanly; ownerless legacy archive requires explicit preview & MERGE approval.
            val keyB = com.music.spotui.data.offline.OfflineAccounts.keyOf("user-b")
            com.music.spotui.data.api.ProfileCache.setIdForTest("user-b")
            assertTrue(ListenHistory.claim(keyB))
            assertTrue(com.music.spotui.data.api.ProfileCache.isAccountReady())
            ListenHistory.record(sampleListen("Account B Existing", at = 1_700_008_060_000L))

            val legacyOwnerless = BackupPayload(
                isGuestScope = false,
                accountOwnerHash = "",
                accountListens = listOf(ListenHistory.serialize(sampleListen("Legacy Track", at = 1_700_008_120_000L))),
                localPlaylistsJson = """{"version":1,"playlists":[{"id":"legacy","name":"Legacy Playlist","created":1,"items":[]}],"additions":{}}""",
            )
            val preview = ListeningBackup.inspectPayload(legacyOwnerless)
            assertTrue(preview.isLegacyOwnerless)
            assertEquals(1, preview.listenCount)

            // Default restore rejects ownerless signed-in archive for both MERGE and REPLACE.
            for (mode in listOf(BackupRestoreMode.REPLACE, BackupRestoreMode.MERGE)) {
                try {
                    ListeningBackup.restoreSnapshot(ctx, legacyOwnerless, isGuest = false, mode = mode)
                    fail("Expected ACCOUNT_MISMATCH for default ownerless restore mode=$mode")
                } catch (e: BackupException) {
                    assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
                }
            }
            // Even with allowLegacyOwnerlessMerge = true, REPLACE is still rejected.
            try {
                ListeningBackup.restoreSnapshot(
                    ctx,
                    legacyOwnerless,
                    isGuest = false,
                    mode = BackupRestoreMode.REPLACE,
                    allowLegacyOwnerlessMerge = true,
                )
                fail("Expected ACCOUNT_MISMATCH for ownerless REPLACE")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
            }
            assertEquals(listOf("Account B Existing"), ListenHistory.all().map { it.title })
            assertTrue(initialPlaylistBytes.contentEquals(plFile.readBytes()))
            assertTrue(initialMoodBytes.contentEquals(File(filesDir, "mood_tags.json").readBytes()))

            // Explicit verified MERGE succeeds without deleting B's existing listen.
            val merged = ListeningBackup.restoreSnapshot(
                ctx,
                legacyOwnerless,
                isGuest = false,
                mode = BackupRestoreMode.MERGE,
                allowLegacyOwnerlessMerge = true,
            )
            assertEquals(2, merged.listensInStore)
            assertEquals(listOf("Account B Existing", "Legacy Track"), ListenHistory.all().map { it.title })
        } finally {
            com.music.spotui.data.api.ProfileCache.setIdForTest(null)
            ListeningBackup.onAfterDecryptForTest = null
            ListeningBackup.onBeforeCommitForTest = null
            ListeningBackup.onBeforeSnapshotReturnForTest = null
            dir.deleteRecursively()
            File(filesDir, "listen-history").deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug002B_accountSwitchAfterDecryptAndBeforeCommitAbortsWithZeroStoreMutations() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        ListenHistory.init(ctx)
        ListenHistory.clear()
        File(filesDir, "listen-history").deleteRecursively()

        val dir = File(ctx.cacheDir, "bug002b_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.create("B Original Playlist")
            LocalPlaylists.flushPendingWrites()
        }
        File(filesDir, "mood_tags.json").writeText("""{"b-mood":["DARK"]}""")

        val keyA = com.music.spotui.data.offline.OfflineAccounts.keyOf("switch-user-a")
        val keyB = com.music.spotui.data.offline.OfflineAccounts.keyOf("switch-user-b")

        try {
            // Seed B's parked history so switching A -> B exposes B's real history.
            com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-b")
            assertTrue(ListenHistory.claim(keyB))
            ListenHistory.record(sampleListen("B Protected Listen", at = 1_700_009_000_000L))
            ListenHistory.park(keyB)

            // Sign in as A and create A's encrypted archive file.
            com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-a")
            assertTrue(ListenHistory.claim(keyA))
            ListenHistory.record(sampleListen("A Original Listen", at = 1_700_009_060_000L))
            val payloadA = BackupPayload(
                isGuestScope = false,
                accountOwnerHash = ListeningBackup.hashAccountOwner(keyA),
                accountListens = listOf(ListenHistory.serialize(sampleListen("A Restored Listen", at = 1_700_009_120_000L))),
                localPlaylistsJson = """{"version":1,"playlists":[{"id":"overwrite","name":"Overwrite Playlist","created":1,"items":[]}],"additions":{}}""",
                moodTagsJson = """{"b-mood":["HAPPY"]}""",
            )
            val encrypted = ListeningBackup.encrypt(payloadA, "switch-passphrase", iterations = 10_000)
            val archiveFile = File(dir, "acctA.distortion-backup").apply { writeBytes(encrypted) }
            val playlistBytesBefore = plFile.readBytes()
            val moodBytesBefore = File(filesDir, "mood_tags.json").readBytes()

            // Case 1: Switch A -> B AFTER decrypt and BEFORE restoreSnapshot commit in restoreFromUri.
            ListeningBackup.onAfterDecryptForTest = {
                ListenHistory.park(keyA)
                com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-b")
                assertTrue(ListenHistory.claim(keyB))
            }
            try {
                ListeningBackup.restoreFromUri(
                    ctx,
                    android.net.Uri.fromFile(archiveFile),
                    "switch-passphrase",
                    isGuest = false,
                    mode = BackupRestoreMode.REPLACE,
                )
                fail("Expected ACCOUNT_MISMATCH when account switches after decrypt")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
            } finally {
                ListeningBackup.onAfterDecryptForTest = null
            }

            // B's history, playlists, and moods must be 100% unchanged!
            assertEquals(listOf("B Protected Listen"), ListenHistory.all().map { it.title })
            assertTrue(playlistBytesBefore.contentEquals(plFile.readBytes()))
            assertTrue(moodBytesBefore.contentEquals(File(filesDir, "mood_tags.json").readBytes()))

            // Case 2: Switch A -> B right BEFORE commit inside restoreSnapshot (after initial owner check).
            ListenHistory.park(keyB)
            com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-a")
            assertTrue(ListenHistory.claim(keyA))
            ListeningBackup.onBeforeCommitForTest = {
                ListenHistory.park(keyA)
                com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-b")
                assertTrue(ListenHistory.claim(keyB))
            }
            try {
                ListeningBackup.restoreSnapshot(ctx, payloadA, isGuest = false, mode = BackupRestoreMode.REPLACE)
                fail("Expected ACCOUNT_MISMATCH when account switches immediately before commit")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
            } finally {
                ListeningBackup.onBeforeCommitForTest = null
            }

            assertEquals(listOf("B Protected Listen"), ListenHistory.all().map { it.title })
            assertTrue(playlistBytesBefore.contentEquals(plFile.readBytes()))
            assertTrue(moodBytesBefore.contentEquals(File(filesDir, "mood_tags.json").readBytes()))

            // Case 3: Switch A -> B after decrypt during an approved legacy ownerless MERGE aborts with ACCOUNT_MISMATCH.
            ListenHistory.park(keyB)
            com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-a")
            assertTrue(ListenHistory.claim(keyA))
            val legacyPayload = BackupPayload(
                isGuestScope = false,
                accountOwnerHash = "",
                accountListens = listOf(ListenHistory.serialize(sampleListen("Legacy After Switch", at = 1_700_009_180_000L))),
            )
            val legacyFile = File(dir, "legacy.distortion-backup").apply {
                writeBytes(ListeningBackup.encrypt(legacyPayload, "switch-passphrase", iterations = 10_000))
            }
            ListeningBackup.onAfterDecryptForTest = {
                ListenHistory.park(keyA)
                com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-b")
                assertTrue(ListenHistory.claim(keyB))
            }
            try {
                ListeningBackup.restoreFromUri(
                    ctx,
                    android.net.Uri.fromFile(legacyFile),
                    "switch-passphrase",
                    isGuest = false,
                    mode = BackupRestoreMode.MERGE,
                    allowLegacyOwnerlessMerge = true,
                )
                fail("Expected ACCOUNT_MISMATCH on account switch after decrypt of legacy merge")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
            } finally {
                ListeningBackup.onAfterDecryptForTest = null
            }
            assertEquals(listOf("B Protected Listen"), ListenHistory.all().map { it.title })
            assertTrue(playlistBytesBefore.contentEquals(plFile.readBytes()))
            assertTrue(moodBytesBefore.contentEquals(File(filesDir, "mood_tags.json").readBytes()))

            // Case 4: Session generation change (ABA: sessionLost + reclaim A) after decrypt aborts with ACCOUNT_MISMATCH.
            ListenHistory.park(keyB)
            com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-a")
            assertTrue(ListenHistory.claim(keyA))
            ListeningBackup.onAfterDecryptForTest = {
                com.music.spotui.di.SessionActions.sessionLost()
                com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-a")
                assertTrue(ListenHistory.claim(keyA))
            }
            try {
                ListeningBackup.restoreFromUri(
                    ctx,
                    android.net.Uri.fromFile(archiveFile),
                    "switch-passphrase",
                    isGuest = false,
                    mode = BackupRestoreMode.REPLACE,
                )
                fail("Expected ACCOUNT_MISMATCH when SessionActions.generation advances after decrypt")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
            } finally {
                ListeningBackup.onAfterDecryptForTest = null
            }
            assertEquals(listOf("A Original Listen"), ListenHistory.all().map { it.title })
            assertTrue(playlistBytesBefore.contentEquals(plFile.readBytes()))
            assertTrue(moodBytesBefore.contentEquals(File(filesDir, "mood_tags.json").readBytes()))

            // Case 5: Switch mid-snapshot during createSnapshot aborts with ACCOUNT_MISMATCH.
            ListenHistory.park(keyA)
            com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-b")
            assertTrue(ListenHistory.claim(keyB))
            ListeningBackup.onBeforeSnapshotReturnForTest = {
                ListenHistory.park(keyB)
                com.music.spotui.data.api.ProfileCache.setIdForTest("switch-user-a")
                assertTrue(ListenHistory.claim(keyA))
            }
            try {
                ListeningBackup.createSnapshot(ctx, isGuest = false)
                fail("Expected ACCOUNT_MISMATCH when account switches mid-snapshot")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.ACCOUNT_MISMATCH, e.code)
            } finally {
                ListeningBackup.onBeforeSnapshotReturnForTest = null
            }
        } finally {
            com.music.spotui.data.api.ProfileCache.setIdForTest(null)
            ListeningBackup.onAfterDecryptForTest = null
            ListeningBackup.onBeforeCommitForTest = null
            ListeningBackup.onBeforeSnapshotReturnForTest = null
            dir.deleteRecursively()
            File(filesDir, "listen-history").deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug005A_invalidRowsOrUnknownSchemaKeepAllStoresByteIdenticalAndNameSection() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        ListenHistory.init(ctx)
        ListenHistory.clear()
        ListenHistory.importListens(
            listOf(sampleListen("Keep Guest Song", at = 1_700_010_000_000L)),
            guest = true,
            replace = true,
        )

        val dir = File(ctx.cacheDir, "bug005a_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.create("Keep Playlist")
            LocalPlaylists.flushPendingWrites()
        }

        GuestSavedLibrary.init(ctx)
        val keptBookmark = com.music.spotui.data.catalogue.CatalogueEntry(
            uri = "spotify:track:${"K".repeat(22)}",
            title = "Keep Bookmark",
            subtitle = "Artist",
            image = "",
            kind = com.music.spotui.data.catalogue.CatalogueKind.TRACK,
        )
        GuestSavedLibrary.store.importEntries(listOf(keptBookmark), replace = true)
        val searchStore = GuestSearchHistory(ctx)
        searchStore.clear()
        searchStore.add("keep search")
        com.music.spotui.data.ai.MoodTagStore.importJson(ctx, """{"keep-track":["CHILL"]}""", replace = true)

        val guestHistoryFile = File(filesDir, "guest_listen_history.jsonl")
        val guestSavedFile = File(filesDir, GuestSavedLibraryStore.FILE_NAME)
        val moodFile = File(filesDir, "mood_tags.json")
        val historyBytes = guestHistoryFile.readBytes()
        val playlistBytes = plFile.readBytes()
        val savedBytes = guestSavedFile.readBytes()
        val moodBytes = moodFile.readBytes()

        fun assertAllStoresByteIdentical() {
            assertTrue("guest_listen_history.jsonl changed", historyBytes.contentEquals(guestHistoryFile.readBytes()))
            assertTrue("local_playlists.json changed", playlistBytes.contentEquals(plFile.readBytes()))
            assertTrue("guest_saved_library.json changed", savedBytes.contentEquals(guestSavedFile.readBytes()))
            assertTrue("mood_tags.json changed", moodBytes.contentEquals(moodFile.readBytes()))
            assertEquals(listOf("keep search"), searchStore.read())
        }

        val validListenLine = ListenHistory.serialize(sampleListen("Valid Row", at = 1_700_010_060_000L))
        val badListenLine = """{"at":1700010120000,"key":"bad","title":"Broken","ms":60000,"src":"UNKNOWN_ENUM"}"""
        val badBookmarkJson = """[{"uri":"https://evil.example/not-spotify","title":"Bad","subtitle":"","image":"","kind":"TRACK"}]"""

        try {
            // 1. Authenticated fixture with one broken listen AND one invalid bookmark -> rejected naming guestListens.
            val brokenBoth = BackupPayload(
                isGuestScope = true,
                guestListens = listOf(validListenLine, badListenLine),
                guestSavedJson = badBookmarkJson,
                localPlaylistsJson = """{"version":1,"playlists":[],"additions":{}}""",
                moodTagsJson = """{"other":["HAPPY"]}""",
            )
            val encryptedBroken = ListeningBackup.encrypt(brokenBoth, "bug005-passphrase", iterations = 10_000)
            val decryptedBroken = ListeningBackup.decrypt(encryptedBroken, "bug005-passphrase")
            try {
                ListeningBackup.restoreSnapshot(ctx, decryptedBroken, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected INVALID_FORMAT for broken listen row")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
                assertTrue("Error must name guestListens section: ${e.message}", e.message!!.contains("guestListens"))
                assertTrue("Error must include row count: ${e.message}", e.message!!.contains("2"))
            }
            assertAllStoresByteIdentical()

            // 2. Valid listens + invalid bookmark -> rejected naming guestSaved with row count, zero mutations.
            val brokenBookmark = BackupPayload(
                isGuestScope = true,
                guestListens = listOf(validListenLine),
                guestSavedJson = badBookmarkJson,
            )
            try {
                ListeningBackup.restoreSnapshot(ctx, brokenBookmark, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected INVALID_FORMAT for invalid bookmark row")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
                assertTrue("Error must name guestSaved section: ${e.message}", e.message!!.contains("guestSaved"))
                assertTrue("Error must include row count: ${e.message}", e.message!!.contains("1"))
            }
            assertAllStoresByteIdentical()

            // 3. Unsupported localPlaylists schema version -> rejected naming localPlaylists, zero mutations.
            val badPlaylistVersion = BackupPayload(
                isGuestScope = true,
                guestListens = listOf(validListenLine),
                localPlaylistsJson = """{"version":999,"playlists":[],"additions":{}}""",
            )
            try {
                ListeningBackup.restoreSnapshot(ctx, badPlaylistVersion, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected INVALID_FORMAT for unsupported playlist schema version")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
                assertTrue("Error must name localPlaylists section: ${e.message}", e.message!!.contains("localPlaylists"))
            }
            assertAllStoresByteIdentical()

            // 4. Unknown TrackMood enum in moodTagsJson -> rejected naming moodTags, zero mutations.
            val badMood = BackupPayload(
                isGuestScope = true,
                guestListens = listOf(validListenLine),
                moodTagsJson = """{"k1":["NOT_A_VALID_MOOD"]}""",
            )
            try {
                ListeningBackup.restoreSnapshot(ctx, badMood, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected INVALID_FORMAT for unknown mood enum")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
                assertTrue("Error must name moodTags section: ${e.message}", e.message!!.contains("moodTags"))
            }
            assertAllStoresByteIdentical()

            // 5. Invalid guestSearches row -> rejected naming guestSearches with row count, zero mutations.
            val badSearch = BackupPayload(
                isGuestScope = true,
                guestListens = listOf(validListenLine),
                guestSearches = listOf("ok term", "x"),
            )
            try {
                ListeningBackup.restoreSnapshot(ctx, badSearch, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected INVALID_FORMAT for invalid search term")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
                assertTrue("Error must name guestSearches section: ${e.message}", e.message!!.contains("guestSearches"))
                assertTrue("Error must include row count: ${e.message}", e.message!!.contains("2"))
            }
            assertAllStoresByteIdentical()

            // 6. Unknown top-level schema key rejected on parse naming the unknown section.
            try {
                BackupPayload.fromJson("""{"version":1,"isGuestScope":true,"guestListens":[],"futureSection":[1,2]}""")
                fail("Expected INVALID_FORMAT for unknown schema section")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
                assertTrue("Error must name unknown section: ${e.message}", e.message!!.contains("futureSection"))
            }

            // 7. Missing required scoped listens array rejected naming guestListens, zero mutations.
            val missingRequired = BackupPayload.fromJson("""{"version":1,"isGuestScope":true}""")
            try {
                ListeningBackup.restoreSnapshot(ctx, missingRequired, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected INVALID_FORMAT for missing required guestListens array")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
                assertTrue("Error must name guestListens section: ${e.message}", e.message!!.contains("guestListens"))
            }
            assertAllStoresByteIdentical()
        } finally {
            dir.deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug005B_explicitEmptySectionClearsWhileAbsentOptionalMoodAndSectionsArePreserved() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        ListenHistory.init(ctx)
        ListenHistory.clear()
        ListenHistory.importListens(
            listOf(sampleListen("Old Guest Song", at = 1_700_011_000_000L)),
            guest = true,
            replace = true,
        )

        val dir = File(ctx.cacheDir, "bug005b_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.create("Preserved Playlist")
            LocalPlaylists.flushPendingWrites()
        }

        GuestSavedLibrary.init(ctx)
        val existingBookmark = com.music.spotui.data.catalogue.CatalogueEntry(
            uri = "spotify:track:${"P".repeat(22)}",
            title = "Bookmark To Clear",
            subtitle = "Artist",
            image = "",
            kind = com.music.spotui.data.catalogue.CatalogueKind.TRACK,
        )
        GuestSavedLibrary.store.importEntries(listOf(existingBookmark), replace = true)
        val searchStore = GuestSearchHistory(ctx)
        searchStore.clear()
        searchStore.add("preserved search")
        assertTrue(com.music.spotui.data.ai.MoodTagStore.importJson(ctx, """{"keep-mood":["DARK"]}""", replace = true))

        try {
            // Archive has EXPLICIT valid empty guestListens ([]) and guestSavedJson ("[]"),
            // while moodTagsJson, localPlaylistsJson, and guestSearches are ABSENT.
            val parsedPartial = BackupPayload.fromJson(
                """{"version":1,"exportedAtMs":1700011060000,"isGuestScope":true,"guestListens":[],"guestSavedJson":"[]"}""",
            )
            assertFalse(parsedPartial.hasGuestSearches)
            assertEquals("", parsedPartial.moodTagsJson)
            assertEquals("", parsedPartial.localPlaylistsJson)

            val result = ListeningBackup.restoreSnapshot(ctx, parsedPartial, isGuest = true, mode = BackupRestoreMode.REPLACE)
            // Explicitly empty scoped sections are cleared:
            assertEquals(0, result.listensInStore)
            assertEquals(0, ListenHistory.allGuest().size)
            assertEquals(0, result.savedBookmarksInStore)
            assertEquals(0, GuestSavedLibrary.store.entries.value.size)

            // Absent optional sections are preserved intact:
            assertEquals(1, result.playlistsInStore)
            assertEquals(listOf("Preserved Playlist"), LocalPlaylists.list().map { it.name })
            assertEquals(1, result.searchesInStore)
            assertEquals(listOf("preserved search"), searchStore.read())
            assertFalse(result.moodTagsRestored)
            val preservedMoodJson = org.json.JSONObject(File(filesDir, "mood_tags.json").readText())
            assertEquals("DARK", preservedMoodJson.getJSONArray("keep-mood").getString(0))

            // Explicit valid empty moodTagsJson ("{}"), localPlaylistsJson, and guestSearches ([]) DO clear on REPLACE:
            val parsedExplicitEmpty = BackupPayload.fromJson(
                """{"version":1,"exportedAtMs":1700011120000,"isGuestScope":true,"guestListens":[],"localPlaylistsJson":"{\"version\":1,\"playlists\":[],\"additions\":{}}","guestSearches":[],"moodTagsJson":"{}"}""",
            )
            val cleared = ListeningBackup.restoreSnapshot(
                ctx,
                parsedExplicitEmpty,
                isGuest = true,
                mode = BackupRestoreMode.REPLACE,
                replaceSharedSections = true,
            )
            assertEquals(0, cleared.playlistsInStore)
            assertEquals(0, LocalPlaylists.list().size)
            assertEquals(0, cleared.searchesInStore)
            assertTrue(searchStore.read().isEmpty())
            assertTrue(cleared.moodTagsRestored)
            assertEquals(0, org.json.JSONObject(File(filesDir, "mood_tags.json").readText()).length())
        } finally {
            dir.deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug006A_faultAtEveryDurableBoundaryRecoversExactOldOrCommittedGeneration() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        val dir = File(ctx.cacheDir, "bug006a_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val guestHistoryFile = File(filesDir, "guest_listen_history.jsonl")
        val guestSavedFile = File(filesDir, GuestSavedLibraryStore.FILE_NAME)
        val moodFile = File(filesDir, "mood_tags.json")
        val recoveryDir = File(filesDir, "backup_recovery")

        val oldBookmark = com.music.spotui.data.catalogue.CatalogueEntry(
            uri = "spotify:track:${"O".repeat(22)}",
            title = "Old Bookmark",
            subtitle = "Old Artist",
            image = "",
            kind = com.music.spotui.data.catalogue.CatalogueKind.TRACK,
        )
        val newBookmark = com.music.spotui.data.catalogue.CatalogueEntry(
            uri = "spotify:track:${"N".repeat(22)}",
            title = "New Bookmark",
            subtitle = "New Artist",
            image = "",
            kind = com.music.spotui.data.catalogue.CatalogueKind.TRACK,
        )
        val incomingPayload = BackupPayload(
            isGuestScope = true,
            guestListens = listOf(ListenHistory.serialize(sampleListen("New Guest Track", at = 1_700_012_060_000L))),
            localPlaylistsJson = """{"version":1,"playlists":[{"id":"new-pl","name":"New Playlist","created":2,"items":[]}],"additions":{}}""",
            guestSavedJson = GuestSavedLibraryStore.encode(listOf(newBookmark)),
            guestSearches = listOf("new search term"),
            moodTagsJson = """{"new-mood":["HAPPY"]}""",
        )

        suspend fun seedOldGeneration(includeMoodFile: Boolean = true) {
            ListeningBackup.onFaultPointForTest = null
            ListeningBackup.onRecoveryStepForTest = null
            ListeningBackup.usableSpaceProviderForTest = null
            recoveryDir.deleteRecursively()
            BackupWriteFence.clearRecoveryRequired()
            ListenHistory.init(ctx)
            ListenHistory.clear()
            ListenHistory.importListens(
                listOf(sampleListen("Old Guest Track", at = 1_700_012_000_000L)),
                guest = true,
                replace = true,
            )
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                plFile.delete()
                LocalPlaylists.resetForTest(plFile)
                LocalPlaylists.create("Old Playlist")
                LocalPlaylists.drainPendingWrites()
            }
            GuestSavedLibrary.init(ctx)
            GuestSavedLibrary.store.importEntries(listOf(oldBookmark), replace = true)
            val searches = GuestSearchHistory(ctx)
            assertTrue(searches.replaceAllCommitted(listOf("old search term")))
            if (includeMoodFile) {
                assertTrue(com.music.spotui.data.ai.MoodTagStore.importJson(ctx, """{"old-mood":["CHILL"]}""", replace = true))
            } else {
                moodFile.delete()
                com.music.spotui.data.ai.MoodTagStore.reloadAfterRecovery(ctx)
            }
        }

        try {
            // 1. Insufficient free space aborts before staging with zero mutations.
            seedOldGeneration()
            val oldHistoryBytes = guestHistoryFile.readBytes()
            val oldPlaylistBytes = plFile.readBytes()
            val oldSavedBytes = guestSavedFile.readBytes()
            val oldMoodBytes = moodFile.readBytes()

            ListeningBackup.usableSpaceProviderForTest = { 64L }
            try {
                ListeningBackup.restoreSnapshot(ctx, incomingPayload, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected IO_ERROR on insufficient storage space")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.IO_ERROR, e.code)
            } finally {
                ListeningBackup.usableSpaceProviderForTest = null
            }
            assertFalse(recoveryDir.exists())
            assertTrue(oldHistoryBytes.contentEquals(guestHistoryFile.readBytes()))
            assertTrue(oldPlaylistBytes.contentEquals(plFile.readBytes()))
            assertTrue(oldSavedBytes.contentEquals(guestSavedFile.readBytes()))
            assertTrue(oldMoodBytes.contentEquals(moodFile.readBytes()))

            // 2. Inject ENOSPC IOException right AFTER playlist write -> live rollback restores exact old generation.
            ListeningBackup.onFaultPointForTest = { point ->
                if (point == ListeningBackup.RestoreFaultPoint.AFTER_PLAYLISTS_WRITE) {
                    throw java.io.IOException("ENOSPC: No space left on device")
                }
            }
            try {
                ListeningBackup.restoreSnapshot(ctx, incomingPayload, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected IO_ERROR on no-space after playlist write")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.IO_ERROR, e.code)
            } finally {
                ListeningBackup.onFaultPointForTest = null
            }
            assertFalse(ListeningBackup.recoveryRequired.value)
            assertFalse(recoveryDir.exists())
            assertTrue(oldHistoryBytes.contentEquals(guestHistoryFile.readBytes()))
            assertTrue(oldPlaylistBytes.contentEquals(plFile.readBytes()))
            assertTrue(oldSavedBytes.contentEquals(guestSavedFile.readBytes()))
            assertTrue(oldMoodBytes.contentEquals(moodFile.readBytes()))
            assertEquals(listOf("old search term"), GuestSearchHistory(ctx).read())

            // 3. Simulate hard process death (SIGKILL) at EVERY pre-commit boundary -> startup recoverIfNeeded()
            // leaves 100% exact OLD generation.
            val preCommitPoints = listOf(
                ListeningBackup.RestoreFaultPoint.BEFORE_PREPARE,
                ListeningBackup.RestoreFaultPoint.AFTER_PREPARE_BEFORE_FIRST_WRITE,
                ListeningBackup.RestoreFaultPoint.AFTER_LISTENS_WRITE,
                ListeningBackup.RestoreFaultPoint.AFTER_PLAYLISTS_WRITE,
                ListeningBackup.RestoreFaultPoint.AFTER_SAVED_WRITE,
                ListeningBackup.RestoreFaultPoint.AFTER_SEARCHES_WRITE,
                ListeningBackup.RestoreFaultPoint.AFTER_MOODS_WRITE_BEFORE_COMMIT,
            )
            for (point in preCommitPoints) {
                seedOldGeneration()
                val hBefore = guestHistoryFile.readBytes()
                val pBefore = plFile.readBytes()
                val sBefore = guestSavedFile.readBytes()
                val mBefore = moodFile.readBytes()

                ListeningBackup.onFaultPointForTest = { p ->
                    if (p == point) throw ListeningBackup.SimulatedProcessDeathError()
                }
                try {
                    ListeningBackup.restoreSnapshot(ctx, incomingPayload, isGuest = true, mode = BackupRestoreMode.REPLACE)
                    fail("Expected SimulatedProcessDeathError at $point")
                } catch (_: ListeningBackup.SimulatedProcessDeathError) {
                    // expected simulated crash
                } finally {
                    ListeningBackup.onFaultPointForTest = null
                }

                // Startup recovery before exposing stores:
                val outcome = ListeningBackup.recoverIfNeeded(ctx)
                val expectedOutcome = if (point == ListeningBackup.RestoreFaultPoint.BEFORE_PREPARE) {
                    RecoveryOutcome.CLEANED_INCOMPLETE_STAGING
                } else {
                    RecoveryOutcome.ROLLED_BACK
                }
                assertEquals("Unexpected recovery outcome at $point", expectedOutcome, outcome)
                assertFalse(ListeningBackup.recoveryRequired.value)
                assertFalse("Recovery dir must be cleaned after $point", recoveryDir.exists())
                assertTrue("History bytes diverged after $point", hBefore.contentEquals(guestHistoryFile.readBytes()))
                assertTrue("Playlist bytes diverged after $point", pBefore.contentEquals(plFile.readBytes()))
                assertTrue("Saved bytes diverged after $point", sBefore.contentEquals(guestSavedFile.readBytes()))
                assertTrue("Mood bytes diverged after $point", mBefore.contentEquals(moodFile.readBytes()))
                assertEquals(listOf("Old Guest Track"), ListenHistory.allGuest().map { it.title })
                assertEquals(listOf("Old Playlist"), LocalPlaylists.list().map { it.name })
                assertEquals(listOf("old search term"), GuestSearchHistory(ctx).read())
            }

            // 4. Absent-file marker: when mood_tags.json did NOT exist before restore and crash happens
            // after writing mood_tags.json, startup recovery removes mood_tags.json back to absent!
            seedOldGeneration(includeMoodFile = false)
            assertFalse(moodFile.exists())
            ListeningBackup.onFaultPointForTest = { p ->
                if (p == ListeningBackup.RestoreFaultPoint.AFTER_MOODS_WRITE_BEFORE_COMMIT) {
                    throw ListeningBackup.SimulatedProcessDeathError()
                }
            }
            try {
                ListeningBackup.restoreSnapshot(ctx, incomingPayload, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected crash after mood write")
            } catch (_: ListeningBackup.SimulatedProcessDeathError) {
                // expected
            } finally {
                ListeningBackup.onFaultPointForTest = null
            }
            assertTrue("mood_tags.json was created before crash", moodFile.exists())
            assertEquals(RecoveryOutcome.ROLLED_BACK, ListeningBackup.recoverIfNeeded(ctx))
            assertFalse("Absent mood_tags.json must be deleted on recovery", moodFile.exists())
            assertTrue(
                "MoodTagStore in-memory cache must not retain rolled-back mood override",
                com.music.spotui.data.ai.MoodTagStore.loadTaggedLibrary(ctx, isGuest = true).none { it.key == "new-mood" },
            )

            // 5. Simulate hard process death AFTER COMMITTED marker and BEFORE cleanup -> startup recovery
            // verifies committed generation, cleans journal without duplicating imports.
            seedOldGeneration()
            ListeningBackup.onFaultPointForTest = { p ->
                if (p == ListeningBackup.RestoreFaultPoint.AFTER_COMMIT_BEFORE_CLEANUP) {
                    throw ListeningBackup.SimulatedProcessDeathError()
                }
            }
            try {
                ListeningBackup.restoreSnapshot(
                    ctx,
                    incomingPayload,
                    isGuest = true,
                    mode = BackupRestoreMode.REPLACE,
                    replaceSharedSections = true,
                )
                fail("Expected crash after COMMITTED before cleanup")
            } catch (_: ListeningBackup.SimulatedProcessDeathError) {
                // expected
            } finally {
                ListeningBackup.onFaultPointForTest = null
            }
            assertTrue(recoveryDir.exists())
            assertEquals(RecoveryOutcome.COMMITTED_CLEANED, ListeningBackup.recoverIfNeeded(ctx))
            assertFalse(recoveryDir.exists())
            assertFalse(ListeningBackup.recoveryRequired.value)
            assertEquals(listOf("New Guest Track"), ListenHistory.allGuest().map { it.title })
            assertEquals(listOf("New Playlist"), LocalPlaylists.list().map { it.name })
            assertEquals(listOf("New Bookmark"), GuestSavedLibrary.store.entries.value.map { it.title })
            assertEquals(listOf("new search term"), GuestSearchHistory(ctx).read())
            assertEquals("HAPPY", org.json.JSONObject(moodFile.readText()).getJSONArray("new-mood").getString(0))

            // 6. Non-crash IOException AFTER durable COMMITTED marker still returns committed result and cleans journal.
            seedOldGeneration()
            ListeningBackup.onFaultPointForTest = { p ->
                if (p == ListeningBackup.RestoreFaultPoint.AFTER_COMMIT_BEFORE_CLEANUP) {
                    throw java.io.IOException("Simulated post-commit cleanup hiccup")
                }
            }
            val postCommitRes = try {
                ListeningBackup.restoreSnapshot(ctx, incomingPayload, isGuest = true, mode = BackupRestoreMode.REPLACE)
            } finally {
                ListeningBackup.onFaultPointForTest = null
            }
            assertEquals(1, postCommitRes.listensInStore)
            assertFalse(ListeningBackup.recoveryRequired.value)
            assertFalse(recoveryDir.exists())
            assertEquals(listOf("New Guest Track"), ListenHistory.allGuest().map { it.title })

            // 7. Signed-in crash & recovery preserves listen_history.owner stamp, account listens, playlists, and moods.
            val signedInKey = com.music.spotui.data.offline.OfflineAccounts.keyOf("bug006-user")
            com.music.spotui.data.api.ProfileCache.setIdForTest("bug006-user")
            try {
                assertTrue(ListenHistory.claim(signedInKey))
                ListenHistory.record(sampleListen("Signed-In Original", at = 1_700_012_300_000L))
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    plFile.delete()
                    LocalPlaylists.resetForTest(plFile)
                    LocalPlaylists.create("Signed-In Original Playlist")
                    LocalPlaylists.drainPendingWrites()
                }
                assertTrue(com.music.spotui.data.ai.MoodTagStore.importJson(ctx, """{"si-orig":["CHILL"]}""", replace = true))
                val siHistoryFile = File(filesDir, "listen_history.jsonl")
                val siHistoryBefore = siHistoryFile.readBytes()
                val siPlaylistBefore = plFile.readBytes()
                val siMoodBefore = moodFile.readBytes()

                val siIncoming = BackupPayload(
                    isGuestScope = false,
                    accountOwnerHash = ListeningBackup.hashAccountOwner(signedInKey),
                    accountListens = listOf(ListenHistory.serialize(sampleListen("Signed-In Incoming", at = 1_700_012_360_000L))),
                    localPlaylistsJson = """{"version":1,"playlists":[{"id":"si-new","name":"Signed-In New","created":3,"items":[]}],"additions":{}}""",
                    moodTagsJson = """{"si-new":["DARK"]}""",
                )
                ListeningBackup.onFaultPointForTest = { p ->
                    if (p == ListeningBackup.RestoreFaultPoint.AFTER_PLAYLISTS_WRITE) {
                        throw ListeningBackup.SimulatedProcessDeathError()
                    }
                }
                try {
                    ListeningBackup.restoreSnapshot(ctx, siIncoming, isGuest = false, mode = BackupRestoreMode.REPLACE)
                    fail("Expected signed-in crash after playlists write")
                } catch (_: ListeningBackup.SimulatedProcessDeathError) {
                    // expected
                } finally {
                    ListeningBackup.onFaultPointForTest = null
                }
                assertEquals(RecoveryOutcome.ROLLED_BACK, ListeningBackup.recoverIfNeeded(ctx))
                assertEquals(signedInKey, ListenHistory.currentOwnerKey())
                assertTrue(siHistoryBefore.contentEquals(siHistoryFile.readBytes()))
                assertTrue(siPlaylistBefore.contentEquals(plFile.readBytes()))
                assertTrue(siMoodBefore.contentEquals(moodFile.readBytes()))
                assertEquals(listOf("Signed-In Original"), ListenHistory.all().map { it.title })
                assertEquals(listOf("Signed-In Original Playlist"), LocalPlaylists.list().map { it.name })
            } finally {
                com.music.spotui.data.api.ProfileCache.setIdForTest(null)
            }
        } finally {
            ListeningBackup.onFaultPointForTest = null
            ListeningBackup.onRecoveryStepForTest = null
            ListeningBackup.usableSpaceProviderForTest = null
            recoveryDir.deleteRecursively()
            BackupWriteFence.clearRecoveryRequired()
            dir.deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug006B_interruptedRecoveryTwiceRemainsIdempotentAndRefusesSimultaneousPlaylistEdit() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        val dir = File(ctx.cacheDir, "bug006b_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val guestHistoryFile = File(filesDir, "guest_listen_history.jsonl")
        val recoveryDir = File(filesDir, "backup_recovery")

        try {
            recoveryDir.deleteRecursively()
            BackupWriteFence.clearRecoveryRequired()
            ListenHistory.init(ctx)
            ListenHistory.clear()
            ListenHistory.importListens(
                listOf(sampleListen("Original Guest Song", at = 1_700_013_000_000L)),
                guest = true,
                replace = true,
            )
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalPlaylists.resetForTest(plFile)
                LocalPlaylists.create("Original Playlist")
                LocalPlaylists.drainPendingWrites()
            }
            GuestSavedLibrary.init(ctx)
            GuestSavedLibrary.store.importEntries(emptyList(), replace = true)
            GuestSearchHistory(ctx).replaceAllCommitted(listOf("original query"))
            com.music.spotui.data.ai.MoodTagStore.importJson(ctx, """{"orig":["CHILL"]}""", replace = true)

            val origHistoryBytes = guestHistoryFile.readBytes()
            val origPlaylistBytes = plFile.readBytes()

            val incoming = BackupPayload(
                isGuestScope = true,
                guestListens = listOf(ListenHistory.serialize(sampleListen("Incoming Guest Song", at = 1_700_013_060_000L))),
                localPlaylistsJson = """{"version":1,"playlists":[{"id":"inc","name":"Incoming Playlist","created":9,"items":[]}],"additions":{}}""",
                guestSavedJson = "[]",
                guestSearches = listOf("incoming query"),
                moodTagsJson = """{"inc":["DARK"]}""",
            )

            // Crash mid-restore right after writing playlists.
            ListeningBackup.onFaultPointForTest = { point ->
                if (point == ListeningBackup.RestoreFaultPoint.AFTER_PLAYLISTS_WRITE) {
                    throw ListeningBackup.SimulatedProcessDeathError()
                }
            }
            try {
                ListeningBackup.restoreSnapshot(ctx, incoming, isGuest = true, mode = BackupRestoreMode.REPLACE)
                fail("Expected crash after playlists write")
            } catch (_: ListeningBackup.SimulatedProcessDeathError) {
                // expected
            } finally {
                ListeningBackup.onFaultPointForTest = null
            }

            assertTrue(ListeningBackup.recoveryRequired.value)
            assertTrue(recoveryDir.exists())
            // Uncertain scope reads AND snapshot exports must be blocked across ALL stores until recovery verifies.
            assertTrue(LocalPlaylists.list().isEmpty())
            assertTrue(LocalPlaylists.playlists.isEmpty())
            assertTrue(LocalPlaylists.additions.isEmpty())
            assertTrue(ListenHistory.allGuest().isEmpty())
            GuestSavedLibrary.store.load()
            assertTrue(GuestSavedLibrary.store.entries.value.isEmpty())
            assertTrue(com.music.spotui.data.ai.MoodTagStore.loadTaggedLibrary(ctx, isGuest = true).isEmpty())
            try {
                ListeningBackup.createSnapshot(ctx, isGuest = true)
                fail("Expected createSnapshot to fail while recoveryRequired is true")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.IO_ERROR, e.code)
            }

            // Interruption #1 during recovery + simultaneous playlist edit attempt -> edit explicitly refused!
            val refusedBefore = BackupWriteFence.refusedEditCount.get()
            var editAttemptedDuringRecovery = false
            ListeningBackup.onRecoveryStepForTest = { step ->
                if (step == "playlists") {
                    // Simultaneous playlist edit while recovery holds the write fence:
                    LocalPlaylists.create("Sneaky Simultaneous Edit")
                    editAttemptedDuringRecovery = true
                    throw java.io.IOException("Interrupted recovery #1")
                }
            }
            assertEquals(RecoveryOutcome.FAILED_RETAINED, ListeningBackup.recoverIfNeeded(ctx))
            assertTrue(editAttemptedDuringRecovery)
            assertTrue("Simultaneous edit must be explicitly refused", BackupWriteFence.refusedEditCount.get() > refusedBefore)
            assertTrue(ListeningBackup.recoveryRequired.value)
            assertTrue("Journal must be retained after failed recovery #1", recoveryDir.exists())

            // Also attempt a playlist edit while recoveryRequired is true -> explicitly refused!
            val refusedBefore2 = BackupWriteFence.refusedEditCount.get()
            LocalPlaylists.create("Sneaky Pending Edit")
            assertTrue(BackupWriteFence.refusedEditCount.get() > refusedBefore2)

            // Interruption #2 during recovery (hard crash during listens replay).
            ListeningBackup.onRecoveryStepForTest = { step ->
                if (step == "listens") throw ListeningBackup.SimulatedProcessDeathError()
            }
            try {
                ListeningBackup.recoverIfNeeded(ctx)
                fail("Expected SimulatedProcessDeathError on recovery #2")
            } catch (_: ListeningBackup.SimulatedProcessDeathError) {
                // expected
            } finally {
                ListeningBackup.onRecoveryStepForTest = null
            }
            assertTrue(ListeningBackup.recoveryRequired.value)
            assertTrue("Journal must be retained after interrupted recovery #2", recoveryDir.exists())

            // Recovery #3 completes cleanly and idempotently!
            assertEquals(RecoveryOutcome.ROLLED_BACK, ListeningBackup.recoverIfNeeded(ctx))
            assertFalse(ListeningBackup.recoveryRequired.value)
            assertFalse(recoveryDir.exists())
            assertTrue(origHistoryBytes.contentEquals(guestHistoryFile.readBytes()))
            assertTrue(origPlaylistBytes.contentEquals(plFile.readBytes()))
            assertEquals(listOf("Original Playlist"), LocalPlaylists.list().map { it.name })
            assertEquals(listOf("Original Guest Song"), ListenHistory.allGuest().map { it.title })
            assertEquals(listOf("original query"), GuestSearchHistory(ctx).read())

            // Subsequent recovery call is a clean idempotent no-op.
            assertEquals(RecoveryOutcome.NONE, ListeningBackup.recoverIfNeeded(ctx))

            // Normal playlist edit now succeeds cleanly after recovery unlocks.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalPlaylists.create("Post Recovery Playlist")
                LocalPlaylists.drainPendingWrites()
            }
            assertTrue(LocalPlaylists.list().any { it.name == "Post Recovery Playlist" })
            assertFalse(LocalPlaylists.list().any { it.name == "Sneaky Simultaneous Edit" || it.name == "Sneaky Pending Edit" })

            // Interruption safety of BackupWriteFence.acquireRestoreFence(): interrupting while waiting
            // on activeEdits must NOT leak restoreActive = true.
            assertTrue(BackupWriteFence.tryEnterEdit())
            val waiterStarted = java.util.concurrent.CountDownLatch(1)
            val interruptedCaught = java.util.concurrent.atomic.AtomicBoolean(false)
            val waiter = Thread {
                waiterStarted.countDown()
                try {
                    BackupWriteFence.acquireRestoreFence()
                } catch (_: InterruptedException) {
                    interruptedCaught.set(true)
                }
            }
            waiter.start()
            assertTrue(waiterStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            Thread.sleep(50)
            waiter.interrupt()
            waiter.join(5_000)
            BackupWriteFence.exitEdit()
            assertTrue("Expected acquireRestoreFence waiter to be interrupted", interruptedCaught.get())
            assertTrue("Fence must remain unlocked after interrupted restore waiter", BackupWriteFence.tryEnterEdit())
            BackupWriteFence.exitEdit()
        } finally {
            ListeningBackup.onFaultPointForTest = null
            ListeningBackup.onRecoveryStepForTest = null
            ListeningBackup.usableSpaceProviderForTest = null
            recoveryDir.deleteRecursively()
            BackupWriteFence.clearRecoveryRequired()
            dir.deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug001A_guestReplacePreservesLaterSignedInPlaylistsMoodOverridesAndSpotifyAdditionsByDefault() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val filesDir = ctx.filesDir.apply { mkdirs() }
        val dir = File(ctx.cacheDir, "bug001a_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")

        try {
            ListenHistory.init(ctx)
            ListenHistory.clear()
            ListenHistory.importListens(
                listOf(sampleListen("Old Guest Song", at = 1_700_014_000_000L)),
                guest = true,
                replace = true,
            )
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                plFile.delete()
                LocalPlaylists.resetForTest(plFile)
                val initialPl = LocalPlaylists.create("Guest Original Playlist")
                LocalPlaylists.add(
                    initialPl.id,
                    LocalTrack(
                        id = 1L,
                        uri = android.net.Uri.parse("content://media/external/audio/media/10"),
                        title = "Guest Track",
                        artist = "Artist",
                        album = "Album",
                        durationMs = 180_000L,
                        artUri = android.net.Uri.EMPTY,
                    ),
                )
                // Existing unscoped legacy Spotify addition present BEFORE guest export:
                LocalPlaylists.addToSpotify(
                    "legacy_spotify_pl",
                    LocalTrack(
                        id = 2L,
                        uri = android.net.Uri.parse("content://media/external/audio/media/11"),
                        title = "Legacy Addition",
                        artist = "Artist",
                        album = "Album",
                        durationMs = 200_000L,
                        artUri = android.net.Uri.EMPTY,
                    ),
                )
                LocalPlaylists.drainPendingWrites()
            }
            GuestSavedLibrary.init(ctx)
            GuestSavedLibrary.store.importEntries(emptyList(), replace = true)
            GuestSearchHistory(ctx).replaceAllCommitted(listOf("guest original"))
            assertTrue(com.music.spotui.data.ai.MoodTagStore.importJson(ctx, """{"orig-track":["CHILL"]}""", replace = true))

            // 1. Export guest backup -> MUST split Spotify additions OUT of guest export!
            val guestSnapshot = ListeningBackup.createSnapshot(ctx, isGuest = true)
            val exportedPlaylistsParsed = LocalPlaylists.parseStrict(guestSnapshot.localPlaylistsJson)
            assertTrue("Guest export must exclude Spotify additions", exportedPlaylistsParsed.additions.isEmpty())
            val preview = ListeningBackup.inspectPayload(guestSnapshot)
            assertTrue(preview.hasSharedSections)
            assertEquals(1, preview.localPlaylistCount)
            assertEquals(0, preview.spotifyAdditionsCount)
            assertEquals(1, preview.moodTagCount)

            // 2. User later adds a signed-in device playlist, a new local Spotify addition, a newer mood
            // override on an existing track AND a new track mood override, plus a newer guest listen.
            ListenHistory.importListens(
                listOf(sampleListen("Newer Guest Song", at = 1_700_014_060_000L)),
                guest = true,
                replace = true,
            )
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalPlaylists.create("Later Signed-In Playlist")
                LocalPlaylists.addToSpotify(
                    "signed_in_sp_pl",
                    LocalTrack(
                        id = 3L,
                        uri = android.net.Uri.parse("content://media/external/audio/media/12"),
                        title = "Later Spotify Addition",
                        artist = "Artist",
                        album = "Album",
                        durationMs = 210_000L,
                        artUri = android.net.Uri.EMPTY,
                    ),
                )
                LocalPlaylists.drainPendingWrites()
            }
            com.music.spotui.data.ai.MoodTagStore.pinMood(ctx, "orig-track", com.music.spotui.data.ai.TrackMood.ENERGETIC)
            com.music.spotui.data.ai.MoodTagStore.pinMood(ctx, "later-mood-track", com.music.spotui.data.ai.TrackMood.DARK)

            // 3. Default Guest REPLACE (replaceSharedSections = false):
            // Guest-scoped history IS replaced, while shared playlists, later mood overrides, and ALL Spotify additions SURVIVE!
            ListeningBackup.restoreSnapshot(ctx, guestSnapshot, isGuest = true, mode = BackupRestoreMode.REPLACE)

            assertEquals(listOf("Old Guest Song"), ListenHistory.allGuest().map { it.title })
            val survivingPlaylists = LocalPlaylists.list().map { it.name }.toSet()
            assertTrue("Original guest playlist must be present", "Guest Original Playlist" in survivingPlaylists)
            assertTrue("Later signed-in playlist must survive default guest Replace", "Later Signed-In Playlist" in survivingPlaylists)
            assertEquals(
                listOf("Legacy Addition"),
                LocalPlaylists.additions["legacy_spotify_pl"]?.map { it.title },
            )
            assertEquals(
                listOf("Later Spotify Addition"),
                LocalPlaylists.additions["signed_in_sp_pl"]?.map { it.title },
            )
            val savedMoods = org.json.JSONObject(File(filesDir, "mood_tags.json").readText())
            assertEquals("ENERGETIC", savedMoods.getJSONArray("orig-track").getString(0))
            assertEquals("DARK", savedMoods.getJSONArray("later-mood-track").getString(0))

            // 3b. Even a legacy guest backup carrying stale Spotify additions never imports or wipes Spotify additions.
            val legacyGuestWithAdditions = guestSnapshot.copy(
                localPlaylistsJson = """
                    {
                      "version": 1,
                      "playlists": [],
                      "additions": {
                        "stale_legacy_sp_pl": [
                          {"key":"stale-add-1","uri":"content://media/external/audio/media/99","title":"Stale Guest Addition","artist":"A","album":"B","duration":120000,"art":""}
                        ]
                      }
                    }
                """.trimIndent(),
            )
            ListeningBackup.restoreSnapshot(ctx, legacyGuestWithAdditions, isGuest = true, mode = BackupRestoreMode.REPLACE)
            assertFalse("Guest restore must not import stale Spotify additions", LocalPlaylists.additions.containsKey("stale_legacy_sp_pl"))
            assertEquals(listOf("Legacy Addition"), LocalPlaylists.additions["legacy_spotify_pl"]?.map { it.title })
            assertEquals(listOf("Later Spotify Addition"), LocalPlaylists.additions["signed_in_sp_pl"]?.map { it.title })

            // 4. With explicit consent (replaceSharedSections = true) on REPLACE:
            // Shared playlists & moods are replaced, while Spotify additions STILL survive untouched!
            ListeningBackup.restoreSnapshot(
                ctx,
                guestSnapshot,
                isGuest = true,
                mode = BackupRestoreMode.REPLACE,
                replaceSharedSections = true,
            )
            assertEquals(listOf("Guest Original Playlist"), LocalPlaylists.list().map { it.name })
            val replacedMoods = org.json.JSONObject(File(filesDir, "mood_tags.json").readText())
            assertEquals("CHILL", replacedMoods.getJSONArray("orig-track").getString(0))
            assertFalse(replacedMoods.has("later-mood-track"))
            assertEquals(
                listOf("Legacy Addition"),
                LocalPlaylists.additions["legacy_spotify_pl"]?.map { it.title },
            )
            assertEquals(
                listOf("Later Spotify Addition"),
                LocalPlaylists.additions["signed_in_sp_pl"]?.map { it.title },
            )
        } finally {
            dir.deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug001B_mergingPlaylistWithTwoIntentionalSameUriOccurrencesTwicePreservesBothAndAddsNone() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "bug001b_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")

        try {
            ListenHistory.init(ctx)
            ListenHistory.clear()
            GuestSavedLibrary.init(ctx)
            GuestSavedLibrary.store.importEntries(emptyList(), replace = true)
            GuestSearchHistory(ctx).replaceAllCommitted(emptyList())

            val twoOccurrencesJson = """
                {
                  "version": 1,
                  "playlists": [
                    {
                      "id": "pl-repeat-uri",
                      "name": "Intentional Repeats",
                      "created": 1700015000000,
                      "items": [
                        {"key":"occ-1","uri":"content://media/external/audio/media/77","title":"Reprise","artist":"Artist","album":"Album","duration":180000,"art":""},
                        {"key":"occ-2","uri":"content://media/external/audio/media/77","title":"Reprise","artist":"Artist","album":"Album","duration":180000,"art":""}
                      ]
                    }
                  ],
                  "additions": {}
                }
            """.trimIndent()

            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                plFile.delete()
                LocalPlaylists.resetForTest(plFile)
                LocalPlaylists.importJson(twoOccurrencesJson, replace = true)
                LocalPlaylists.drainPendingWrites()
            }
            assertEquals(listOf("occ-1", "occ-2"), LocalPlaylists.playlists["pl-repeat-uri"]?.items?.map { it.key })

            val payload = BackupPayload(
                isGuestScope = true,
                guestListens = emptyList(),
                localPlaylistsJson = twoOccurrencesJson,
                guestSavedJson = "[]",
                guestSearches = emptyList(),
            )

            // Merge TWICE (first via MERGE, second via default REPLACE with replaceSharedSections = false):
            ListeningBackup.restoreSnapshot(ctx, payload, isGuest = true, mode = BackupRestoreMode.MERGE)
            assertEquals(listOf("occ-1", "occ-2"), LocalPlaylists.playlists["pl-repeat-uri"]?.items?.map { it.key })

            ListeningBackup.restoreSnapshot(ctx, payload, isGuest = true, mode = BackupRestoreMode.REPLACE)
            assertEquals(listOf("occ-1", "occ-2"), LocalPlaylists.playlists["pl-repeat-uri"]?.items?.map { it.key })

            // Merging a backup with a genuinely new 3rd occurrence key of the same URI appends only occ-3.
            val thirdOccurrenceJson = """
                {
                  "version": 1,
                  "playlists": [
                    {
                      "id": "pl-repeat-uri",
                      "name": "Intentional Repeats",
                      "created": 1700015000000,
                      "items": [
                        {"key":"occ-1","uri":"content://media/external/audio/media/77","title":"Reprise","artist":"Artist","album":"Album","duration":180000,"art":""},
                        {"key":"occ-3","uri":"content://media/external/audio/media/77","title":"Reprise","artist":"Artist","album":"Album","duration":180000,"art":""}
                      ]
                    }
                  ],
                  "additions": {}
                }
            """.trimIndent()
            ListeningBackup.restoreSnapshot(
                ctx,
                payload.copy(localPlaylistsJson = thirdOccurrenceJson),
                isGuest = true,
                mode = BackupRestoreMode.MERGE,
            )
            assertEquals(listOf("occ-1", "occ-2", "occ-3"), LocalPlaylists.playlists["pl-repeat-uri"]?.items?.map { it.key })

            // Preview from encrypted URI reports shared counts without mutating stores,
            // and signed-in Replace preserves unscoped legacy additions while merging incoming additions by key.
            val archiveFile = File(dir, "preview.distortion-backup")
            val signedInOwner = com.music.spotui.data.offline.OfflineAccounts.keyOf("user-bug001")
            com.music.spotui.data.api.ProfileCache.setIdForTest("user-bug001")
            assertTrue(ListenHistory.claim(signedInOwner))
            ListenHistory.importListens(
                listOf(sampleListen("Signed-In Song", at = 1_700_016_000_000L)),
                guest = false,
                replace = true,
                expectedOwnerKey = signedInOwner,
            )
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalPlaylists.addToSpotify(
                    "unscoped_legacy_sp",
                    LocalTrack(
                        id = 51L,
                        uri = android.net.Uri.parse("content://media/external/audio/media/51"),
                        title = "Unscoped Legacy Track",
                        artist = "Artist",
                        album = "Album",
                        durationMs = 150_000L,
                        artUri = android.net.Uri.EMPTY,
                    ),
                )
                LocalPlaylists.drainPendingWrites()
            }
            val signedInSnap = ListeningBackup.createSnapshot(ctx, isGuest = false)
            archiveFile.writeBytes(ListeningBackup.encrypt(signedInSnap, "bug001-passphrase", iterations = 10_000))
            val uriPreview = ListeningBackup.previewFromUri(ctx, android.net.Uri.fromFile(archiveFile), "bug001-passphrase")
            assertFalse(uriPreview.isGuestScope)
            assertTrue(uriPreview.hasSharedSections)
            assertEquals(1, uriPreview.localPlaylistCount)
            assertEquals(1, uriPreview.spotifyAdditionsCount)

            // Add another unscoped legacy addition AFTER export, then run signed-in REPLACE with replaceSharedSections=true:
            // unscoped legacy additions must remain preserved (merged by occurrence key, never wiped).
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalPlaylists.addToSpotify(
                    "later_unscoped_sp",
                    LocalTrack(
                        id = 52L,
                        uri = android.net.Uri.parse("content://media/external/audio/media/52"),
                        title = "Later Unscoped Track",
                        artist = "Artist",
                        album = "Album",
                        durationMs = 160_000L,
                        artUri = android.net.Uri.EMPTY,
                    ),
                )
                LocalPlaylists.drainPendingWrites()
            }
            ListeningBackup.restoreFromUri(
                ctx,
                android.net.Uri.fromFile(archiveFile),
                "bug001-passphrase",
                isGuest = false,
                mode = BackupRestoreMode.REPLACE,
                replaceSharedSections = true,
            )
            assertEquals(listOf("Unscoped Legacy Track"), LocalPlaylists.additions["unscoped_legacy_sp"]?.map { it.title })
            assertEquals(listOf("Later Unscoped Track"), LocalPlaylists.additions["later_unscoped_sp"]?.map { it.title })
        } finally {
            com.music.spotui.data.api.ProfileCache.setIdForTest(null)
            dir.deleteRecursively()
            ListenHistory.clear()
        }
    }

    @Test
    fun bug014A_unsupportedVersionAndPartialSchemaRefuseSaveWithoutPhantomIdOrFileLoss() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "bug014a_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")
        val savedFile = File(dir, "guest_saved_library.json")
        val prefs = ctx.getSharedPreferences("bug014a_saved_${System.nanoTime()}", Context.MODE_PRIVATE)
        val mixTracks = listOf(
            com.music.spotui.data.ai.DailyMixTrack(
                key = "spotify:track:1234567890123456789012",
                title = "Future Guard Song",
                artist = "Artist",
                artists = listOf("Artist"),
                album = "Album",
                coverUri = "",
                spotifyTrackId = "1234567890123456789012",
                source = ListenHistory.Source.SPOTIFY,
                playCount = 3,
                score = 5.0,
            ),
        )

        try {
            // 1. Exact BUG-014 repro: version 999 on disk -> save mix -> no phantom ID, no file loss after restart.
            val v999Json = """{"version":999,"playlists":[{"id":"future-1","name":"Future Schema","created":1,"items":[]}],"additions":{}}"""
            plFile.writeText(v999Json)
            LocalPlaylists.resetForTest(plFile)

            val mixId = com.music.spotui.data.ai.LocalMixPlayback.saveAsLocalPlaylist(ctx, "Should Fail Mix", mixTracks)
            org.junit.Assert.assertNull("saveAsLocalPlaylist must return null (no phantom ID) on version 999 schema", mixId)
            val directRes = LocalPlaylists.createWithItems("Should Fail Direct", listOf(sampleTrack(1L, "One")))
            assertTrue("createWithItems must return failure on version 999 schema", directRes.isFailure)
            assertTrue("LocalPlaylists must report readFailed on version 999", LocalPlaylists.isReadFailed())
            assertTrue("No phantom playlist may appear in memory", LocalPlaylists.list().isEmpty())
            try {
                LocalPlaylists.exportJson()
                fail("exportJson must refuse exporting empty state after version 999 read failure")
            } catch (_: IOException) {
                // expected
            }

            // Simulate restart: version 999 bytes on disk must be byte-for-byte untouched.
            assertEquals(v999Json, plFile.readText())
            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.awaitLoaded()
            assertTrue(LocalPlaylists.isReadFailed())
            assertEquals(v999Json, plFile.readText())

            // 2. Partially invalid schema (1 valid playlist + 1 item missing required 'uri') refused without partial load.
            val partialInvalidJson = """
                {
                  "version": 1,
                  "playlists": [
                    {"id":"good-1","name":"Valid One","created":10,"items":[]},
                    {"id":"bad-2","name":"Partial Bad","created":20,"items":[{"key":"k1","title":"Missing URI"}]}
                  ],
                  "additions": {}
                }
            """.trimIndent()
            plFile.writeText(partialInvalidJson)
            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.awaitLoaded()
            assertTrue("Partially invalid local playlists schema must fail load", LocalPlaylists.isReadFailed())
            assertTrue("No partial playlists may be published to live maps", LocalPlaylists.list().isEmpty())
            assertTrue(LocalPlaylists.createWithItems("Blocked", listOf(sampleTrack(2L, "Two"))).isFailure)
            assertEquals(partialInvalidJson, plFile.readText())

            // 3. GuestSavedLibraryStore (both file-backed and SharedPreferences-backed) refuses partially invalid schema.
            val validEntry = CatalogueEntry("spotify:track:1234567890123456789012", "Good Track", "Artist", "", CatalogueKind.TRACK)
            val partialInvalidSaved = """
                [
                  {"uri":"spotify:track:1234567890123456789012","title":"Good Track","subtitle":"Artist","image":"","kind":"TRACK"},
                  {"uri":"spotify:podcast:1234567890123456789013","title":"Future Kind","subtitle":"Host","image":"","kind":"PODCAST"}
                ]
            """.trimIndent()
            savedFile.writeText(partialInvalidSaved)
            val fileSavedStore = GuestSavedLibraryStore(savedFile, null)
            fileSavedStore.load()
            assertTrue("File-backed GuestSavedLibraryStore must refuse partially invalid schema", fileSavedStore.isReadFailed())
            assertFalse("setSaved must return false instead of overwriting partially invalid file", fileSavedStore.setSaved(validEntry, true))
            assertEquals(partialInvalidSaved, savedFile.readText())

            prefs.edit().putString("entries", partialInvalidSaved).commit()
            val prefsSavedStore = GuestSavedLibraryStore(prefs)
            prefsSavedStore.load()
            assertTrue("SharedPreferences-backed GuestSavedLibraryStore must refuse partially invalid schema", prefsSavedStore.isReadFailed())
            assertFalse("setSaved must return false instead of overwriting partially invalid prefs", prefsSavedStore.setSaved(validEntry, true))
            assertEquals(partialInvalidSaved, prefs.getString("entries", null))

            // Legacy-prefs migration path (non-existent file + corrupt/partial prefs) must fail without migrating or clearing prefs.
            val migrationTarget = File(dir, "guest_saved_migration_target.json")
            assertFalse(migrationTarget.exists())
            val migrationStore = GuestSavedLibraryStore(migrationTarget, prefs)
            migrationStore.load()
            assertTrue("Legacy migration with partially invalid prefs must set readFailed", migrationStore.isReadFailed())
            assertFalse("Failed legacy migration must not create target file", migrationTarget.exists())
            assertEquals("Failed legacy migration must preserve legacy prefs intact", partialInvalidSaved, prefs.getString("entries", null))

            // 4. Clean save commits in ONE serialized write off the main thread and survives restart.
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            var writeCount = 0
            var wroteOnMainThread = false
            LocalPlaylists.diskWriterForTest = { target, content ->
                writeCount++
                if (com.music.spotui.data.AppHttp.isMainThread()) wroteOnMainThread = true
                com.music.spotui.data.writeTextSafely(target, content)
            }
            val committedId = com.music.spotui.data.ai.LocalMixPlayback.saveAsLocalPlaylist(ctx, "Committed Mix", mixTracks)
            org.junit.Assert.assertNotNull("Valid mix save must return committed playlist ID", committedId)
            assertEquals("createWithItems must persist playlist + items in a single write", 1, writeCount)
            assertFalse("Disk write must never execute on main thread", wroteOnMainThread)
            assertEquals("Committed Mix", LocalPlaylists.playlists[committedId]?.name)
            assertEquals(1, LocalPlaylists.playlists[committedId]?.items?.size)

            // Main-thread legacy create() preserves immediate SnapshotStateMap visibility for UI navigation.
            LocalPlaylists.diskWriterForTest = null
            val immediatePl = LocalPlaylists.create("Immediate UI Playlist")
            assertEquals("Immediate UI Playlist", LocalPlaylists.playlists[immediatePl.id]?.name)
            LocalPlaylists.drainPendingWrites()

            // Restart and verify committed playlists + items survive on disk.
            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.awaitLoaded()
            assertEquals("Committed Mix", LocalPlaylists.playlists[committedId]?.name)
            assertEquals(1, LocalPlaylists.playlists[committedId]?.items?.size)
            assertEquals("Immediate UI Playlist", LocalPlaylists.playlists[immediatePl.id]?.name)
        } finally {
            LocalPlaylists.diskWriterForTest = null
            LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = null
            prefs.edit().clear().commit()
            dir.deleteRecursively()
        }
    }

    @Test
    fun bug014B_diskFullAfterSnapshotWithNewerRenamePreservesRenameOrFailsExplicitlyWithoutStaleRollback() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "bug014b_${System.nanoTime()}").apply { mkdirs() }
        val plFile = File(dir, "local_playlists.json")

        try {
            plFile.delete()
            LocalPlaylists.resetForTest(plFile)
            val basePlaylist = LocalPlaylists.createWithItems("Original", listOf(sampleTrack(1L, "Base"))).getOrThrow()
            assertEquals("Original", LocalPlaylists.playlists[basePlaylist.id]?.name)

            // Subcase 1: Disk fills after snapshot of Doomed Mix; newer renameDurable succeeds ->
            // Renamed Winner survives in memory & on disk without stale rollback, Doomed Mix fails cleanly.
            var hookFired = false
            var renameResult1: Result<LocalPlaylist>? = null
            LocalPlaylists.diskWriterForTest = { target, content ->
                if (content.contains("Doomed Mix")) {
                    throw IOException("ENOSPC: simulated disk full for mix write")
                }
                com.music.spotui.data.writeTextSafely(target, content)
            }
            LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = { _ ->
                if (!hookFired) {
                    hookFired = true
                    // Clear hook before submitting newer rename to avoid recursion.
                    LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = null
                    val t = Thread {
                        renameResult1 = runBlocking { LocalPlaylists.renameDurable(basePlaylist.id, "Renamed Winner") }
                    }
                    t.start()
                    t.join(5_000)
                }
            }

            val doomedRes = LocalPlaylists.createWithItems("Doomed Mix", listOf(sampleTrack(2L, "Two")))
            assertTrue("Hook must have fired after snapshot", hookFired)
            assertTrue("Doomed mix write must return explicit failure", doomedRes.isFailure)
            assertTrue("Newer rename must succeed", renameResult1?.isSuccess == true)
            assertEquals("Renamed Winner", LocalPlaylists.playlists[basePlaylist.id]?.name)
            assertFalse("Doomed Mix must not appear in memory", LocalPlaylists.list().any { it.name == "Doomed Mix" })

            // Restart confirms Renamed Winner persisted and no stale rollback occurred.
            LocalPlaylists.diskWriterForTest = null
            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.awaitLoaded()
            assertEquals(listOf("Renamed Winner"), LocalPlaylists.list().map { it.name })

            // Subcase 2: Disk stays completely full after snapshot for BOTH Doomed Mix 2 and newer rename ->
            // Both return explicit failure, live state stays "Renamed Winner" matching disk (no stale rollback).
            val committedBytesBeforeFull = plFile.readBytes()
            var hook2Fired = false
            var renameResult2: Result<LocalPlaylist>? = null
            LocalPlaylists.diskWriterForTest = { _, _ ->
                throw IOException("ENOSPC: disk completely full")
            }
            LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = { _ ->
                if (!hook2Fired) {
                    hook2Fired = true
                    LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = null
                    val t = Thread {
                        renameResult2 = runBlocking { LocalPlaylists.renameDurable(basePlaylist.id, "Blocked Rename") }
                    }
                    t.start()
                    t.join(5_000)
                }
            }
            val doomedRes2 = LocalPlaylists.createWithItems("Doomed Mix 2", listOf(sampleTrack(3L, "Three")))
            assertTrue(hook2Fired)
            assertTrue("Failed mix save must return explicit failure", doomedRes2.isFailure)
            assertTrue("Failed rename on full disk must return explicit failure", renameResult2?.isFailure == true)
            assertEquals("Live state must match last committed disk state", "Renamed Winner", LocalPlaylists.playlists[basePlaylist.id]?.name)
            assertTrue("Disk file must be untouched", committedBytesBeforeFull.contentEquals(plFile.readBytes()))

            // Subcase 3: Disk succeeds for BOTH concurrent rename and mix save -> generation check retries
            // cleanly on latest state so BOTH Coexisting Rename AND Coexisting Mix survive!
            LocalPlaylists.diskWriterForTest = null
            var hook3Fired = false
            var renameResult3: Result<LocalPlaylist>? = null
            LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = { _ ->
                if (!hook3Fired) {
                    hook3Fired = true
                    LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = null
                    val t = Thread {
                        renameResult3 = runBlocking { LocalPlaylists.renameDurable(basePlaylist.id, "Coexisting Rename") }
                    }
                    t.start()
                    t.join(5_000)
                }
            }
            val coexistingRes = LocalPlaylists.createWithItems("Coexisting Mix", listOf(sampleTrack(4L, "Four")))
            assertTrue(hook3Fired)
            assertTrue("Concurrent rename must succeed", renameResult3?.isSuccess == true)
            assertTrue("Generation-checked retry must commit mix without overwriting rename", coexistingRes.isSuccess)
            assertEquals("Coexisting Rename", LocalPlaylists.playlists[basePlaylist.id]?.name)
            assertEquals("Coexisting Mix", LocalPlaylists.playlists[coexistingRes.getOrThrow().id]?.name)

            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.awaitLoaded()
            assertEquals(setOf("Coexisting Rename", "Coexisting Mix"), LocalPlaylists.list().map { it.name }.toSet())

            // Subcase 4: Two concurrent durable commits snapshot the SAME baseGen before either writes to disk.
            // First winner writes & publishes atomically under diskLock -> lock; second's stale persist is
            // rejected BEFORE writing to disk, retries on latest state, and hits ENOSPC -> zero divergence
            // between disk and in-memory state, and winner's Result.success matches disk!
            val bothSnapshotted = java.util.concurrent.CountDownLatch(2)
            val releaseSubmit = java.util.concurrent.CountDownLatch(1)
            val snapCalls = java.util.concurrent.atomic.AtomicInteger(0)
            LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = { _ ->
                if (snapCalls.incrementAndGet() <= 2) {
                    bothSnapshotted.countDown()
                    releaseSubmit.await(5, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
            LocalPlaylists.diskWriterForTest = { target, content ->
                // Let "Overlap Winner" succeed; fail "Overlap Loser" with ENOSPC once it retries on top of winner.
                if (content.contains("Overlap Loser") && content.contains("Overlap Winner")) {
                    throw IOException("ENOSPC on loser retry")
                }
                com.music.spotui.data.writeTextSafely(target, content)
            }
            var winnerRes: Result<LocalPlaylist>? = null
            var loserRes: Result<LocalPlaylist>? = null
            val tWinner = Thread {
                winnerRes = runBlocking { LocalPlaylists.createWithItems("Overlap Winner", listOf(sampleTrack(5L, "Five"))) }
            }
            val tLoser = Thread {
                loserRes = runBlocking { LocalPlaylists.renameDurable(basePlaylist.id, "Overlap Loser") }
            }
            tWinner.start()
            tLoser.start()
            assertTrue("Both concurrent commits must snapshot the same baseGen", bothSnapshotted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            releaseSubmit.countDown()
            tWinner.join(5_000)
            tLoser.join(5_000)
            LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = null
            LocalPlaylists.diskWriterForTest = null

            // Exactly whichever thread committed first MUST match disk identically, and whichever hit ENOSPC
            // must NOT diverge disk vs memory!
            val inMemoryNames = LocalPlaylists.list().map { it.name }.toSet()
            LocalPlaylists.resetForTest(plFile)
            LocalPlaylists.awaitLoaded()
            val onDiskNames = LocalPlaylists.list().map { it.name }.toSet()
            assertEquals("In-memory state and disk state must NEVER diverge after overlapping commits", onDiskNames, inMemoryNames)
            assertTrue(
                "Exactly one overlapping writer must commit while the losing retry hits ENOSPC",
                (winnerRes?.isSuccess == true) xor (loserRes?.isSuccess == true),
            )
            if (winnerRes?.isSuccess == true) {
                assertTrue("Result.success for Overlap Winner must be present on disk", "Overlap Winner" in onDiskNames)
                assertFalse("Failed Overlap Loser must not exist on disk", "Overlap Loser" in onDiskNames)
            } else {
                assertTrue("Result.success for Overlap Loser must be present on disk", "Overlap Loser" in onDiskNames)
                assertFalse("Failed Overlap Winner must not exist on disk", "Overlap Winner" in onDiskNames)
            }
        } finally {
            LocalPlaylists.diskWriterForTest = null
            LocalPlaylists.onAfterSnapshotBeforeDiskWriteForTest = null
            dir.deleteRecursively()
        }
    }
}
