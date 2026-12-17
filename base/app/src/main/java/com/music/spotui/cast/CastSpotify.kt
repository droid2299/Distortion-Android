package com.music.spotui.cast

import androidx.compose.runtime.mutableStateOf
import app.myspoti.api.Device
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Spotify's own songs on a Cast device, the way the Spotify app does it: the Spotify receiver
 * (CC32E753) is launched on the device, told who plays (getInfo, then addUser with a token
 * Spotify's device-auth issues for the account's web token), and the device then shows up in
 * the account's Spotify Connect devices, where the song is transferred to it like to any other.
 * Spotify plays it itself (DRM): nothing goes through the phone, and a free account is refused
 * by Spotify at the transfer, as for any Connect device.
 *
 * The idea is that of the Home Assistant integration Spotcast (Apache-2.0); the code is Myspoti's.
 */
object CastSpotify {
    /** The device being woken (the picker shows it connecting). Main thread. */
    val waking = mutableStateOf<CastDevice?>(null)

    private val scope = com.music.spotui.data.AppHttp.appScope("CastSpotify", Dispatchers.IO)

    private const val START_TIMEOUT_MS = 120_000L
    private const val START_POLL_MS = 3_000L
    private const val STEADY_POLL_MS = 60_000L
    private const val INACTIVE_GRACE_MS = 15_000L
    private const val REFRESH_TIMEOUT_MS = 10_000L

    /** The connection kept to the device Spotify plays on: its receiver goes when the last sender leaves. */
    private class Held(
        val device: CastDevice,
        @Volatile var connectId: String,
        @Volatile var channel: CastChannel,
        @Volatile var app: CastProtocol.App,
    ) {
        val closedByUs = AtomicBoolean(false)
        val reconnecting = AtomicBoolean(false)
        @Volatile var watchJob: Job? = null
        @Volatile var reconnectJob: Job? = null
    }

    @Volatile private var held: Held? = null
    private val requestId = AtomicInteger(10)

    /** Wakes [d] and moves the Spotify song to it (main thread). */
    fun start(d: CastDevice) {
        if (waking.value != null) return
        waking.value = d
        scope.launch {
            val device = runCatching { wake(d) }
            withContext(Dispatchers.Main) {
                waking.value = null
                device.onSuccess { SongPlayer.transferTo(it) }.onFailure {
                    log("failed: ${it.javaClass.simpleName} ${it.message.orEmpty().take(80)}")
                    android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.cast_spotify_failed, d.name), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private suspend fun wake(d: CastDevice): SongPlayer.ConnectDevice {
        val id = CastProtocol.spotifyDeviceId(d.name)
        // Already one of the account's devices (the Spotify app woke it, or an earlier wake of ours).
        connectDevice(d, id)?.let { log("already a Spotify Connect device"); return it }
        release()
        val inbox = Channel<Pair<CastMessage, JSONObject>>(Channel.UNLIMITED)
        val wakingInbox = AtomicReference<Channel<Pair<CastMessage, JSONObject>>?>(inbox)
        lateinit var c: CastChannel
        c = CastChannel(
            d.host,
            d.port,
            onMessage = { m, j -> wakingInbox.get()?.trySend(m to j) },
            onClosed = { why ->
                wakingInbox.get()?.close(why)
                val active = held
                if (why != null && active != null && active.channel === c && !active.closedByUs.get()) {
                    onChannelDropped(active, why)
                }
            },
        )
        try {
            withContext(Dispatchers.IO) { c.open(10_000) }
            log("connected, launching the Spotify receiver")
            c.send(CastProtocol.RECEIVER, CastProtocol.NS_RECEIVER, CastProtocol.launch(requestId.incrementAndGet(), CastProtocol.SPOTIFY_RECEIVER))
            val app = inbox.next(25_000) { m, j ->
                if (m.namespace != CastProtocol.NS_RECEIVER) return@next null
                when (j.optString("type")) {
                    "LAUNCH_ERROR" -> throw IOException("launch refused")
                    "RECEIVER_STATUS" -> CastProtocol.receiver(j, CastProtocol.SPOTIFY_RECEIVER).app?.takeIf { it.transportId.isNotBlank() }
                    else -> null
                }
            } ?: throw IOException("no Spotify receiver")
            c.send(app.transportId, CastProtocol.NS_CONNECTION, CastProtocol.connect())
            // The receiver may not listen yet: asked again until it answers.
            var info: CastProtocol.SpotifyReply.Info? = null
            for (k in 0 until 5) {
                c.send(app.transportId, CastProtocol.NS_SPOTIFY, CastProtocol.spotifyGetInfo(requestId.incrementAndGet(), d.name, id, d.model == CastProtocol.GROUP_MODEL))
                val r = inbox.next(3_000) { m, j -> if (m.namespace == CastProtocol.NS_SPOTIFY) CastProtocol.spotifyReply(j) else null }
                if (r is CastProtocol.SpotifyReply.Failed) throw IOException(r.type)
                info = r as? CastProtocol.SpotifyReply.Info
                if (info != null) break
            }
            val clientId = info?.clientId ?: throw IOException("no answer to getInfo")
            val answer = MyspotiRuntime.spotify.raw.request("POST", "https://spclient.wg.spotify.com/device-auth/v1/refresh",
                CastProtocol.deviceAuthBody(clientId, id).toByteArray(), mapOf("content-type" to "text/plain;charset=UTF-8"))
            // The token is never logged.
            val blob = (if (answer.status == 200) CastProtocol.deviceAuthToken(answer.body) else null) ?: throw IOException("device-auth ${answer.status}")
            c.send(app.transportId, CastProtocol.NS_SPOTIFY, CastProtocol.spotifyAddUser(requestId.incrementAndGet(), blob))
            val added = inbox.next(20_000) { m, j -> if (m.namespace == CastProtocol.NS_SPOTIFY) CastProtocol.spotifyReply(j) else null }
            if (added !is CastProtocol.SpotifyReply.UserAdded) throw IOException((added as? CastProtocol.SpotifyReply.Failed)?.type ?: "no answer to addUser")
            log("logged in on the device, waiting for it among the Spotify devices")
            val nextHeld = Held(d, id, c, app)
            held = nextHeld
            for (k in 0 until 14) {
                delay(1500)
                connectDevice(d, id)?.let { found ->
                    nextHeld.connectId = found.id
                    watch(nextHeld, found.id)
                    return found
                }
            }
            release(nextHeld)
            throw IOException("the device did not show up")
        } catch (t: Throwable) {
            if (held?.channel !== c) c.close()
            throw t
        } finally {
            // Detach wake inbox atomically so post-wake receiver messages are not buffered indefinitely.
            wakingInbox.getAndSet(null)?.close()
        }
    }

    /** The next message [pick] accepts within [ms] (null: none came in time). */
    private suspend fun <T : Any> Channel<Pair<CastMessage, JSONObject>>.next(ms: Long, pick: (CastMessage, JSONObject) -> T?): T? =
        withTimeoutOrNull(ms) {
            var found: T? = null
            while (found == null) { val (m, j) = receive(); found = pick(m, j) }
            found
        }

    /** [d] among the account's Spotify Connect devices: by the id Spotify gives it, else by name among the Cast ones. */
    private suspend fun connectDevice(d: CastDevice, id: String): SongPlayer.ConnectDevice? {
        val api = MyspotiRuntime.spotify.devices
        runCatching { api.refresh() }
        val all = api.devices.value.filter { !it.local }
        val x = all.firstOrNull { it.id == id } ?: all.firstOrNull { it.name == d.name && it.type.startsWith("CAST", ignoreCase = true) } ?: return null
        return SongPlayer.ConnectDevice(x.id, x.name, x.type, false, x.active)
    }

    private suspend fun refreshDevicesBounded(): Boolean {
        val api = MyspotiRuntime.spotify.devices
        return withTimeoutOrNull(REFRESH_TIMEOUT_MS) {
            try {
                api.refresh()
                true
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
        } ?: false
    }

    /**
     * Re-attaches as a Cast sender if the keep-alive TCP socket drops transiently (e.g., Wi-Fi blip
     * or Doze while screen is locked) while Spotify is still actively playing on the speaker.
     */
    private fun onChannelDropped(h: Held, why: Throwable) {
        if (!h.reconnecting.compareAndSet(false, true)) return
        h.reconnectJob = scope.launch {
            var cleared = false
            try {
                log("cast channel dropped (${why.message.orEmpty().take(60)}); checking speaker")
                val backoffs = longArrayOf(3_000L, 6_000L, 12_000L)
                for (waitMs in backoffs) {
                    delay(waitMs)
                    if (held !== h || h.closedByUs.get()) return@launch
                    val refreshed = refreshDevicesBounded()
                    if (held !== h || h.closedByUs.get()) return@launch
                    if (refreshed && MyspotiRuntime.spotify.devices.devices.value.none { it.id == h.connectId && it.active }) {
                        // Speaker is no longer active on Spotify; let watch() handle release cleanly.
                        return@launch
                    }
                    val reattached = try {
                        reattachReceiver(h)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        false
                    }
                    if (reattached) {
                        cleared = true
                        log("reconnected to the Spotify receiver")
                        return@launch
                    }
                }
            } finally {
                if (!cleared) h.reconnecting.set(false)
            }
        }
    }

    private suspend fun reattachReceiver(h: Held): Boolean {
        val statusInbox = Channel<Pair<CastMessage, JSONObject>>(Channel.UNLIMITED)
        val activeInbox = AtomicReference<Channel<Pair<CastMessage, JSONObject>>?>(statusInbox)
        lateinit var ch: CastChannel
        ch = CastChannel(
            h.device.host,
            h.device.port,
            onMessage = { m, j -> activeInbox.get()?.trySend(m to j) },
            onClosed = { why ->
                activeInbox.get()?.close(why)
                val active = held
                if (why != null && active === h && h.channel === ch && !h.closedByUs.get()) {
                    onChannelDropped(h, why)
                }
            },
        )
        try {
            withContext(Dispatchers.IO) { ch.open(10_000) }
            ch.send(CastProtocol.RECEIVER, CastProtocol.NS_RECEIVER, CastProtocol.getStatus(requestId.incrementAndGet()))
            val runningApp = statusInbox.next(8_000) { m, j ->
                if (m.namespace == CastProtocol.NS_RECEIVER && j.optString("type") == "RECEIVER_STATUS") {
                    CastProtocol.receiver(j, CastProtocol.SPOTIFY_RECEIVER).app?.takeIf { it.transportId.isNotBlank() }
                } else {
                    null
                }
            }
            if (runningApp == null) {
                ch.close()
                return false
            }
            ch.send(runningApp.transportId, CastProtocol.NS_CONNECTION, CastProtocol.connect())
            val installed = synchronized(h) {
                if (held !== h || h.closedByUs.get()) {
                    false
                } else {
                    h.channel = ch
                    h.app = runningApp
                    h.reconnecting.set(false)
                    true
                }
            }
            if (!installed) {
                ch.close()
                return false
            }
            return true
        } catch (t: Throwable) {
            ch.close()
            throw t
        } finally {
            activeInbox.getAndSet(null)?.close()
        }
    }

    /**
     * Keeps the connection while Spotify plays on the device; actively refreshes Spotify's device
     * list before ever releasing the receiver so long tracks/podcasts (which do not trigger
     * track-change refreshes while the screen is locked) are never cut off by stale cached state.
     */
    private fun watch(mine: Held, connectId: String) {
        mine.watchJob = scope.launch {
            watchLoop(
                connectId = connectId,
                devices = MyspotiRuntime.spotify.devices.devices,
                refresh = ::refreshDevicesBounded,
                stillHeld = { held === mine && !mine.closedByUs.get() },
                onRelease = { release(mine) },
            )
        }
    }

    internal suspend fun watchLoop(
        connectId: String,
        devices: StateFlow<List<Device>>,
        refresh: suspend () -> Boolean,
        stillHeld: () -> Boolean,
        onRelease: () -> Unit,
        delayFn: suspend (Long) -> Unit = { delay(it) },
        startTimeoutMs: Long = START_TIMEOUT_MS,
        startPollMs: Long = START_POLL_MS,
        steadyPollMs: Long = STEADY_POLL_MS,
        inactiveGraceMs: Long = INACTIVE_GRACE_MS,
    ) {
        fun isPlaying() = devices.value.any { it.id == connectId && it.active }

        // Phase 1: Confirm the Cast device actually became active after transferPlayback.
        // Actively refresh because transferPlayback's immediate refresh often runs before
        // Spotify flips isActive=true, and long podcasts do not trigger track-change refreshes.
        var waitedMs = 0L
        while (stillHeld() && !isPlaying() && waitedMs < startTimeoutMs) {
            val step = minOf(startPollMs, startTimeoutMs - waitedMs)
            val becameActive = withTimeoutOrNull(step) {
                devices.first { list -> list.any { it.id == connectId && it.active } }
                true
            } == true
            if (becameActive || isPlaying() || !stillHeld()) break
            waitedMs += step
            refresh()
        }

        // Phase 2: Hold the Cast receiver as long as Spotify confirms it is active.
        // Never release on a stale cache or a failed refresh: require two consecutive successful
        // live refreshes separated by [inactiveGraceMs] both confirming the speaker is inactive.
        while (stillHeld()) {
            if (isPlaying()) {
                val droppedInFlow = withTimeoutOrNull(steadyPollMs) {
                    devices.first { list -> list.none { it.id == connectId && it.active } }
                    true
                } == true
                if (!stillHeld()) return
                if (!droppedInFlow) {
                    // Periodic gentle live check; failed refresh never causes a release.
                    refresh()
                    continue
                }
            }

            val firstRefreshOk = refresh()
            if (!stillHeld()) return
            if (!firstRefreshOk || isPlaying()) {
                if (!firstRefreshOk) delayFn(inactiveGraceMs)
                continue
            }

            delayFn(inactiveGraceMs)
            if (!stillHeld()) return

            val secondRefreshOk = refresh()
            if (!stillHeld()) return
            if (!secondRefreshOk) {
                delayFn(inactiveGraceMs)
                continue
            }
            if (isPlaying()) {
                continue
            }

            break
        }

        if (stillHeld()) onRelease()
    }

    private fun release(target: Held? = held) {
        val h = target ?: return
        val (channel, app) = synchronized(h) {
            if (held !== h) return
            if (!h.closedByUs.compareAndSet(false, true)) return
            held = null
            h.channel to h.app
        }
        h.watchJob?.cancel()
        h.reconnectJob?.cancel()
        runCatching { channel.send(CastProtocol.RECEIVER, CastProtocol.NS_RECEIVER, CastProtocol.stopApp(requestId.incrementAndGet(), app.sessionId)) }
        channel.close()
        log("released the Spotify receiver")
    }

    private fun log(line: String) = app.myspoti.host.android.Logbook.log("cast: spotify: $line")
}
