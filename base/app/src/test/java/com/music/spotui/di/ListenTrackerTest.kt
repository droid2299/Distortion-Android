package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTrackerTest {
    private fun song(id: Int, title: String) = SongsModel(
        id = id,
        title = title,
        album = "Album $id",
        singer = "Artist $id",
        coverUri = "",
        url = "spotify:track:id$id",
        spotifyTrackId = "id$id",
    )

    @Test
    fun accumulatesOnlyPlayingTimeAndFlushesOnTrackOrModeChange() {
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        val recorded = mutableListOf<Pair<ListenHistory.Listen, Boolean>>()
        val tracker = ListenTracker(
            elapsedRealtime = { elapsed },
            currentTimeMillis = { wall },
            onRecord = { listen, guest -> recorded += listen to guest },
        )

        val first = song(1, "Track One")
        val second = song(2, "Track Two")

        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 20_000L
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        // Paused for 60s: must not count toward playedMs.
        elapsed += 60_000L
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 15_000L
        // Switch track -> flushes Track One with 35s played.
        wall += 95_000L
        tracker.update("spotify:track:2", second, ListenHistory.Source.DOWNLOAD, isPlaying = true, isGuest = false)

        assertEquals(1, recorded.size)
        assertEquals("Track One", recorded[0].first.title)
        assertEquals(35_000L, recorded[0].first.playedMs)
        assertEquals(ListenHistory.Source.SPOTIFY, recorded[0].first.source)
        assertFalse(recorded[0].second)

        // Switching from account to guest flushes Track Two under account, then starts guest listen.
        elapsed += 40_000L
        tracker.update("spotify:track:2", second, ListenHistory.Source.DOWNLOAD, isPlaying = true, isGuest = true)
        assertEquals(2, recorded.size)
        assertEquals("Track Two", recorded[1].first.title)
        assertEquals(40_000L, recorded[1].first.playedMs)
        assertFalse(recorded[1].second)

        elapsed += 32_000L
        tracker.update("", null, ListenHistory.Source.LOCAL, isPlaying = false, isGuest = true)
        assertEquals(3, recorded.size)
        assertEquals(32_000L, recorded[2].first.playedMs)
        assertTrue(recorded[2].second)
    }

    @Test
    fun flushesEligibleListenOnPauseWithoutDoubleCountingOnResumeOrTrackSwitch() {
        var elapsed = 5_000L
        var wall = 1_700_000_000_000L
        val recorded = mutableListOf<Pair<ListenHistory.Listen, Boolean>>()
        val tracker = ListenTracker(
            elapsedRealtime = { elapsed },
            currentTimeMillis = { wall },
            onRecord = { listen, guest -> recorded += listen to guest },
        )

        val first = song(1, "Last Track")
        val second = song(2, "Next Track")

        // Play for 20s and pause -> under 30s threshold, must NOT flush yet.
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 20_000L
        wall += 20_000L
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        assertEquals(0, recorded.size)

        // Resume and play 15s more (total 35s), then pause -> flushes 35s checkpoint immediately so process kill won't lose it.
        elapsed += 10_000L
        wall += 10_000L
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 15_000L
        wall += 15_000L
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        assertEquals(1, recorded.size)
        assertEquals("Last Track", recorded[0].first.title)
        assertEquals(35_000L, recorded[0].first.playedMs)
        assertEquals(1_700_000_000_000L, recorded[0].first.atMs)
        assertTrue(recorded[0].first.occurrenceId.isNotBlank())

        // Resume same track for 45s, pause again, and switch tracks -> emits cumulative 80s update
        // for the SAME occurrenceId and original timestamp, and folding produces 1 record of 80000ms.
        elapsed += 5_000L
        wall += 5_000L
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 45_000L
        wall += 45_000L
        tracker.update("spotify:track:1", first, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        tracker.update("spotify:track:2", second, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        assertEquals(2, recorded.size)
        assertEquals(recorded[0].first.occurrenceId, recorded[1].first.occurrenceId)
        assertEquals(1_700_000_000_000L, recorded[1].first.atMs)
        assertEquals(80_000L, recorded[1].first.playedMs)

        val folded = ListenHistory.foldByOccurrence(recorded.map { it.first })
        assertEquals(1, folded.size)
        assertEquals(80_000L, folded.single().playedMs)
        assertEquals(1_700_000_000_000L, folded.single().atMs)
    }

    @Test
    fun sealBeforeAccountSwitchFlushesEligibleListenRetiresLateCallbacksAndResetsTimebase() {
        var elapsed = 10_000L
        var wall = 1_700_000_000_000L
        var generation = 1L
        var owner: String? = "acct-a"
        val recorded = mutableListOf<Triple<ListenHistory.Listen, Boolean, String?>>()
        val tracker = ListenTracker(
            elapsedRealtime = { elapsed },
            currentTimeMillis = { wall },
            currentGeneration = { generation },
            currentOwnerKey = { owner },
            requireVerifiedOwner = true,
            onRecordForOwner = { listen, guest, ownerKey ->
                recorded += Triple(listen, guest, ownerKey)
            },
        )

        val trackA = song(1, "Account A Track")
        val trackB = song(2, "Account B Track")

        // Play A for 42s with NO pause callback before switching directly to B.
        tracker.update("spotify:track:a", trackA, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 42_000L
        wall += 42_000L

        // Seal retiring generation 1 before parking A.
        val leavingGen = generation
        generation++
        tracker.seal(retiredGeneration = leavingGen, flushEligible = true, fallbackOwnerKey = "acct-a")

        assertEquals(1, recorded.size)
        assertEquals("Account A Track", recorded[0].first.title)
        assertEquals(42_000L, recorded[0].first.playedMs)
        assertEquals("acct-a", recorded[0].third)

        // Late callback from retired generation 1 must be discarded completely.
        elapsed += 120_000L
        tracker.update(
            "spotify:track:a",
            trackA,
            ListenHistory.Source.SPOTIFY,
            isPlaying = false,
            isGuest = false,
            generation = leavingGen,
            ownerKey = "acct-a",
        )
        assertEquals(1, recorded.size)

        // Start B on generation 2: B starts at zero and receives nothing from A.
        owner = "acct-b"
        tracker.update("spotify:track:b", trackB, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 10_000L
        tracker.update("spotify:track:b", trackB, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        assertEquals(1, recorded.size)

        // Blank owner is never authorization when verified owner is required.
        owner = ""
        tracker.update("spotify:track:anon", song(3, "Anon Track"), ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 40_000L
        tracker.update("spotify:track:anon", song(3, "Anon Track"), ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        assertEquals(1, recorded.size)
    }

    @Test
    fun forgetDuringInFlightFlushDrainsWriteCancelsPendingAndResetsSameUriForNextAccount() {
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        var generation = 1L
        var owner: String? = "acct-a"

        val flushEntered = java.util.concurrent.CountDownLatch(1)
        val allowFlushToFinish = java.util.concurrent.CountDownLatch(1)
        val flushFinishedBeforeClear = java.util.concurrent.atomic.AtomicBoolean(false)
        val clearExecuted = java.util.concurrent.atomic.AtomicBoolean(false)
        val recorded = java.util.Collections.synchronizedList(mutableListOf<Triple<ListenHistory.Listen, Boolean, String?>>())

        val tracker = ListenTracker(
            elapsedRealtime = { elapsed },
            currentTimeMillis = { wall },
            currentGeneration = { generation },
            currentOwnerKey = { owner },
            requireVerifiedOwner = true,
            onRecordForOwner = { listen, guest, ownerKey ->
                if (ownerKey == "acct-a") {
                    flushEntered.countDown()
                    allowFlushToFinish.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    if (!clearExecuted.get()) flushFinishedBeforeClear.set(true)
                }
                recorded += Triple(listen, guest, ownerKey)
            },
        )

        val sharedTrack = song(9, "Shared URI Track")
        tracker.update("spotify:track:shared", sharedTrack, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 42_000L

        // Start a pending flush for A on a background thread (pause triggers flush).
        val bgFlush = Thread {
            tracker.update("spotify:track:shared", sharedTrack, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        }
        bgFlush.start()
        assertTrue(flushEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))

        // Concurrently run forget A: seal(flushEligible = false) MUST drain the in-flight write
        // before clear runs so the write cannot resurrect A after clear.
        val sealFinished = java.util.concurrent.CountDownLatch(1)
        val forgetThread = Thread {
            val leavingGen = generation
            generation++
            tracker.seal(retiredGeneration = leavingGen, flushEligible = false, fallbackOwnerKey = "acct-a")
            clearExecuted.set(true)
            recorded.removeAll { it.third == "acct-a" }
            sealFinished.countDown()
        }
        forgetThread.start()

        // While in-flight write is still blocked, seal must not have completed yet.
        assertFalse(sealFinished.await(150, java.util.concurrent.TimeUnit.MILLISECONDS))
        allowFlushToFinish.countDown()
        assertTrue(sealFinished.await(5, java.util.concurrent.TimeUnit.SECONDS))
        bgFlush.join(5_000)
        forgetThread.join(5_000)

        assertTrue("In-flight write must drain before clear executes", flushFinishedBeforeClear.get())
        assertTrue("No A listens may survive forget", recorded.none { it.third == "acct-a" })

        // Account B reuses the EXACT SAME URI: timebase must start at zero (10s is ineligible).
        owner = "acct-b"
        elapsed += 60_000L
        tracker.update("spotify:track:shared", sharedTrack, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 10_000L
        tracker.update("spotify:track:shared", sharedTrack, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        assertEquals(0, recorded.size)

        // Playing 35s in B records only B's 35s listen.
        elapsed += 5_000L
        tracker.update("spotify:track:shared", sharedTrack, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
        elapsed += 25_000L
        tracker.update("spotify:track:shared", sharedTrack, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
        assertEquals(1, recorded.size)
        assertEquals("acct-b", recorded[0].third)
        assertEquals(35_000L, recorded[0].first.playedMs)
    }

    @Test
    fun sealDrainsOrCancelsQueuedFlushEvenWhenUpdatePausesBeforeDrain() {
        // Part 1: flushEligible = true (account switch) drains flush queued before stateLock release.
        run {
            var elapsed = 1_000L
            val generation = 1L
            val enteredPause = java.util.concurrent.CountDownLatch(1)
            val releasePause = java.util.concurrent.CountDownLatch(1)
            val recorded = java.util.Collections.synchronizedList(mutableListOf<Triple<ListenHistory.Listen, Boolean, String?>>())
            val tracker = ListenTracker(
                elapsedRealtime = { elapsed },
                currentTimeMillis = { 1_700_000_000_000L },
                currentGeneration = { generation },
                currentOwnerKey = { "acct-a" },
                requireVerifiedOwner = true,
                onRecordForOwner = { listen, guest, ownerKey ->
                    recorded += Triple(listen, guest, ownerKey)
                },
            )
            val trackA = song(11, "Queued Switch Track")
            tracker.update("spotify:track:q1", trackA, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
            elapsed += 42_000L
            tracker.onBeforeDrainForTest = {
                enteredPause.countDown()
                releasePause.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            val bgUpdate = Thread {
                tracker.update("spotify:track:q1", trackA, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
            }
            bgUpdate.start()
            assertTrue(enteredPause.await(5, java.util.concurrent.TimeUnit.SECONDS))

            // seal(flushEligible = true) must drain the queued flush BEFORE returning (and before park runs).
            tracker.seal(retiredGeneration = generation, flushEligible = true, fallbackOwnerKey = "acct-a")
            assertEquals(1, recorded.size)
            assertEquals("Queued Switch Track", recorded[0].first.title)
            assertEquals(42_000L, recorded[0].first.playedMs)
            assertEquals("acct-a", recorded[0].third)

            // Resuming bgUpdate must not duplicate the write.
            releasePause.countDown()
            bgUpdate.join(5_000)
            assertEquals(1, recorded.size)
        }

        // Part 2: flushEligible = false (forget) cancels flush queued before stateLock release.
        run {
            var elapsed = 1_000L
            val generation = 1L
            val enteredPause = java.util.concurrent.CountDownLatch(1)
            val releasePause = java.util.concurrent.CountDownLatch(1)
            val recorded = java.util.Collections.synchronizedList(mutableListOf<Triple<ListenHistory.Listen, Boolean, String?>>())
            val tracker = ListenTracker(
                elapsedRealtime = { elapsed },
                currentTimeMillis = { 1_700_000_000_000L },
                currentGeneration = { generation },
                currentOwnerKey = { "acct-a" },
                requireVerifiedOwner = true,
                onRecordForOwner = { listen, guest, ownerKey ->
                    recorded += Triple(listen, guest, ownerKey)
                },
            )
            val trackA = song(12, "Queued Forget Track")
            tracker.update("spotify:track:q2", trackA, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = false)
            elapsed += 42_000L
            tracker.onBeforeDrainForTest = {
                enteredPause.countDown()
                releasePause.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            val bgUpdate = Thread {
                tracker.update("spotify:track:q2", trackA, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = false)
            }
            bgUpdate.start()
            assertTrue(enteredPause.await(5, java.util.concurrent.TimeUnit.SECONDS))

            tracker.seal(retiredGeneration = generation, flushEligible = false, fallbackOwnerKey = "acct-a")
            assertEquals(0, recorded.size)

            releasePause.countDown()
            bgUpdate.join(5_000)
            assertEquals(0, recorded.size)
        }
    }

    @Test
    fun startsPausedCapturesFirstPlayTimestampAndMidSongBufferingPreservesOccurrence() {
        var elapsed = 1_000L
        var wall = 1_750_000_000_000L
        val recorded = mutableListOf<ListenHistory.Listen>()
        val tracker = ListenTracker(
            elapsedRealtime = { elapsed },
            currentTimeMillis = { wall },
            onRecord = { listen, _ -> recorded += listen },
        )
        val track = song(33, "Buffered Song")

        // Loaded paused for 60s before user presses Play -> paused time ignored and startedAtMs not set yet.
        tracker.update("spotify:track:33", track, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = true)
        elapsed += 60_000L
        wall += 60_000L
        val playStartWall = wall

        // User presses Play -> plays 35s, then mid-song buffering sets isPlaying = false for 12s.
        tracker.update("spotify:track:33", track, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
        elapsed += 35_000L
        wall += 35_000L
        tracker.update("spotify:track:33", track, ListenHistory.Source.SPOTIFY, isPlaying = false, isGuest = true)
        assertEquals(1, recorded.size)
        assertEquals(35_000L, recorded[0].playedMs)
        assertEquals(playStartWall, recorded[0].atMs)

        // Buffering lasts 12s (must not count), then playback resumes for 25s and finishes on track change.
        elapsed += 12_000L
        wall += 12_000L
        tracker.update("spotify:track:33", track, ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)
        elapsed += 25_000L
        wall += 25_000L
        tracker.update("spotify:track:34", song(34, "Next"), ListenHistory.Source.SPOTIFY, isPlaying = true, isGuest = true)

        assertEquals(2, recorded.size)
        assertEquals(recorded[0].occurrenceId, recorded[1].occurrenceId)
        assertEquals(playStartWall, recorded[1].atMs)
        assertEquals(60_000L, recorded[1].playedMs)
    }
}
