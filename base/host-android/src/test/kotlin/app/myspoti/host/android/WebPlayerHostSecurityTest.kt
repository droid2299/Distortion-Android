package app.myspoti.host.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebPlayerHostSecurityTest {
    @Test fun rejectsLookalikeSpotifyHosts() {
        assertFalse(isSpotifyHost(null))
        assertFalse(isSpotifyHost(""))
        assertFalse(isSpotifyHost("evilspotify.com"))
        assertFalse(isSpotifyHost("spotify.com.evil.example"))
        assertFalse(isSpotifyHost("my-spotify.org"))
    }

    @Test fun acceptsCanonicalSpotifyDomains() {
        assertTrue(isSpotifyHost("spotify.com"))
        assertTrue(isSpotifyHost("open.spotify.com"))
        assertTrue(isSpotifyHost("accounts.spotify.com"))
        assertTrue(isSpotifyHost("SPCLIENT.WG.SPOTIFY.COM"))
    }
}
