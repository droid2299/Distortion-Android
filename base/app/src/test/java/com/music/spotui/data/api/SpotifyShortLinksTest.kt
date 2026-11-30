package com.music.spotui.data.api

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class SpotifyShortLinksTest {
    @Test fun rejectsSsrfSubstringSpoofingAndInsecureSchemes() {
        assertNull(SpotifyShortLinks.parseShortLink("https://attacker.example/?spotify.link"))
        assertNull(SpotifyShortLinks.parseShortLink("https://attacker.example/spoti.fi/abc"))
        assertNull(SpotifyShortLinks.parseShortLink("https://evilspotify.link/abc"))
        assertNull(SpotifyShortLinks.parseShortLink("http://spotify.link/abc"))
        assertNull(SpotifyShortLinks.parseShortLink("https://user:pass@spotify.link/abc"))
        assertNull(SpotifyShortLinks.parseShortLink("javascript:spotify.link"))
    }

    @Test fun acceptsCanonicalHttpsSpotifyShortLinks() {
        val link1 = SpotifyShortLinks.parseShortLink("https://spotify.link/abc123")
        val link2 = SpotifyShortLinks.parseShortLink("  https://spoti.fi/xyz  ")
        assertNotNull(link1)
        assertNotNull(link2)
        assertEquals("spotify.link", link1!!.host)
        assertEquals("spoti.fi", link2!!.host)
    }

    @Test fun validatesRedirectTargetsStrictly() {
        assertTrue(SpotifyShortLinks.isAllowedTarget("https://open.spotify.com/socialsession/abc".toHttpUrl()))
        assertTrue(SpotifyShortLinks.isAllowedTarget("https://spotify.com/playlist/123".toHttpUrl()))
        assertTrue(SpotifyShortLinks.isAllowedTarget("https://spotify.link/hop2".toHttpUrl()))
        assertFalse(SpotifyShortLinks.isAllowedTarget("http://open.spotify.com/socialsession/abc".toHttpUrl()))
        assertFalse(SpotifyShortLinks.isAllowedTarget("https://evilspotify.com/socialsession/abc".toHttpUrl()))
        assertFalse(SpotifyShortLinks.isAllowedTarget("https://169.254.169.254/latest/meta-data".toHttpUrl()))
        assertFalse(SpotifyShortLinks.isAllowedTarget("https://user@open.spotify.com/socialsession/abc".toHttpUrl()))
    }

    @Test fun capsBodyReadToBoundedLimit() {
        val huge = "A".repeat(256 * 1024).toByteArray()
        val read = SpotifyShortLinks.readBoundedUtf8(ByteArrayInputStream(huge), maxBytes = 1024)
        assertEquals(1024, read.length)
    }
}
