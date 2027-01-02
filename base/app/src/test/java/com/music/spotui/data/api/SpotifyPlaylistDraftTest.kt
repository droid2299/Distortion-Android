package com.music.spotui.data.api

import app.myspoti.api.PlaylistAccess
import com.music.spotui.data.ai.LocalMixPlayback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unit and regression tests for BUG-015: Retries orphan duplicate playlists.
 *
 * Covers:
 * - TC-BUG-015A: Fail add after confirmed create, tap Save twice while in flight, then retry ->
 *   one destination with each eligible track ID once in exact order (no duplicate playlists or tracks).
 * - TC-BUG-015B: Timeout before create response then switch account -> no blind duplicate create
 *   and no cross-account retry; explicit user reconciliation works only within the same session/account.
 */
class SpotifyPlaylistDraftTest {

    private class RecordingTransport(
        var ready: Boolean = true,
        var onCreate: suspend (callIndex: Int, name: String) -> String = { idx, _ -> "spotify:playlist:pl$idx" },
        var onSetAccess: suspend (callIndex: Int, uri: String, access: PlaylistAccess) -> Unit = { _, _, _ -> },
        var onAddTracks: suspend (callIndex: Int, uri: String, uris: List<String>) -> Unit = { _, _, _ -> },
    ) : SpotifyPlaylistTransport {
        val createCount = AtomicInteger(0)
        val setAccessCount = AtomicInteger(0)
        val listCount = AtomicInteger(0)
        val addCount = AtomicInteger(0)
        val playlists = LinkedHashMap<String, MutableList<String>>()
        val accessByUri = LinkedHashMap<String, PlaylistAccess>()
        val createdOrder = CopyOnWriteArrayList<String>()

        override fun isReady(): Boolean = ready

        override suspend fun create(name: String): String {
            val idx = createCount.incrementAndGet()
            val uri = onCreate(idx, name)
            synchronized(playlists) { playlists.putIfAbsent(uri, mutableListOf()) }
            createdOrder += uri
            return uri
        }

        override suspend fun setAccess(uri: String, access: PlaylistAccess) {
            val idx = setAccessCount.incrementAndGet()
            onSetAccess(idx, uri, access)
            synchronized(accessByUri) { accessByUri[uri] = access }
        }

        override suspend fun listTrackUris(uri: String): Set<String> {
            listCount.incrementAndGet()
            return synchronized(playlists) { playlists[uri]?.toSet().orEmpty() }
        }

        override suspend fun addTracks(uri: String, trackUris: List<String>) {
            val idx = addCount.incrementAndGet()
            onAddTracks(idx, uri, trackUris)
            synchronized(playlists) {
                playlists.getOrPut(uri) { mutableListOf() }.addAll(trackUris)
            }
        }
    }

    @Before
    fun setUp() {
        LocalMixPlayback.clearDraftsForTest()
    }

    @After
    fun tearDown() {
        LocalMixPlayback.clearDraftsForTest()
    }

    // ── TC-BUG-015A: Confirmed create + add failure + double tap + retry -> 1 destination, each ID once ──

    @Test
    fun tcBug015A_failAddAfterCreateDoubleTapAndRetryCreatesSingleDestinationWithEachIdOnce() = runBlocking {
        val addEntered = CompletableDeferred<Unit>()
        val releaseFirstAdd = CompletableDeferred<Unit>()
        val transport = RecordingTransport()
        // Seed partial commit helper via wrapper so first add persists track A before throwing.
        val partialTransport = object : SpotifyPlaylistTransport by transport {
            override suspend fun addTracks(uri: String, trackUris: List<String>) {
                val idx = transport.addCount.incrementAndGet()
                if (idx == 1) {
                    addEntered.complete(Unit)
                    releaseFirstAdd.await()
                    synchronized(transport.playlists) {
                        transport.playlists.getOrPut(uri) { mutableListOf() }.add(trackUris.first())
                    }
                    throw IOException("Network dropped after first track")
                }
                synchronized(transport.playlists) {
                    transport.playlists.getOrPut(uri) { mutableListOf() }.addAll(trackUris)
                }
            }
        }

        val orderedIds = listOf("t1", "t2", "t3", "t2") // intentional duplicate in input

        // 1. Tap Save (attempt 1) — pauses inside addTracks after confirmed create().
        val firstAttempt = async(Dispatchers.Default) {
            LocalMixPlayback.saveIdsToSpotify(
                scope = "daily_mix:mix1",
                name = "Evening Drive",
                orderedIds = orderedIds,
                totalSourceCount = 5,
                makePrivate = true,
                isGuest = false,
                sessionGeneration = 7L,
                accountId = "acct-A",
                transport = partialTransport,
                currentSession = { 7L },
                currentAccountId = { "acct-A" },
            )
        }
        addEntered.await()

        // 2. Tap Save a second time while attempt 1 is still in flight -> rejected as AlreadyInFlight.
        val duplicateTap = LocalMixPlayback.saveIdsToSpotify(
            scope = "daily_mix:mix1",
            name = "Evening Drive",
            orderedIds = orderedIds,
            totalSourceCount = 5,
            makePrivate = true,
            isGuest = false,
            sessionGeneration = 7L,
            accountId = "acct-A",
            transport = partialTransport,
            currentSession = { 7L },
            currentAccountId = { "acct-A" },
        )
        assertEquals(LocalMixPlayback.SpotifySaveOutcome.AlreadyInFlight, duplicateTap)

        // Release attempt 1 -> returns RetryableFailure preserving destination URI.
        releaseFirstAdd.complete(Unit)
        val firstOutcome = firstAttempt.await()
        assertTrue("Expected RetryableFailure, got $firstOutcome", firstOutcome is LocalMixPlayback.SpotifySaveOutcome.RetryableFailure)
        val knownUri = (firstOutcome as LocalMixPlayback.SpotifySaveOutcome.RetryableFailure).destinationUri
        assertEquals("spotify:playlist:pl1", knownUri)
        assertEquals(1, transport.createCount.get())
        assertEquals(1, transport.setAccessCount.get())

        // 3. Retry same generation/selection -> reuses pl1, reconciles existing t1, adds only t2 & t3 in order.
        val retryOutcome = LocalMixPlayback.saveIdsToSpotify(
            scope = "daily_mix:mix1",
            name = "Evening Drive",
            orderedIds = orderedIds,
            totalSourceCount = 5,
            makePrivate = true,
            isGuest = false,
            sessionGeneration = 7L,
            accountId = "acct-A",
            transport = partialTransport,
            currentSession = { 7L },
            currentAccountId = { "acct-A" },
        )
        assertTrue("Expected Saved on retry, got $retryOutcome", retryOutcome is LocalMixPlayback.SpotifySaveOutcome.Saved)
        val saved = retryOutcome as LocalMixPlayback.SpotifySaveOutcome.Saved
        assertEquals(knownUri, saved.uri)
        assertEquals(3, saved.savedCount)
        assertEquals(2, saved.omittedCount)

        assertEquals("Must create exactly ONE destination across all retries", 1, transport.createCount.get())
        assertEquals("Privacy already confirmed on attempt 1", 1, transport.setAccessCount.get())
        assertEquals("Must reconcile remote playlist tracks before adding on retry", 1, transport.listCount.get())
        assertEquals(
            listOf("spotify:track:t1", "spotify:track:t2", "spotify:track:t3"),
            transport.playlists[knownUri],
        )
    }

    @Test
    fun tcBug015A_retryAfterPrivacyFailureReusesDestinationAndAddsTracksOnce() = runBlocking {
        val transport = RecordingTransport(
            onSetAccess = { idx, _, _ ->
                if (idx == 1) throw IOException("Temporary 503 setting privacy")
            },
        )
        val draft = SpotifyPlaylistDraft(
            session = 3L,
            accountId = "acct-A",
            currentSession = { 3L },
            currentAccountId = { "acct-A" },
            transport = transport,
        )

        val first = draft.saveDetailed("Wrapped · Month", listOf("a1", "a2"), makePrivate = true)
        assertTrue(first is SpotifyPlaylistDraft.SaveOutcome.RetryableFailure)
        assertEquals(1, transport.createCount.get())
        assertEquals(0, transport.addCount.get())

        val second = draft.saveDetailed("Wrapped · Month", listOf("a1", "a2"), makePrivate = true)
        assertTrue(second is SpotifyPlaylistDraft.SaveOutcome.Saved)
        assertEquals(1, transport.createCount.get())
        assertEquals(2, transport.setAccessCount.get())
        assertEquals(1, transport.listCount.get())
        assertEquals(1, transport.addCount.get())
        assertEquals(listOf("spotify:track:a1", "spotify:track:a2"), transport.playlists["spotify:playlist:pl1"])
    }

    // ── TC-BUG-015B: Timeout before create response then switch account -> no blind duplicate or cross-account retry ──

    @Test
    fun tcBug015B_timeoutBeforeCreateResponseBlocksBlindReplayAndBlocksCrossAccountRetry() = runBlocking {
        var activeGen = 10L
        var activeAccount: String? = "acct-A"

        val transport = RecordingTransport(
            onCreate = { idx, _ ->
                if (idx == 1) throw SocketTimeoutException("Timed out waiting for create response")
                "spotify:playlist:pl$idx"
            },
        )

        // 1. First create times out -> outcome is unknown (NeedsUserReconciliation).
        val first = LocalMixPlayback.saveIdsToSpotify(
            scope = "wrapped:MONTH",
            name = "Distortion Wrapped · This Month",
            orderedIds = listOf("s1", "s2"),
            isGuest = false,
            sessionGeneration = activeGen,
            accountId = activeAccount,
            transport = transport,
            currentSession = { activeGen },
            currentAccountId = { activeAccount },
        )
        assertTrue(
            "Timeout before create response must require user reconciliation, got $first",
            first is LocalMixPlayback.SpotifySaveOutcome.NeedsUserReconciliation,
        )
        val pendingKey = (first as LocalMixPlayback.SpotifySaveOutcome.NeedsUserReconciliation).draftKey
        assertEquals(1, transport.createCount.get())

        // 2. Blind automatic retry in the SAME account MUST NOT call create() again.
        val blindRetry = LocalMixPlayback.saveIdsToSpotify(
            scope = "wrapped:MONTH",
            name = "Distortion Wrapped · This Month",
            orderedIds = listOf("s1", "s2"),
            isGuest = false,
            sessionGeneration = activeGen,
            accountId = activeAccount,
            transport = transport,
            currentSession = { activeGen },
            currentAccountId = { activeAccount },
        )
        assertTrue(blindRetry is LocalMixPlayback.SpotifySaveOutcome.NeedsUserReconciliation)
        assertEquals("Blind retry must NEVER call create() again", 1, transport.createCount.get())

        // 3. Switch account (account B, session generation 11):
        //    Confirming or attaching the old draft MUST fail closed, with ZERO cross-account writes.
        activeGen = 11L
        activeAccount = "acct-B"
        assertFalse(
            "Confirming reconciliation after account switch must be refused",
            LocalMixPlayback.confirmAmbiguousCreateRetry(pendingKey),
        )
        assertFalse(
            "Attaching destination after account switch must be refused",
            LocalMixPlayback.attachReconciledPlaylist(pendingKey, "spotify:playlist:from-acct-A"),
        )
        assertEquals("Zero remote creates may happen for switched account", 1, transport.createCount.get())
        assertEquals(0, transport.addCount.get())
    }

    @Test
    fun tcBug015B_explicitUserReconciliationInSameAccountSupportsAttachOrExplicitCreate() = runBlocking {
        val transport = RecordingTransport(
            onCreate = { idx, _ ->
                if (idx == 1) throw SocketTimeoutException("Timeout before create response")
                "spotify:playlist:fresh$idx"
            },
        )
        // Seed an already-created playlist on server for attach-reconciliation check.
        transport.playlists["spotify:playlist:existing1"] = mutableListOf("spotify:track:s1")

        // Path A: User finds the playlist created before timeout and attaches it -> reconciles & adds only s2.
        val draftAttach = SpotifyPlaylistDraft(
            session = 20L,
            accountId = "acct-A",
            currentSession = { 20L },
            currentAccountId = { "acct-A" },
            transport = transport,
        )
        val timedOutA = draftAttach.saveDetailed("Mix A", listOf("s1", "s2"), makePrivate = true)
        assertTrue(timedOutA is SpotifyPlaylistDraft.SaveOutcome.AmbiguousCreateOutcome)
        assertTrue(draftAttach.requiresUserReconciliation)
        assertTrue(draftAttach.attachExistingDestination("spotify:playlist:existing1"))
        val attached = draftAttach.saveDetailed("Mix A", listOf("s1", "s2"), makePrivate = true)
        assertTrue(attached is SpotifyPlaylistDraft.SaveOutcome.Saved)
        assertEquals(1, transport.createCount.get()) // no second create!
        assertEquals(listOf("spotify:track:s1", "spotify:track:s2"), transport.playlists["spotify:playlist:existing1"])

        // Path B: User checks library, confirms nothing was created, and explicitly allows creating a fresh one.
        val transportB = RecordingTransport(
            onCreate = { idx, _ ->
                if (idx == 1) throw SocketTimeoutException("Timeout before create response")
                "spotify:playlist:fresh$idx"
            },
        )
        val draftFresh = SpotifyPlaylistDraft(
            session = 20L,
            accountId = "acct-A",
            currentSession = { 20L },
            currentAccountId = { "acct-A" },
            transport = transportB,
        )
        val timedOutB = draftFresh.saveDetailed("Mix B", listOf("x1", "x2"), makePrivate = true)
        assertTrue(timedOutB is SpotifyPlaylistDraft.SaveOutcome.AmbiguousCreateOutcome)
        assertTrue(draftFresh.acknowledgeAmbiguousCreateAndAllowNew())
        val createdFresh = draftFresh.saveDetailed("Mix B", listOf("x1", "x2"), makePrivate = true)
        assertTrue(createdFresh is SpotifyPlaylistDraft.SaveOutcome.Saved)
        assertEquals("spotify:playlist:fresh2", (createdFresh as SpotifyPlaylistDraft.SaveOutcome.Saved).uri)
        assertEquals(2, transportB.createCount.get())
        assertEquals(listOf("spotify:track:x1", "spotify:track:x2"), transportB.playlists["spotify:playlist:fresh2"])
    }

    @Test
    fun tcBug015B_accountSwitchMidFlightStopsBeforeAddTracks() = runBlocking {
        var activeAccount: String? = "acct-A"
        val createdCallbackCount = AtomicInteger(0)
        val transport = object : SpotifyPlaylistTransport by RecordingTransport(
            onCreate = { _, _ ->
                // Account switches right after create completes, before addTracks runs.
                activeAccount = "acct-B"
                "spotify:playlist:acctA-pl"
            },
        ) {
            val inner = RecordingTransport(
                onCreate = { _, _ ->
                    activeAccount = "acct-B"
                    "spotify:playlist:acctA-pl"
                },
            )
            override fun isReady(): Boolean = inner.isReady()
            override suspend fun create(name: String): String = inner.create(name)
            override suspend fun setAccess(uri: String, access: PlaylistAccess) = inner.setAccess(uri, access)
            override suspend fun listTrackUris(uri: String): Set<String> = inner.listTrackUris(uri)
            override suspend fun addTracks(uri: String, trackUris: List<String>) = inner.addTracks(uri, trackUris)
            override fun onPlaylistCreated(uri: String) {
                createdCallbackCount.incrementAndGet()
            }
        }
        val draft = SpotifyPlaylistDraft(
            session = 5L,
            accountId = "acct-A",
            currentSession = { 5L },
            currentAccountId = { activeAccount },
            transport = transport,
        )

        val outcome = draft.saveDetailed("Cross Account Test", listOf("k1", "k2"), makePrivate = true)
        assertEquals(SpotifyPlaylistDraft.SaveOutcome.SessionChanged, outcome)
        assertEquals("Must not mutate new account cache on mid-flight switch", 0, createdCallbackCount.get())
        assertEquals("Must not modify privacy or add tracks after account switch", 0, transport.inner.setAccessCount.get())
        assertEquals("Must not add tracks after account switch", 0, transport.inner.addCount.get())
    }

    @Test
    fun tcBug015B_coldStartProfileResolutionInSameSessionPreservesDraftAcrossRetry() = runBlocking {
        var activeAccount: String? = null
        val transport = RecordingTransport(
            onAddTracks = { idx, _, _ ->
                if (idx == 1) throw IOException("Transient add error")
            },
        )

        // Attempt 1 starts while ProfileCache.id is still null during cold start, creates pl1, then fails addTracks.
        val first = LocalMixPlayback.saveIdsToSpotify(
            scope = "daily_mix:cold",
            name = "Morning Mix",
            orderedIds = listOf("c1", "c2"),
            isGuest = false,
            sessionGeneration = 42L,
            accountId = null,
            transport = transport,
            currentSession = { 42L },
            currentAccountId = { activeAccount },
        )
        assertTrue(first is LocalMixPlayback.SpotifySaveOutcome.RetryableFailure)
        assertEquals(1, transport.createCount.get())

        // ProfileCache.id now resolves to acct-A within the SAME sessionGeneration (42L).
        activeAccount = "acct-A"
        val retry = LocalMixPlayback.saveIdsToSpotify(
            scope = "daily_mix:cold",
            name = "Morning Mix",
            orderedIds = listOf("c1", "c2"),
            isGuest = false,
            sessionGeneration = 42L,
            accountId = null,
            transport = transport,
            currentSession = { 42L },
            currentAccountId = { activeAccount },
        )
        assertTrue("Expected Saved on same-session retry after ProfileCache loaded, got $retry", retry is LocalMixPlayback.SpotifySaveOutcome.Saved)
        assertEquals("Cold-start ProfileCache load in same session must NOT orphan a duplicate playlist", 1, transport.createCount.get())
        assertEquals(listOf("spotify:track:c1", "spotify:track:c2"), transport.playlists["spotify:playlist:pl1"])
    }

    @Test
    fun tcBug015B_staleMountedScreenAfterSessionLostRefusesCrossAccountReplay() = runBlocking {
        var liveGen = 100L
        var liveAccount: String? = "acct-A"
        val transport = RecordingTransport()

        // Screen loaded under (gen=100, acct-A), then sessionLost() bumped gen=101 and acct-B signed in.
        liveGen = 101L
        liveAccount = "acct-B"

        val outcome = LocalMixPlayback.saveIdsToSpotify(
            scope = "daily_mix:stale",
            name = "Account A Mix",
            orderedIds = listOf("a1", "a2"),
            isGuest = false,
            sessionGeneration = 100L, // bound to screen load
            accountId = "acct-A",     // bound to screen load
            transport = transport,
            currentSession = { liveGen },
            currentAccountId = { liveAccount },
        )
        assertEquals(LocalMixPlayback.SpotifySaveOutcome.SessionChanged, outcome)
        assertEquals("Zero playlists may be created in Account B from Account A's mounted screen", 0, transport.createCount.get())
    }

    @Test
    fun tcBug015B_cancellationRethrowsAndPreservesCreateAmbiguityLock() = runBlocking {
        val createStarted = CompletableDeferred<Unit>()
        val transport = RecordingTransport(
            onCreate = { _, _ ->
                createStarted.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            },
        )
        val draft = SpotifyPlaylistDraft(
            session = 8L,
            accountId = "acct-A",
            currentSession = { 8L },
            currentAccountId = { "acct-A" },
            transport = transport,
        )

        val job = async(Dispatchers.Default) {
            draft.saveDetailed("Cancelled Create", listOf("t1"))
        }
        createStarted.await()
        job.cancel()
        var caughtCancellation = false
        try {
            job.await()
        } catch (_: kotlinx.coroutines.CancellationException) {
            caughtCancellation = true
        }
        assertTrue("CancellationException must propagate, never be swallowed", caughtCancellation)
        assertTrue("Cancelled create() has unknown server outcome and must require reconciliation", draft.requiresUserReconciliation)

        // Subsequent automatic retry without explicit reconciliation must NOT call create() again.
        val retry = draft.saveDetailed("Cancelled Create", listOf("t1"))
        assertTrue(retry is SpotifyPlaylistDraft.SaveOutcome.AmbiguousCreateOutcome)
        assertEquals(1, transport.createCount.get())
    }

    @Test
    fun tcBug015B_preconditionsAndSaveCompatibilityWrapper() = runBlocking {
        val notReady = RecordingTransport(ready = false)
        val draftNotReady = SpotifyPlaylistDraft(
            session = 1L,
            accountId = "acct-A",
            currentSession = { 1L },
            currentAccountId = { "acct-A" },
            transport = notReady,
        )
        assertTrue(
            draftNotReady.saveDetailed("Test", listOf("t1")) is SpotifyPlaylistDraft.SaveOutcome.PreconditionFailure,
        )
        assertEquals(0, notReady.createCount.get())

        val tooManyIds = (1..51).map { "track$it" }
        val readyTransport = RecordingTransport()
        val draftTooMany = SpotifyPlaylistDraft(
            session = 1L,
            accountId = "acct-A",
            currentSession = { 1L },
            currentAccountId = { "acct-A" },
            transport = readyTransport,
        )
        assertTrue(
            draftTooMany.saveDetailed("Too Big", tooManyIds) is SpotifyPlaylistDraft.SaveOutcome.PreconditionFailure,
        )
        assertEquals(0, readyTransport.createCount.get())

        // Compatibility wrapper save() throws AmbiguousPlaylistCreateException on unknown create outcome.
        val timeoutTransport = RecordingTransport(
            onCreate = { _, _ -> throw SocketTimeoutException("timeout") },
        )
        val draftWrapper = SpotifyPlaylistDraft(
            session = 1L,
            accountId = "acct-A",
            currentSession = { 1L },
            currentAccountId = { "acct-A" },
            transport = timeoutTransport,
        )
        var threwAmbiguous = false
        try {
            draftWrapper.save("Timeout Wrapper", listOf("t1"))
        } catch (_: AmbiguousPlaylistCreateException) {
            threwAmbiguous = true
        }
        assertTrue("save() compatibility wrapper must throw AmbiguousPlaylistCreateException", threwAmbiguous)
    }
}
