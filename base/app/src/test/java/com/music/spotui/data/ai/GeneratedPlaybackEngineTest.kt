package com.music.spotui.data.ai

import android.net.Uri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class GeneratedPlaybackEngineTest {

    private fun local(id: Long, name: String = "Local $id") =
        LocalTrack(id, Uri.parse("content://media/external/audio/media/$id"), name, "Artist", "Album", 180_000L, Uri.EMPTY)

    private fun spItem(id: String, title: String = id) =
        GeneratedTrackItem(key = id, title = title, artist = "Artist", album = "Album", coverUri = "", spotifyTrackId = id)

    private fun localItem(id: Long, title: String = "Local $id") =
        GeneratedTrackItem(key = "local:$id", title = title, artist = "Artist", album = "Album", coverUri = "", localTrack = local(id, title))

    @Test
    fun arch001_goldenTraceParityAcrossDailyMixVibeFlowMoodsAndAiDj() {
        val daily = listOf("a", "b", "c").map { id ->
            DailyMixTrack(id, "Title $id", "Artist", listOf("Artist"), "Album", "", id, ListenHistory.Source.SPOTIFY, 1, 1.0)
                .toGeneratedItem()
        }
        val vibe = listOf("a", "b", "c").map { id ->
            VibeTrack(id, "Title $id", "Artist", "Album", "", spotifyTrackId = id).toGeneratedItem()
        }
        val mood = listOf("a", "b", "c").map { id ->
            TaggedTrack(id, "Title $id", "Artist", "Album", "", spotifyTrackId = id, moods = listOf(TrackMood.CHILL), confidence = 0.9f, signalSource = MoodSignalSource.ACOUSTIC)
                .toGeneratedItem()
        }
        val dj = listOf("a", "b", "c").map { id ->
            DjCandidate(id, "Title $id", "Artist", "Album", "", spotifyTrackId = id).toGeneratedItem()
        }

        val plans = listOf(daily, vibe, mood, dj).map { items ->
            GeneratedPlaybackEngine.plan(
                mixTitle = "Parity Set",
                tracks = items,
                selectedIndex = 1,
                resolvedLocals = listOf(null, null, null),
                isGuest = false,
            ) as GeneratedPlaybackPlan.SpotifyQueue
        }

        val expectedOrder = listOf("spotify:track:a", "spotify:track:b", "spotify:track:c")
        for (plan in plans) {
            assertEquals("spotify:track:b", plan.contextUri)
            assertFalse("Must never emit synthetic distortion:* contextUri", plan.contextUri.startsWith("distortion:"))
            assertEquals("spotify:track:b", plan.selected.url)
            assertEquals(expectedOrder, plan.order)
            assertEquals(1, plan.selectedOrderIndex)
        }
        // All four sources agree identically.
        assertEquals(plans[0].contextUri, plans[1].contextUri)
        assertEquals(plans[0].order, plans[2].order)
        assertEquals(plans[0].order, plans[3].order)
    }

    @Test
    fun bug007_and_bug008_preservesExplicitOrderAndSelectedIndexForAiDjAndVibeFlow() {
        val reverseFlow = listOf("c", "b", "a").map { id ->
            VibeTrack(id, "Song $id", "Artist", "Album", "", spotifyTrackId = id).toGeneratedItem()
        }
        val plan = GeneratedPlaybackEngine.plan(
            mixTitle = "Vibe Flow · Unwind",
            tracks = reverseFlow,
            selectedIndex = 1,
            resolvedLocals = listOf(null, null, null),
            isGuest = false,
        ) as GeneratedPlaybackPlan.SpotifyQueue

        assertEquals("spotify:track:b", plan.contextUri)
        assertEquals("spotify:track:b", plan.selected.url)
        assertEquals(listOf("spotify:track:c", "spotify:track:b", "spotify:track:a"), plan.order)
        assertEquals(1, plan.selectedOrderIndex)
    }

    @Test
    fun bug009_missingSelectedTrackNeverFallsThroughToUnrelatedLocalZero() {
        val localA = localItem(1L, "Local A")
        val missingB = GeneratedTrackItem(key = "missing:b", title = "Missing B", artist = "Artist", album = "", coverUri = "", spotifyTrackId = "", localTrack = null)

        val signedInPlan = GeneratedPlaybackEngine.plan(
            mixTitle = "Broken Selection",
            tracks = listOf(localA, missingB),
            selectedIndex = 1,
            resolvedLocals = listOf(localA.localTrack, null),
            isGuest = false,
        )
        assertEquals(GeneratedPlaybackPlan.Unavailable(UnavailableReason.SELECTION_UNAVAILABLE), signedInPlan)

        val guestPlan = GeneratedPlaybackEngine.plan(
            mixTitle = "Broken Selection",
            tracks = listOf(localA, missingB),
            selectedIndex = 1,
            resolvedLocals = listOf(localA.localTrack, null),
            isGuest = true,
        )
        assertEquals(GeneratedPlaybackPlan.Unavailable(UnavailableReason.SELECTION_UNAVAILABLE), guestPlan)
    }

    @Test
    fun bug010_signedInMixedSourceQueuePreservesAllFiveEntriesInExactOrder() {
        val spA = spItem("spA", "Spotify A")
        val dlB = GeneratedTrackItem("dlB", "Download B", "Artist", "Album", "", spotifyTrackId = "dlB", localTrack = local(10L, "Download B"))
        val locC = localItem(20L, "Local C")
        val spD = spItem("spD", "Spotify D")
        val locE = localItem(30L, "Local E")
        val items = listOf(spA, dlB, locC, spD, locE)
        val locals = listOf(null, dlB.localTrack, locC.localTrack, null, locE.localTrack)

        val fromA = GeneratedPlaybackEngine.plan("Mixed Set", items, 0, locals, isGuest = false) as GeneratedPlaybackPlan.MixedQueue
        assertEquals(0, fromA.startIndex)
        assertEquals(listOf("spA", "dlB", "local:20", "spD", "local:30"), fromA.entries.map { it.item.key })

        // Forward traversal visits all 5 in exact order
        val visitedForward = mutableListOf<String>()
        var cursor: Int? = fromA.startIndex
        while (cursor != null) {
            visitedForward += fromA.entryAt(cursor)!!.item.key
            cursor = fromA.nextIndex(cursor)
        }
        assertEquals(listOf("spA", "dlB", "local:20", "spD", "local:30"), visitedForward)

        // Starting from C (index 2) and traversing backward reaches A
        val fromC = GeneratedPlaybackEngine.plan("Mixed Set", items, 2, locals, isGuest = false) as GeneratedPlaybackPlan.MixedQueue
        assertEquals(2, fromC.startIndex)
        val visitedBack = mutableListOf<String>()
        cursor = fromC.startIndex
        while (cursor != null) {
            visitedBack += fromC.entryAt(cursor)!!.item.key
            cursor = fromC.previousIndex(cursor)
        }
        assertEquals(listOf("local:20", "dlB", "spA"), visitedBack)

        // Verify runtime mixed-queue step controller dispatches contiguous runs across Local <-> Spotify boundaries
        val dispatched = mutableListOf<String>()
        var current = fromA.startIndex
        dispatched += "${fromA.entryAt(current)!!.item.key}@runEnd=${GeneratedPlaybackEngine.contiguousRunEnd(fromA, current)}"
        while (GeneratedPlaybackEngine.stepMixedQueue(fromA, current, +1) { nextIdx, entry, runEnd ->
                current = nextIdx
                val engine = if (entry is MixedQueueEntry.Local) "local" else "spotify"
                dispatched += "${entry.item.key}:$engine@runEnd=$runEnd"
            }
        ) { /* step until end */ }
        assertEquals(
            listOf("spA@runEnd=0", "dlB:local@runEnd=2", "local:20:local@runEnd=2", "spD:spotify@runEnd=3", "local:30:local@runEnd=4"),
            dispatched,
        )

        // Verify reverse stepping traverses back across Spotify <-> Local boundaries
        val reversed = mutableListOf<String>()
        while (GeneratedPlaybackEngine.stepMixedQueue(fromA, current, -1) { prevIdx, entry, _ ->
                current = prevIdx
                reversed += entry.item.key
            }
        ) { /* step until start */ }
        assertEquals(listOf("spD", "local:20", "dlB", "spA"), reversed)
    }

    @Test
    fun bug010_signedInDataSaverFiltersRemoteSiblingsToPureLocalQueue() {
        val locA = localItem(1L, "Local A")
        val spB = spItem("spB", "Spotify B")
        val locC = localItem(3L, "Local C")

        val plan = GeneratedPlaybackEngine.plan(
            mixTitle = "Mixed Data Saver",
            tracks = listOf(locA, spB, locC),
            selectedIndex = 0,
            resolvedLocals = listOf(locA.localTrack, null, locC.localTrack),
            isGuest = false,
            dataSaverActive = true,
        ) as GeneratedPlaybackPlan.LocalQueue

        assertEquals(listOf(1L, 3L), plan.tracks.map { it.id })
        assertEquals(0, plan.startIndex)
        assertEquals(listOf("spB"), plan.unavailableKeys)
    }

    @Test
    fun bug011_guestSelectingValidCWithUnavailableBStartsCAndReportsUnavailableB() {
        val locA = localItem(1L, "A")
        val missingB = GeneratedTrackItem("missing:b", "Missing B", "Artist", "", "", spotifyTrackId = "", localTrack = null)
        val locC = localItem(3L, "C")

        val plan = GeneratedPlaybackEngine.plan(
            mixTitle = "Guest Mix",
            tracks = listOf(locA, missingB, locC),
            selectedIndex = 2,
            resolvedLocals = listOf(locA.localTrack, null, locC.localTrack),
            isGuest = true,
        ) as GeneratedPlaybackPlan.LocalQueue

        assertEquals(listOf(1L, 3L), plan.tracks.map { it.id })
        assertEquals(1, plan.startIndex)
        assertEquals(listOf("missing:b"), plan.unavailableKeys)
    }

    @Test
    fun bug013_sameTitleDifferentOrderDoesNotHijackActiveSession() {
        GeneratedSessionTracker.clear()
        val rev1 = GeneratedSessionTracker.computeRevision("Daily Mix 1", listOf("a", "b", "c"))
        GeneratedSessionTracker.markStarted("Daily Mix 1", rev1)

        assertTrue(
            GeneratedSessionTracker.isRevisionActive(
                mixTitle = "Daily Mix 1",
                orderedKeys = listOf("a", "b", "c"),
                isLocalActive = false,
                localContextName = "",
                nowPlayingContextUri = "spotify:track:a",
                nowPlayingContextName = "Daily Mix 1",
                knownContextName = { "Daily Mix 1" },
            ),
        )
        assertFalse(
            "New revision with same title but different order must offer Play, not Pause/Resume",
            GeneratedSessionTracker.isRevisionActive(
                mixTitle = "Daily Mix 1",
                orderedKeys = listOf("c", "b", "a"),
                isLocalActive = false,
                localContextName = "",
                nowPlayingContextUri = "spotify:track:a",
                nowPlayingContextName = "Daily Mix 1",
                knownContextName = { "Daily Mix 1" },
            ),
        )
        GeneratedSessionTracker.clear()
    }

    @Test
    fun bug041_dataSaverBlocksRemotePlayExplicitlyWhileAllowingLocalFiles() {
        val sp = spItem("sp1")
        val loc = localItem(5L)

        val blocked = GeneratedPlaybackEngine.plan(
            mixTitle = "Remote Mix",
            tracks = listOf(sp),
            selectedIndex = 0,
            resolvedLocals = listOf(null),
            isGuest = false,
            dataSaverActive = true,
        )
        assertEquals(GeneratedPlaybackPlan.Unavailable(UnavailableReason.DATA_SAVER_BLOCKED), blocked)

        val localAllowed = GeneratedPlaybackEngine.plan(
            mixTitle = "Local Mix",
            tracks = listOf(loc),
            selectedIndex = 0,
            resolvedLocals = listOf(loc.localTrack),
            isGuest = false,
            dataSaverActive = true,
        )
        assertTrue(localAllowed is GeneratedPlaybackPlan.LocalQueue)
    }

    @Test
    fun bug013_shuffledMixKeepsCanonicalRevisionActiveAndClearResetsStateFlow() {
        GeneratedSessionTracker.clear()
        val canonicalKeys = listOf("a", "b", "c")
        val shuffledItems = listOf(spItem("c"), spItem("a"), spItem("b"))
        val shuffledPlan = GeneratedPlaybackEngine.plan(
            mixTitle = "Daily Mix 1",
            tracks = shuffledItems,
            selectedIndex = 0,
            resolvedLocals = listOf(null, null, null),
            isGuest = false,
            canonicalRevisionKeys = canonicalKeys,
        ) as GeneratedPlaybackPlan.SpotifyQueue

        GeneratedSessionTracker.markStarted("Daily Mix 1", shuffledPlan.sessionRevision)
        assertEquals(shuffledPlan.sessionRevision, GeneratedSessionTracker.activeRevisionState.value)
        assertTrue(
            "Shuffled Daily Mix must still match the screen's canonical track revision",
            GeneratedSessionTracker.isRevisionActive(
                mixTitle = "Daily Mix 1",
                orderedKeys = canonicalKeys,
                isLocalActive = false,
                localContextName = "",
                nowPlayingContextUri = "spotify:track:c",
                nowPlayingContextName = "Daily Mix 1",
                knownContextName = { "Daily Mix 1" },
            ),
        )

        GeneratedSessionTracker.clear()
        assertNull(GeneratedSessionTracker.activeRevisionState.value)
    }

    @Test
    fun bug041_awaitStartupAckResolvesStartedCancelledTimedOutAndFailed() = runBlocking {
        // 1. Confirmed startup resolves to Started
        var polls = 0
        val started = GeneratedPlaybackEngine.awaitStartupAck(
            sessionRevision = "rev1",
            engine = "spotify",
            isCurrent = { true },
            isConfirmed = { ++polls >= 2 },
            timeoutMs = 200L,
            pollIntervalMs = 5L,
        )
        assertEquals(PlaybackStartResult.Started("rev1", "spotify"), started)

        // 2. Superseded by newer tap resolves immediately to Cancelled
        var current = true
        var cancelPolls = 0
        val cancelled = GeneratedPlaybackEngine.awaitStartupAck(
            sessionRevision = "rev1",
            engine = "spotify",
            isCurrent = {
                if (++cancelPolls >= 2) current = false
                current
            },
            isConfirmed = { false },
            timeoutMs = 200L,
            pollIntervalMs = 5L,
        )
        assertEquals(PlaybackStartResult.Cancelled, cancelled)

        // 3. Unconfirmed playback resolves cleanly to TimedOut within bounded timeout
        val timedOut = GeneratedPlaybackEngine.awaitStartupAck(
            sessionRevision = "rev1",
            engine = "spotify",
            isCurrent = { true },
            isConfirmed = { false },
            timeoutMs = 25L,
            pollIntervalMs = 5L,
        )
        assertEquals(PlaybackStartResult.TimedOut("spotify"), timedOut)

        // 4. Reported player failure resolves immediately to Failed
        val failed = GeneratedPlaybackEngine.awaitStartupAck(
            sessionRevision = "rev1",
            engine = "local",
            isCurrent = { true },
            isConfirmed = { false },
            failureMessage = { "Audio sink error" },
            timeoutMs = 200L,
            pollIntervalMs = 5L,
        )
        assertEquals(PlaybackStartResult.Failed("Audio sink error"), failed)
    }

    private class RecordingTransport : GeneratedPlaybackTransport {
        data class LocalCall(val tracks: List<LocalTrack>, val startIndex: Int, val mixTitle: String)
        data class SpotifyCall(
            val selectedUrl: String,
            val contextUri: String,
            val order: List<String>,
            val songs: List<SongsModel>,
            val mixTitle: String,
        )

        val localCalls = mutableListOf<LocalCall>()
        val spotifyCalls = mutableListOf<SpotifyCall>()
        var playing = false
        var positionMs = 0L
        var activeUrl: String = ""
        var activeContext: String = ""

        override fun playLocal(tracks: List<LocalTrack>, startIndex: Int, mixTitle: String) {
            localCalls += LocalCall(tracks, startIndex, mixTitle)
            activeUrl = "local:${tracks[startIndex].id}"
            activeContext = mixTitle
            playing = true
            positionMs = 0L
        }

        override fun isLocalConfirmed(mixTitle: String): Boolean = playing && activeContext == mixTitle

        override fun playSpotify(
            context: android.content.Context?,
            selectedUrl: String,
            contextUri: String,
            order: List<String>,
            songs: List<SongsModel>,
            mixTitle: String,
        ) {
            require(contextUri.startsWith("spotify:track:")) {
                "Injected fault oracle: Spotify contextUri must never be synthetic: $contextUri"
            }
            spotifyCalls += SpotifyCall(selectedUrl, contextUri, order, songs, mixTitle)
            activeUrl = selectedUrl
            activeContext = mixTitle
            playing = true
            positionMs = 0L
        }

        override fun isSpotifyConfirmed(selectedUrl: String, mixTitle: String): Boolean =
            playing && activeUrl == selectedUrl && activeContext == mixTitle

        fun tick(deltaMs: Long) {
            if (playing) positionMs += deltaMs
        }

        fun pause() {
            playing = false
        }

        fun resume() {
            playing = true
        }
    }

    @Test
    fun tcReg003A_recordingTransportStartsRow3AdvancesPositionPauseFreezesResumeContinues() = runBlocking {
        GeneratedSessionTracker.clear()
        try {
            val transport = RecordingTransport()
            val items = listOf(spItem("row1"), spItem("row2"), spItem("row3"), spItem("row4"))

            val result = GeneratedPlaybackEngine.playWithTransport(
                context = null,
                mixTitle = "Daily Mix 1",
                tracks = items,
                startIndex = 2, // Row 3 (1-based)
                shuffle = false,
                isGuest = false,
                dataSaverActive = false,
                resolveTracks = { List(it.size) { null } },
                transport = transport,
                mainDispatcher = Dispatchers.Unconfined,
                ackTimeoutMs = 200L,
                ackPollIntervalMs = 5L,
            )

            assertTrue("Expected Started, got $result", result is PlaybackStartResult.Started)
            assertEquals(1, transport.spotifyCalls.size)
            val call = transport.spotifyCalls.single()
            assertEquals("spotify:track:row3", call.selectedUrl)
            assertEquals("spotify:track:row3", call.contextUri)
            assertEquals(
                listOf("spotify:track:row1", "spotify:track:row2", "spotify:track:row3", "spotify:track:row4"),
                call.order,
            )
            assertTrue(transport.playing)
            transport.tick(4_500L)
            assertEquals(4_500L, transport.positionMs)
            transport.pause()
            transport.tick(3_000L)
            assertEquals("Pause must freeze playback position", 4_500L, transport.positionMs)
            transport.resume()
            transport.tick(2_000L)
            assertEquals("Resume must continue advancing from frozen position", 6_500L, transport.positionMs)

            // Guest / local mode row 3 start with the same recording transport
            val localTracks = listOf(local(1L), local(2L), local(3L), local(4L))
            val localItems = localTracks.map { localItem(it.id, it.title) }
            val localRes = GeneratedPlaybackEngine.playWithTransport(
                context = null,
                mixTitle = "Guest Mix",
                tracks = localItems,
                startIndex = 2,
                shuffle = false,
                isGuest = true,
                dataSaverActive = false,
                resolveTracks = { localTracks },
                transport = transport,
                mainDispatcher = Dispatchers.Unconfined,
                ackTimeoutMs = 200L,
                ackPollIntervalMs = 5L,
            )
            assertTrue("Expected local Started, got $localRes", localRes is PlaybackStartResult.Started)
            assertEquals(1, transport.localCalls.size)
            assertEquals(2, transport.localCalls.single().startIndex)
            assertEquals(listOf(1L, 2L, 3L, 4L), transport.localCalls.single().tracks.map { it.id })
        } finally {
            GeneratedSessionTracker.clear()
        }
    }

    @Test
    fun tcReg003_fallbackSkipsUnavailableSiblingButBlocksUnavailableSelectedRow() = runBlocking {
        GeneratedSessionTracker.clear()
        try {
            val transport = RecordingTransport()
            val loc1 = localItem(1L, "Row 1")
            val missing2 = GeneratedTrackItem("missing:2", "Missing 2", "Artist", "", "", spotifyTrackId = "", localTrack = null)
            val loc3 = localItem(3L, "Row 3")
            val items = listOf(loc1, missing2, loc3)

            // Selecting unavailable row 2 must NOT fall back to row 1 and must not invoke transport.
            val unavailable = GeneratedPlaybackEngine.playWithTransport(
                context = null,
                mixTitle = "Fallback Mix",
                tracks = items,
                startIndex = 1,
                isGuest = true,
                resolveTracks = { listOf(loc1.localTrack, null, loc3.localTrack) },
                transport = transport,
                mainDispatcher = Dispatchers.Unconfined,
                ackTimeoutMs = 200L,
                ackPollIntervalMs = 5L,
            )
            assertEquals(PlaybackStartResult.Unavailable(UnavailableReason.SELECTION_UNAVAILABLE), unavailable)
            assertEquals(0, transport.localCalls.size)

            // Selecting available row 3 with unavailable sibling row 2 starts row 3 at mapped index 1.
            val started = GeneratedPlaybackEngine.playWithTransport(
                context = null,
                mixTitle = "Fallback Mix",
                tracks = items,
                startIndex = 2,
                isGuest = true,
                resolveTracks = { listOf(loc1.localTrack, null, loc3.localTrack) },
                transport = transport,
                mainDispatcher = Dispatchers.Unconfined,
                ackTimeoutMs = 200L,
                ackPollIntervalMs = 5L,
            )
            assertTrue(started is PlaybackStartResult.Started)
            assertEquals(1, transport.localCalls.size)
            assertEquals(listOf(1L, 3L), transport.localCalls.single().tracks.map { it.id })
            assertEquals(1, transport.localCalls.single().startIndex)
        } finally {
            GeneratedSessionTracker.clear()
        }
    }

    @Test
    fun tcReg003_rapidTapsSupersedeEarlierInFlightResolversAndStartOnlyFinalRow() = runBlocking {
        GeneratedSessionTracker.clear()
        try {
            val transport = RecordingTransport()
            val items = listOf(spItem("row1"), spItem("row2"), spItem("row3"))
            val gates = List(3) { CompletableDeferred<Unit>() }

            val d0 = async {
                GeneratedPlaybackEngine.playWithTransport(
                    context = null,
                    mixTitle = "Rapid Mix",
                    tracks = items,
                    startIndex = 0,
                    isGuest = false,
                    resolveTracks = { gates[0].await(); listOf(null, null, null) },
                    transport = transport,
                    mainDispatcher = Dispatchers.Unconfined,
                    ackTimeoutMs = 200L,
                    ackPollIntervalMs = 5L,
                )
            }
            yield()
            val d1 = async {
                GeneratedPlaybackEngine.playWithTransport(
                    context = null,
                    mixTitle = "Rapid Mix",
                    tracks = items,
                    startIndex = 1,
                    isGuest = false,
                    resolveTracks = { gates[1].await(); listOf(null, null, null) },
                    transport = transport,
                    mainDispatcher = Dispatchers.Unconfined,
                    ackTimeoutMs = 200L,
                    ackPollIntervalMs = 5L,
                )
            }
            yield()
            val d2 = async {
                GeneratedPlaybackEngine.playWithTransport(
                    context = null,
                    mixTitle = "Rapid Mix",
                    tracks = items,
                    startIndex = 2,
                    isGuest = false,
                    resolveTracks = { gates[2].await(); listOf(null, null, null) },
                    transport = transport,
                    mainDispatcher = Dispatchers.Unconfined,
                    ackTimeoutMs = 200L,
                    ackPollIntervalMs = 5L,
                )
            }
            yield()

            // Complete out of order: final tap finishes first, then earlier stale resolvers complete.
            gates[2].complete(Unit)
            gates[0].complete(Unit)
            gates[1].complete(Unit)

            assertEquals(PlaybackStartResult.Cancelled, d0.await())
            assertEquals(PlaybackStartResult.Cancelled, d1.await())
            assertTrue(d2.await() is PlaybackStartResult.Started)
            assertEquals(1, transport.spotifyCalls.size)
            assertEquals("spotify:track:row3", transport.spotifyCalls.single().selectedUrl)
        } finally {
            GeneratedSessionTracker.clear()
        }
    }

    @Test
    fun tcReg003B_cancelWhileAwaitingResolverAndDisposedScreenCausesZeroLateStart() = runBlocking {
        GeneratedSessionTracker.clear()
        try {
            val transport = RecordingTransport()
            val items = listOf(spItem("row1"), spItem("row2"), spItem("row3"))

            // Case 1: Coroutine cancelled while awaiting resolver (e.g. Back / onDispose)
            val cancelGate = CompletableDeferred<Unit>()
            var caughtCancellation = false
            val job = launch {
                try {
                    GeneratedPlaybackEngine.playWithTransport(
                        context = null,
                        mixTitle = "Disposed Mix",
                        tracks = items,
                        startIndex = 2,
                        isGuest = false,
                        resolveTracks = { cancelGate.await(); listOf(null, null, null) },
                        transport = transport,
                        mainDispatcher = Dispatchers.Unconfined,
                        ackTimeoutMs = 200L,
                        ackPollIntervalMs = 5L,
                    )
                } catch (_: CancellationException) {
                    caughtCancellation = true
                }
            }
            yield()
            job.cancel()
            cancelGate.complete(Unit)
            job.join()

            assertTrue("Expected CancellationException when cancelled while awaiting resolver", caughtCancellation)
            assertEquals("No late Spotify start after cancel", 0, transport.spotifyCalls.size)
            assertEquals("No late Local start after cancel", 0, transport.localCalls.size)
            assertNull("Session tracker must not be mutated on cancelled play", GeneratedSessionTracker.activeRevision)

            // Case 2: Screen marked inactive (Back exit transition) before slow resolver finishes
            var screenActive = true
            val exitGate = CompletableDeferred<Unit>()
            val deferred = async {
                GeneratedPlaybackEngine.playWithTransport(
                    context = null,
                    mixTitle = "Exiting Mix",
                    tracks = items,
                    startIndex = 2,
                    isGuest = false,
                    isScreenActive = { screenActive },
                    resolveTracks = { exitGate.await(); listOf(null, null, null) },
                    transport = transport,
                    mainDispatcher = Dispatchers.Unconfined,
                    ackTimeoutMs = 200L,
                    ackPollIntervalMs = 5L,
                )
            }
            yield()
            screenActive = false
            exitGate.complete(Unit)
            assertEquals(PlaybackStartResult.Cancelled, deferred.await())
            assertEquals("Disposed/exiting screen must never start playback late", 0, transport.spotifyCalls.size)
            assertNull(GeneratedSessionTracker.activeRevision)

            // Case 3: Cancelling Screen A's earlier play request while Screen B's newer request is suspended
            // must NOT invalidate Screen B's token.
            val screenAGate = CompletableDeferred<Unit>()
            val screenBGate = CompletableDeferred<Unit>()
            val jobA = launch {
                GeneratedPlaybackEngine.playWithTransport(
                    context = null,
                    mixTitle = "Screen A Mix",
                    tracks = items,
                    startIndex = 0,
                    isGuest = false,
                    resolveTracks = { screenAGate.await(); listOf(null, null, null) },
                    transport = transport,
                    mainDispatcher = Dispatchers.Unconfined,
                    ackTimeoutMs = 200L,
                    ackPollIntervalMs = 5L,
                )
            }
            yield()
            val deferredB = async {
                GeneratedPlaybackEngine.playWithTransport(
                    context = null,
                    mixTitle = "Screen B Mix",
                    tracks = items,
                    startIndex = 2,
                    isGuest = false,
                    resolveTracks = { screenBGate.await(); listOf(null, null, null) },
                    transport = transport,
                    mainDispatcher = Dispatchers.Unconfined,
                    ackTimeoutMs = 200L,
                    ackPollIntervalMs = 5L,
                )
            }
            yield()
            jobA.cancel()
            screenAGate.complete(Unit)
            jobA.join()
            screenBGate.complete(Unit)

            assertTrue("Newer Screen B request must still start after Screen A cancels", deferredB.await() is PlaybackStartResult.Started)
            assertEquals(1, transport.spotifyCalls.size)
            assertEquals("spotify:track:row3", transport.spotifyCalls.single().selectedUrl)
        } finally {
            GeneratedSessionTracker.clear()
        }
    }
}
