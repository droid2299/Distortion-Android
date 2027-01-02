package com.music.spotui.data.local

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumeIdentityDeviceTest {
    @Test
    fun removedCardDoesNotResolveToPrimaryWithSameId() {
        val primary = LocalTrack(42L, Uri.parse("content://media/external/audio/media/42"),
            "Primary", "", "", 4000L, Uri.EMPTY)
        val removable = primary.copy(uri = Uri.parse("content://media/abcd-1234/audio/media/42"))
        val key = TrackIdentity.canonicalKeyOf(removable)
        val mounted = TrackIdentity.ResolutionContext(listOf(removable, primary))
        val ejected = TrackIdentity.ResolutionContext(listOf(primary))
        assertEquals(removable, TrackIdentity.resolveLocalTrack(key, mediaStoreId = 42, ctx = mounted))
        assertNull(TrackIdentity.resolveLocalTrack(key, mediaStoreId = 42, ctx = ejected))
        assertNull(TrackIdentity.resolveLocalTrack("local:42", ctx = mounted))
    }
}
