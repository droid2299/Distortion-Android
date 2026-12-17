package com.music.spotui.cast

import app.myspoti.api.Device
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class CastSpotifyTest {
    @Test fun deviceIdIsTheMd5OfTheName() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", CastProtocol.spotifyDeviceId(""))
        assertEquals("5d41402abc4b2a76b9719d911017c592", CastProtocol.spotifyDeviceId("hello"))
    }

    @Test fun getInfoCarriesTheNameTheIdAndTheGroupFlag() {
        val m = CastProtocol.spotifyGetInfo(7, "Living room", "abc", group = false)
        assertEquals("getInfo", m.getString("type"))
        assertEquals(7, m.getInt("requestId"))
        val p = m.getJSONObject("payload")
        assertEquals("Living room", p.getString("remoteName"))
        assertEquals("abc", p.getString("deviceID"))
        assertEquals(false, p.getBoolean("deviceAPI_isGroup"))
    }

    @Test fun addUserCarriesTheTokenAsAnAccessToken() {
        val p = CastProtocol.spotifyAddUser(8, "tok").getJSONObject("payload")
        assertEquals("tok", p.getString("blob"))
        assertEquals("accesstoken", p.getString("tokenType"))
    }

    @Test fun repliesAreTold() {
        assertEquals(CastProtocol.SpotifyReply.Info("cid"),
            CastProtocol.spotifyReply(JSONObject("""{"type":"getInfoResponse","payload":{"clientID":"cid"}}""")))
        assertEquals(CastProtocol.SpotifyReply.Info("cid2"),
            CastProtocol.spotifyReply(JSONObject("""{"type":"getInfoResponse","payload":{"clientId":"cid2"}}""")))
        assertEquals(CastProtocol.SpotifyReply.Failed("getInfoResponse"),
            CastProtocol.spotifyReply(JSONObject("""{"type":"getInfoResponse","payload":{}}""")))
        assertEquals(CastProtocol.SpotifyReply.UserAdded, CastProtocol.spotifyReply(JSONObject("""{"type":"addUserResponse"}""")))
        assertEquals(CastProtocol.SpotifyReply.Failed("addUserError"), CastProtocol.spotifyReply(JSONObject("""{"type":"addUserError","payload":{}}""")))
        assertNull(CastProtocol.spotifyReply(JSONObject("""{"type":"somethingElse"}""")))
    }

    @Test fun deviceAuthBodyAndToken() {
        val b = JSONObject(CastProtocol.deviceAuthBody("cid", "dev"))
        assertEquals("cid", b.getString("clientId"))
        assertEquals("dev", b.getString("deviceId"))
        assertEquals("secret", CastProtocol.deviceAuthToken("""{"accessToken":"secret","expiresIn":3600}"""))
        assertNull(CastProtocol.deviceAuthToken("""{"error":"x"}"""))
        assertNull(CastProtocol.deviceAuthToken("not json"))
    }

    @Test fun receiverStatusIsReadForTheAppAsked() {
        val status = JSONObject("""{"type":"RECEIVER_STATUS","status":{"applications":[{"appId":"CC32E753","sessionId":"s1","transportId":"t1"}]}}""")
        assertEquals(CastProtocol.App("s1", "t1"), CastProtocol.receiver(status, CastProtocol.SPOTIFY_RECEIVER).app)
        assertNull(CastProtocol.receiver(status).app)
        assertTrue(CastProtocol.launch(1, CastProtocol.SPOTIFY_RECEIVER).toString().contains("CC32E753"))
        assertEquals("CC1AD845", CastProtocol.launch(1).getString("appId"))
        val getStatus = CastProtocol.getStatus(9)
        assertEquals("GET_STATUS", getStatus.getString("type"))
        assertEquals(9, getStatus.getInt("requestId"))
    }

    private fun speaker(id: String, active: Boolean) = Device(
        id = id,
        name = "Google Home Mini",
        type = "CAST_AUDIO",
        active = active,
        volume = 0.5,
        local = false,
    )

    @Test fun watchLoopRefreshesStaleDeviceListAndKeepsLongPodcastPlaying() = runBlocking {
        // Reproduces Issue #87: transferPlayback's initial refresh saw active=false, and during
        // a long podcast with screen locked nothing externally calls devices.refresh().
        val devices = MutableStateFlow(listOf(speaker("b858", active = false)))
        val held = AtomicBoolean(true)
        val refreshes = AtomicInteger(0)
        val releases = AtomicInteger(0)

        CastSpotify.watchLoop(
            connectId = "b858",
            devices = devices,
            refresh = {
                val n = refreshes.incrementAndGet()
                // Live Spotify device list confirms speaker became active right after transfer.
                devices.value = listOf(speaker("b858", active = true))
                // After multiple steady-state checks, simulate user stopping / switching sessions.
                if (n >= 4) held.set(false)
                true
            },
            stillHeld = { held.get() },
            onRelease = { releases.incrementAndGet() },
            delayFn = {},
            startTimeoutMs = 100L,
            startPollMs = 20L,
            steadyPollMs = 20L,
            inactiveGraceMs = 20L,
        )

        assertTrue("watchLoop must actively refresh stale post-transfer state", refreshes.get() >= 4)
        assertEquals("Active long podcast must never be released due to stale cached list", 0, releases.get())
    }

    @Test fun watchLoopNeverReleasesOnFailedRefresh() = runBlocking {
        val devices = MutableStateFlow(listOf(speaker("b858", active = false)))
        val held = AtomicBoolean(true)
        val refreshes = AtomicInteger(0)
        val releases = AtomicInteger(0)

        CastSpotify.watchLoop(
            connectId = "b858",
            devices = devices,
            refresh = {
                if (refreshes.incrementAndGet() >= 5) held.set(false)
                false // transient network / screen-off failure
            },
            stillHeld = { held.get() },
            onRelease = { releases.incrementAndGet() },
            delayFn = {},
            startTimeoutMs = 40L,
            startPollMs = 10L,
            steadyPollMs = 10L,
            inactiveGraceMs = 10L,
        )

        assertTrue(refreshes.get() >= 5)
        assertEquals("Failed refreshes must never kill an active Cast receiver", 0, releases.get())
    }

    @Test fun watchLoopReleasesOnlyAfterTwoConfirmedInactiveRefreshesAcrossGraceWindow() = runBlocking {
        val devices = MutableStateFlow(listOf(speaker("b858", active = true)))
        val held = AtomicBoolean(true)
        val refreshes = AtomicInteger(0)
        val releases = AtomicInteger(0)
        val graceWaits = AtomicInteger(0)

        CastSpotify.watchLoop(
            connectId = "b858",
            devices = devices,
            refresh = {
                when (refreshes.incrementAndGet()) {
                    // First steady poll reports speaker briefly inactive, then grace refresh sees it active again!
                    1 -> devices.value = listOf(speaker("b858", active = false))
                    2 -> devices.value = listOf(speaker("b858", active = false))
                    3 -> devices.value = listOf(speaker("b858", active = true))
                    // Later, user genuinely transfers away -> two consecutive refreshes confirm inactive.
                    else -> devices.value = listOf(speaker("b858", active = false))
                }
                true
            },
            stillHeld = { held.get() },
            onRelease = {
                releases.incrementAndGet()
                held.set(false)
            },
            delayFn = { graceWaits.incrementAndGet() },
            startTimeoutMs = 50L,
            startPollMs = 10L,
            steadyPollMs = 10L,
            inactiveGraceMs = 15_000L,
        )

        assertEquals("Should release exactly once after confirmed inactivity across grace window", 1, releases.get())
        assertTrue("Grace window must have run before release", graceWaits.get() >= 2)
        assertFalse(held.get())
    }

    @Test fun watchLoopReleasesWhenTransferNeverActivatesSpeakerAfterStartTimeout() = runBlocking {
        val devices = MutableStateFlow(listOf(speaker("b858", active = false)))
        val held = AtomicBoolean(true)
        val refreshes = AtomicInteger(0)
        val releases = AtomicInteger(0)

        CastSpotify.watchLoop(
            connectId = "b858",
            devices = devices,
            refresh = {
                refreshes.incrementAndGet()
                true // speaker genuinely stayed inactive
            },
            stillHeld = { held.get() },
            onRelease = {
                releases.incrementAndGet()
                held.set(false)
            },
            delayFn = {},
            startTimeoutMs = 40L,
            startPollMs = 15L,
            steadyPollMs = 15L,
            inactiveGraceMs = 15L,
        )

        assertTrue("Must refresh during startup and before release", refreshes.get() >= 3)
        assertEquals("Unactivated receiver must be cleaned up after timeout + confirmation", 1, releases.get())
    }

    @Test fun watchLoopBacksOffWhenSecondGraceRefreshFailsAndPropagatesCancellation() = runBlocking {
        val devices = MutableStateFlow(listOf(speaker("b858", active = false)))
        val held = AtomicBoolean(true)
        val refreshes = AtomicInteger(0)
        val graceWaits = AtomicInteger(0)
        val releases = AtomicInteger(0)

        CastSpotify.watchLoop(
            connectId = "b858",
            devices = devices,
            refresh = {
                when (refreshes.incrementAndGet()) {
                    // Startup poll sees inactive -> enters verification:
                    // firstRefreshOk = true (inactive), secondRefreshOk = false (transient failure) -> MUST back off!
                    1 -> true
                    2 -> true
                    3 -> false
                    // Next cycle stops test cleanly without releasing.
                    else -> {
                        held.set(false)
                        false
                    }
                }
            },
            stillHeld = { held.get() },
            onRelease = { releases.incrementAndGet() },
            delayFn = { graceWaits.incrementAndGet() },
            startTimeoutMs = 10L,
            startPollMs = 10L,
            steadyPollMs = 10L,
            inactiveGraceMs = 15_000L,
        )

        assertEquals("Failed second grace refresh must never trigger release", 0, releases.get())
        assertTrue("Failed second grace refresh must back off via delayFn", graceWaits.get() >= 2)
    }
}
