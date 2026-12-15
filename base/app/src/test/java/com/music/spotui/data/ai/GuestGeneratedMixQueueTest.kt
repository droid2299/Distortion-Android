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
class GuestGeneratedMixQueueTest {
    private fun local(id: Long) = LocalTrack(id, Uri.parse("content://music/$id"), "Track $id", "Artist", "", 60_000, Uri.EMPTY)
    private fun track(key: String, spotifyId: String = "") = DailyMixTrack(
        key, key, "Artist", listOf("Artist"), "", "", spotifyId, ListenHistory.Source.LOCAL, 1, 1.0,
    )

    @Test fun preservesLocalAndCatalogueOrder() {
        val tracks = listOf(track("local:1"), track("catalog", "spotify-id"), track("local:3"))
        val queue = LocalMixPlayback.buildGuestQueue(tracks, listOf(local(1), null, local(3))) { _, _ -> local(2) }
        assertEquals(listOf(1L, 2L, 3L), queue?.map { it.id })
    }

    @Test fun missingLocalItemIsNotSilentlyDropped() {
        val tracks = listOf(track("missing"), track("catalog", "spotify-id"))
        assertNull(LocalMixPlayback.buildGuestQueue(tracks, listOf(null, null)) { _, _ -> local(2) })
    }
}
