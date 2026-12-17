package com.music.spotui.data.local

import android.content.Context
import com.music.spotui.data.offline.OfflineAccounts
import com.music.spotui.data.api.ProfileCache
import androidx.test.core.app.ApplicationProvider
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
class RecoveryOwnerTest {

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
    fun interruptedRestoreBlocksTransitionsAndRefusesForeignReplay() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(ctx)
        val a = OfflineAccounts.keyOf("user-a")
        val b = OfflineAccounts.keyOf("user-b")
        ProfileCache.setIdForTest("user-a")
        try {
            assertTrue(ListenHistory.claim(a))
            ListenHistory.record(sampleListen("A"))
            ListeningBackup.onFaultPointForTest = {
                if (it == ListeningBackup.RestoreFaultPoint.AFTER_LISTENS_WRITE) {
                    throw ListeningBackup.SimulatedProcessDeathError()
                }
            }
            try {
                val payload = BackupPayload(accountOwnerHash = ListeningBackup.hashAccountOwner(a))
                ListeningBackup.restoreSnapshot(ctx, payload, false, BackupRestoreMode.REPLACE)
                fail("Expected interruption")
            } catch (_: ListeningBackup.SimulatedProcessDeathError) {
                // Keep PREPARED on disk.
            }
            ListeningBackup.onRecoveryStepForTest = { throw IOException("disk unavailable") }
            assertEquals(RecoveryOutcome.FAILED_RETAINED, ListeningBackup.recoverIfNeeded(ctx))
            ListeningBackup.onRecoveryStepForTest = null
            ProfileCache.setIdForTest("user-b")
            ListenHistory.park(a)
            assertFalse(ListenHistory.claim(b))
            assertEquals(a, ListenHistory.currentOwnerKey())

            val stamp = File(ctx.filesDir, "listen_history.owner")
            stamp.writeText(b)
            assertEquals(RecoveryOutcome.FAILED_RETAINED, ListeningBackup.recoverIfNeeded(ctx))
            assertTrue(File(ctx.filesDir, "listen_history.jsonl").readText().isEmpty())
            stamp.writeText(a)
            assertFalse(ListeningBackup.recoverIfNeeded(ctx) == RecoveryOutcome.FAILED_RETAINED)
            assertTrue(ListenHistory.claim(b))
            assertTrue(ListenHistory.all().isEmpty())
            assertTrue(ListenHistory.claim(a))
            assertEquals(listOf("A"), ListenHistory.all().map { it.title })
        } finally {
            ListeningBackup.onFaultPointForTest = null
            ListeningBackup.onRecoveryStepForTest = null
            ProfileCache.setIdForTest(null)
            BackupWriteFence.clearRecoveryRequired()
        }
    }

    @Test
    fun failedJournalRetirementPreservesEvidenceAndBlocksFurtherWrites() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val journal = File(ctx.filesDir, "backup_recovery/journal.json")
        ListeningBackup.onRecoveryStepForTest = { if (it == "retire_journal") throw IOException("busy") }
        try {
            ListeningBackup.restoreSnapshot(ctx, BackupPayload(isGuestScope = true), true, BackupRestoreMode.REPLACE)
            fail("Expected blocked cleanup")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.IO_ERROR, e.code)
            assertTrue(journal.isFile)
            assertTrue(BackupWriteFence.isRecoveryRequired())
            assertFalse(BackupWriteFence.tryEnterEdit())
        } finally {
            ListeningBackup.onRecoveryStepForTest = null
        }
        assertEquals(RecoveryOutcome.COMMITTED_CLEANED, ListeningBackup.recoverIfNeeded(ctx))
        assertFalse(journal.exists())
        assertFalse(BackupWriteFence.isRecoveryRequired())
    }

    @Test
    fun unknownRecoveryScopeCannotClearOwner() {
        ListenHistory.init(ApplicationProvider.getApplicationContext<Context>())
        assertTrue(ListenHistory.claim("A"))
        BackupWriteFence.markRecoveryRequired(null)
        try {
            ListenHistory.clearForAccount("A")
            assertFalse(ListenHistory.claim("B"))
            assertEquals("A", ListenHistory.currentOwnerKey())
        } finally {
            BackupWriteFence.clearRecoveryRequired()
        }
    }
}
