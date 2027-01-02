package com.music.spotui.data.ai

import android.net.Uri
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalTrack
import kotlinx.coroutines.runBlocking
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
    fun startupNeedsMatchingPlayingMediaAndLiveSession() {
        val engine = GeneratedPlaybackEngine
        assertFalse(engine.matchesPlayback("a", "a", false))
        assertFalse(engine.matchesPlayback("a", "b", true))
        assertFalse(engine.matchesPlayback("a", null, true))
        assertTrue(engine.matchesPlayback("a", "a", true))
        GeneratedSessionTracker.clear()
        assertFalse(GeneratedSessionTracker.isRevisionActive("mix", listOf("a"), true, "mix", "", "") { "" })
    }

    @Test
    fun automaticTransitionsDriveBothDirectionsAndOnlyBridgeCompletedRuns() {
        val tracks = listOf(localItem(1), localItem(2), spItem("c"), spItem("d"), localItem(5))
        val plan = GeneratedPlaybackEngine.plan(
            "mix", tracks, 0, tracks.map { it.localTrack }, false,
        ) as GeneratedPlaybackPlan.MixedQueue
        val tracker = GeneratedSessionTracker
        val engine = GeneratedPlaybackEngine
        try {
            engine.beginRun(engine.nextRequest())
            tracker.markStarted("mix", plan.sessionRevision, plan, 0, 1)
            tracker.onLocalTransition(1, local(2))
            assertEquals(1, tracker.activeMixedIndex)
            assertEquals(2, plan.nextIndex(tracker.activeMixedIndex))
            assertEquals(0, plan.previousIndex(tracker.activeMixedIndex))
            tracker.onLocalTransition(0, local(99))
            assertEquals(1, tracker.activeMixedIndex)
            tracker.markStarted("mix", plan.sessionRevision, plan, 2, 3)
            engine.onSpotifyState("spotify:track:d", false, true)
            assertEquals(2, tracker.activeMixedIndex)
            engine.onSpotifyState("spotify:track:d", false, false)
            assertEquals(3, tracker.activeMixedIndex)
            assertEquals(4, plan.nextIndex(tracker.activeMixedIndex))
            assertEquals(2, plan.previousIndex(tracker.activeMixedIndex))
            val last = "spotify:track:d"
            assertNull(engine.spotifyBoundary(last, last, true, 9000, 10000, 10000, false))
            val token = requireNotNull(engine.spotifyBoundary(last, "", true, 0, 10000, 10000, false))
            assertEquals(token, engine.spotifyBoundary(last, last, true, 10000, 10000, 10000, false))
            assertEquals(listOf(last), engine.remainingSpotifyRun("d")?.map { it.url })
            val pending = engine.nextRequest()
            assertEquals(token, engine.sessionToken())
            assertTrue(engine.currentRequest(token))
            assertEquals(token, engine.spotifyBoundary(last, "", true, 0, 10000, 10000, false))
            engine.beginRun(pending)
            assertFalse(engine.currentRequest(token))
            engine.cancelSession()
            assertNull(engine.sessionToken())
            assertNull(engine.spotifyBoundary(last, "", true, 0, 10000, 10000, false))
            engine.cancelSession()
            assertNull(tracker.activeMixedPlan)
            assertFalse(engine.currentRequest(token))
        } finally {
            engine.cancelSession()
        }
    }

    @Test
    fun automaticTransitionAndTimeoutPreservePendingSelectionButLogoutCancelsIt() {
        val engine = GeneratedPlaybackEngine
        try {
            val first = engine.nextRequest()
            val playing = requireNotNull(engine.beginRun(first))
            val pending = engine.nextRequest()
            assertNull(engine.beginRun(first))
            val continuation = requireNotNull(engine.beginRun(pending))
            assertFalse(engine.currentRequest(playing))
            assertTrue(engine.currentRequest(continuation))
            engine.endRun()
            assertNull(engine.sessionToken())
            assertTrue(engine.beginRun(pending) != null)
            engine.cancelSession()
            assertNull(engine.beginRun(pending))
        } finally {
            engine.cancelSession()
        }
    }

    @Test
    fun slicedExtensionRunUsesSongIdentityForCursor() {
        val tracks = listOf(spItem("a"), spItem("b"), spItem("c"), localItem(1))
        val plan = GeneratedPlaybackEngine.plan(
            "resume", tracks, 0, tracks.map { it.localTrack }, false,
        ) as GeneratedPlaybackPlan.MixedQueue
        val tracker = GeneratedSessionTracker
        try {
            tracker.markStarted("resume", plan.sessionRevision, plan, 0, 2)
            tracker.onSpotifyTransition("spotify:track:b")
            val songs = requireNotNull(GeneratedPlaybackEngine.remainingSpotifyRun("b"))
            tracker.onLocalTransition(1, local(99)) { songs.last().spotifyTrackId }
            assertEquals(2, tracker.activeMixedIndex)
        } finally {
            tracker.clear()
        }
    }

    @Test
    fun repeatedSpotifyOccurrenceStartsANewNativeRun() {
        val tracks = listOf(spItem("a"), spItem("b"), spItem("a"), localItem(1))
        val plan = GeneratedPlaybackEngine.plan(
            "repeat", tracks, 0, tracks.map { it.localTrack }, false,
        ) as GeneratedPlaybackPlan.MixedQueue
        assertEquals(1, GeneratedPlaybackEngine.contiguousRunEnd(plan, 0))
        assertEquals(2, GeneratedPlaybackEngine.contiguousRunEnd(plan, 2))
    }

    @Test
    fun spotifyOnlyQueueRetainsUnavailableSiblingKeys() {
        val missing = localItem(2).copy(localTrack = null)
        val plan = GeneratedPlaybackEngine.plan(
            "mix", listOf(spItem("a"), missing, spItem("c")), 2, listOf(null, null, null), false,
        ) as GeneratedPlaybackPlan.SpotifyQueue
        assertEquals(listOf(missing.key), plan.unavailableKeys)
        assertEquals("spotify:track:c", plan.selected.url)
    }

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
}
