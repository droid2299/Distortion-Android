package com.music.spotui.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class ListenHistoryCompactionTest {
    private fun sampleListen(index: Int) = ListenHistory.Listen(
        atMs = 1_700_000_000_000L + index * 60_000L,
        key = "spotify:track:track$index",
        title = "Song $index",
        artist = "Artist $index",
        album = "Album $index",
        cover = "https://example.com/cover/$index.jpg",
        playedMs = 45_000L,
        source = ListenHistory.Source.SPOTIFY,
    )

    @Test
    fun compactsWhenEntryCountExceedsLimitKeepingNewest() {
        val file = File.createTempFile("listen_history_entries", ".jsonl")
        try {
            val lines = (1..15).map { ListenHistory.serialize(sampleListen(it)) }
            file.writeText(lines.joinToString("\n", postfix = "\n"))

            val kept = ListenHistory.compactIfNeeded(file, maxEntries = 5, maxBytes = 1024L * 1024L)
            assertNotNull(kept)
            assertEquals(listOf("Song 11", "Song 12", "Song 13", "Song 14", "Song 15"), kept!!.map { it.title })

            // Re-running compaction when already within bounds is a no-op.
            assertNull(ListenHistory.compactIfNeeded(file, maxEntries = 5, maxBytes = 1024L * 1024L))
            assertEquals(5, file.readLines().size)
        } finally {
            file.delete()
        }
    }

    @Test
    fun compactsWhenByteSizeExceedsLimitAndSkipsMalformedLines() {
        val file = File.createTempFile("listen_history_bytes", ".jsonl")
        try {
            val serialized = (1..10).map { ListenHistory.serialize(sampleListen(it)) }
            val mixed = serialized.take(5) + listOf("{not valid json", "") + serialized.drop(5)
            file.writeText(mixed.joinToString("\n", postfix = "\n"))

            val budget = 600L
            val kept = ListenHistory.compactIfNeeded(file, maxEntries = 100, maxBytes = budget)
            assertNotNull(kept)
            assertTrue(kept!!.isNotEmpty())
            assertEquals("Song 10", kept.last().title)
            assertTrue("Expected compacted file <= $budget bytes, got ${file.length()}", file.length() <= budget)
        } finally {
            file.delete()
        }
    }
}
