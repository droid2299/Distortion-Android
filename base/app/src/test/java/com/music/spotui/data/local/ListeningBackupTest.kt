package com.music.spotui.data.local

import android.content.Context
import com.music.spotui.data.ai.MoodTagStore
import com.music.spotui.data.ai.TrackMood
import org.json.JSONObject
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListeningBackupTest {

    @Test
    fun mismatchedScopeDoesNotReplaceOrMergeExistingHistory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        ListenHistory.clear()
        check(ListenHistory.claim("test-account"))
        val listen = ListenHistory.Listen(123, "scope-test", "Keep me", "Artist", "", "", 60_000, ListenHistory.Source.SPOTIFY)
        ListenHistory.record(listen)
        try {
            for (mode in listOf(BackupRestoreMode.REPLACE, BackupRestoreMode.MERGE)) {
                try {
                    ListeningBackup.restoreSnapshot(context, BackupPayload(isGuestScope = true), isGuest = false, mode = mode)
                    fail("Expected a scope mismatch for mode=$mode")
                } catch (e: BackupException) {
                    assertEquals(BackupErrorCode.SCOPE_MISMATCH, e.code)
                }
            }
            assertEquals(listOf("Keep me"), ListenHistory.all().map { it.title })
        } finally {
            ListenHistory.clear()
        }
    }

    @Test
    fun accountBackupDoesNotClearOrMergeGuestHistory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        val guest = ListenHistory.Listen(456, "guest-keep", "Guest track", "Artist", "", "", 60_000, ListenHistory.Source.LOCAL)
        ListenHistory.importListens(listOf(guest), guest = true, replace = true)
        for (mode in listOf(BackupRestoreMode.REPLACE, BackupRestoreMode.MERGE)) {
            try {
                ListeningBackup.restoreSnapshot(context, BackupPayload(isGuestScope = false), isGuest = true, mode = mode)
                fail("Expected a scope mismatch for mode=$mode")
            } catch (e: BackupException) {
                assertEquals(BackupErrorCode.SCOPE_MISMATCH, e.code)
            }
        }
        assertEquals(listOf("Guest track"), ListenHistory.allGuest().map { it.title })
    }

    @Test
    fun restoredMoodTagsUpdateInMemoryCacheAndSurviveLaterPinning() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        ListenHistory.clear()
        val ownerKey = com.music.spotui.data.offline.OfflineAccounts.keyOf("acct-mood")
        com.music.spotui.data.api.ProfileCache.setIdForTest("acct-mood")
        ListenHistory.claim(ownerKey)
        val restoredListen = ListenHistory.Listen(789, "restored", "Restored Song", "Artist", "", "", 60_000, ListenHistory.Source.SPOTIFY)
        ListenHistory.record(restoredListen)
        try {
            MoodTagStore.pinMood(context, "before-restore", TrackMood.DARK)
            MoodTagStore.pinMood(context, "restored", TrackMood.DARK)
            val payload = BackupPayload(
                isGuestScope = false,
                accountOwnerHash = ListeningBackup.hashAccountOwner(ownerKey),
                accountListens = listOf(ListenHistory.serialize(restoredListen)),
                moodTagsJson = """{"restored":["CHILL"]}""",
            )
            ListeningBackup.restoreSnapshot(
                context,
                payload,
                isGuest = false,
                mode = BackupRestoreMode.REPLACE,
                replaceSharedSections = true,
            )
            // Verify live in-memory MoodTagStore cache reflects restored CHILL immediately before any further edit.
            val tagged = MoodTagStore.loadTaggedLibrary(context, isGuest = false)
            assertEquals(listOf(TrackMood.CHILL), tagged.first { it.key == "restored" }.moods)
            // Subsequent pin must not clobber the restored cache.
            MoodTagStore.pinMood(context, "after-restore", TrackMood.HAPPY)
            val saved = JSONObject(context.filesDir.resolve("mood_tags.json").readText())
            assertEquals("CHILL", saved.getJSONArray("restored").getString(0))
            assertEquals("HAPPY", saved.getJSONArray("after-restore").getString(0))
            assertTrue(!saved.has("before-restore"))
        } finally {
            com.music.spotui.data.api.ProfileCache.setIdForTest(null)
            ListenHistory.clear()
        }
    }

    @Test
    fun encryptAndDecryptRoundTripPreservesPayload() {
        val original = BackupPayload(
            exportedAtMs = 1_735_000_000_000L,
            isGuestScope = true,
            accountListens = listOf("""{"at":1000,"key":"k1","title":"Song A","artist":"Artist A","ms":60000,"src":"SPOTIFY"}"""),
            guestListens = listOf("""{"at":2000,"key":"k2","title":"Song B","artist":"Artist B","ms":90000,"src":"LOCAL"}"""),
            localPlaylistsJson = """{"version":1,"playlists":[],"additions":{}}""",
            guestSavedJson = "[]",
            guestSearches = listOf("ambient", "radiohead"),
            moodTagsJson = """{"k2":["CHILL"]}""",
        )

        val encrypted = ListeningBackup.encrypt(original, "correct horse battery", iterations = 10_000)
        val decrypted = ListeningBackup.decrypt(encrypted, "correct horse battery")

        assertEquals(original, decrypted)
    }

    @Test
    fun wrongPassphraseThrowsWrongPassphraseCode() {
        val payload = BackupPayload(exportedAtMs = 1234L, guestSearches = listOf("jazz"))
        val encrypted = ListeningBackup.encrypt(payload, "secret-pass-1", iterations = 10_000)
        try {
            ListeningBackup.decrypt(encrypted, "wrong-pass-2")
            fail("Expected BackupException for wrong passphrase")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.WRONG_PASSPHRASE_OR_CORRUPTED, e.code)
        }
    }

    @Test
    fun tamperedHeaderOrCiphertextFailsGcmAuthentication() {
        val payload = BackupPayload(exportedAtMs = 5678L, guestSearches = listOf("synth"))
        val encrypted = ListeningBackup.encrypt(payload, "my-strong-passphrase", iterations = 10_000)

        // Flip a byte in the authenticated salt/IV header (AAD).
        val tamperedHeader = encrypted.copyOf()
        tamperedHeader[12] = (tamperedHeader[12].toInt() xor 0xFF).toByte()
        try {
            ListeningBackup.decrypt(tamperedHeader, "my-strong-passphrase")
            fail("Expected GCM AAD failure on tampered header")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.WRONG_PASSPHRASE_OR_CORRUPTED, e.code)
        }

        // Flip a byte in the ciphertext.
        val tamperedBody = encrypted.copyOf()
        tamperedBody[tamperedBody.lastIndex] = (tamperedBody[tamperedBody.lastIndex].toInt() xor 0x01).toByte()
        try {
            ListeningBackup.decrypt(tamperedBody, "my-strong-passphrase")
            fail("Expected GCM tag failure on tampered ciphertext")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.WRONG_PASSPHRASE_OR_CORRUPTED, e.code)
        }
    }

    @Test
    fun rejectsShortPassphraseAndInvalidMagic() {
        try {
            ListeningBackup.encrypt(BackupPayload(), "short")
            fail("Expected PASSPHRASE_TOO_SHORT")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.PASSPHRASE_TOO_SHORT, e.code)
        }

        try {
            ListeningBackup.decrypt("NOT_A_BACKUP_FILE_WITH_ENOUGH_BYTES_TO_PASS_LENGTH_CHECK_1234567890".toByteArray(), "valid-pass")
            fail("Expected INVALID_FORMAT")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.INVALID_FORMAT, e.code)
        }
    }

    @Test
    fun restoreKeepsSignedInAndGuestHistoriesIsolatedAndDeduplicatesOnMerge() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        ListenHistory.clear()

        val accountListen = ListenHistory.Listen(
            atMs = 1_700_000_000_000L,
            key = "acc:1",
            title = "Account Song",
            artist = "Account Artist",
            album = "Album",
            cover = "",
            playedMs = 90_000L,
            source = ListenHistory.Source.SPOTIFY,
            spotifyTrackId = "trackAcc1",
        )
        val guestListen = ListenHistory.Listen(
            atMs = 1_700_000_050_000L,
            key = "guest:1",
            title = "Guest Song",
            artist = "Guest Artist",
            album = "Album",
            cover = "",
            playedMs = 95_000L,
            source = ListenHistory.Source.LOCAL,
        )

        val payload = BackupPayload(
            isGuestScope = true,
            accountListens = listOf(ListenHistory.serialize(accountListen)),
            guestListens = listOf(ListenHistory.serialize(guestListen)),
            guestSearches = listOf("lofi beats"),
        )

        // Restore in Guest mode: must populate guest history & searches, never account history.
        val first = ListeningBackup.restoreSnapshot(context, payload, isGuest = true, mode = BackupRestoreMode.REPLACE)
        assertEquals(1, first.listensInStore)
        assertEquals(0, ListenHistory.all().size)
        assertEquals(listOf("Guest Song"), ListenHistory.allGuest().map { it.title })

        // Merging the exact same payload a second time must not duplicate listens.
        val merged = ListeningBackup.restoreSnapshot(context, payload, isGuest = true, mode = BackupRestoreMode.MERGE)
        assertEquals(1, merged.listensInStore)
        assertNotEquals(0, merged.searchesInStore)
        assertTrue(GuestSearchHistory(context).read().contains("lofi beats"))
    }
}
