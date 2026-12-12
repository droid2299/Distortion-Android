package com.music.spotui.data.ai

import android.net.Uri
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class GuestMixQueueTest {
    private fun local(id: Long) = LocalTrack(id, Uri.parse("content://music/$id"), "Track $id", "Artist", "", 60_000, Uri.EMPTY)
    private fun item(key: String, spotifyId: String = "") = DailyMixTrack(
        key, key, "Artist", listOf("Artist"), "", "", spotifyId,
        ListenHistory.Source.LOCAL, 1, 1.0,
    )

    @Test fun preservesLocalAndCatalogueOrder() {
        val local = local(1)
        val catalog = local(2)
        val tracks = listOf(item("local:1"), item("catalog", "spotify-id"), item("local:3"))
        val otherLocal = local(3)
        val queue = LocalMixPlayback.buildGuestQueue(tracks, mapOf(1L to local, 3L to otherLocal),
            resolve = { track, index -> track.key.removePrefix("local:").toLongOrNull()?.let(index::get) },
            catalogueTrack = { _, _ -> catalog })
        assertEquals(listOf(1L, 2L, 3L), queue?.map { it.id })
    }

    @Test fun doesNotSilentlyDropMissingLocalItems() {
        val tracks = listOf(item("local:missing"), item("catalog", "spotify-id"))
        val queue = LocalMixPlayback.buildGuestQueue(tracks, emptyMap(), resolve = { _, _ -> null },
            catalogueTrack = { _, _ -> local(2) })
        assertNull(queue)
    }
}
