package com.music.spotui.data.local

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class CleanupRevalidationDeviceTest {
    @Test
    fun neverPlayedDownloadAfterClockRollback() {
        val added = 1700000000000L
        val boundary = added + LibraryHygieneEngine.STALE_WINDOW_MS
        assertEquals(null, LibraryHygieneEngine.staleIdleMs(boundary - 1, added, null))
        assertEquals(boundary - added, LibraryHygieneEngine.staleIdleMs(boundary, added, null))
    }

    @Test
    fun removingOriginalBetweenScanAndCommitProtectsRemainingCopy() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        check(context.packageName.endsWith(".automixlab") || context.packageName.endsWith(".dev"))
        LocalPlaylists.init(context)
        LocalPlaylists.awaitLoaded()
        val original = requireNotNull(LocalPlaylists.backingFile())
        val file = File(context.cacheDir, "duplicate-${System.nanoTime()}.json")
        try {
            LocalPlaylists.resetForTest(file)
            val track = LocalTrack(1L, Uri.parse("file:///example.flac"), "Test", "Artist", "", 2000, Uri.EMPTY)
            val playlist = LocalPlaylists.createWithItems("VM", listOf(track, track)).getOrThrow()
            val selected = LibraryHygieneEngine.audit(
                listOf(playlist), emptyList(), emptyList(), emptyList(), isGuest = true,
            ).duplicatePlaylistTracks.single()
            LocalPlaylists.remove(playlist.id, playlist.items.first().key)
            val outcome = LibraryHygieneEngine.cleanDuplicatePlaylistEntries(listOf(selected))
            assertEquals(0, outcome.committed)
            assertEquals(1, outcome.skipped)
            LocalPlaylists.reloadAfterRecovery(file)
            assertEquals(selected.itemKey, LocalPlaylists.list().single().items.single().key)
        } finally {
            LocalPlaylists.reloadAfterRecovery(original)
            file.delete()
        }
        Unit
    }
}
