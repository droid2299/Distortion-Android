package com.music.spotui.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VibeFlowEngineTest {

    private fun track(key: String, artist: String, bpm: Double, keyIdx: Int, loudDb: Double, vocal: Float = 0.5f) = VibeTrack(
        key = key,
        title = "Title $key",
        artist = artist,
        album = "Album",
        coverUri = "",
        audio = VibeAudio(bpm = bpm, key = keyIdx, loudnessDb = loudDb, bassEnergy = 0.6f, brightness = 0.6f, vocalDensity = vocal, steady = true),
    )

    @Test fun camelotWheelDistancesMatchHarmonicMixingRules() {
        // Same key = 0
        assertEquals(0, VibeFlowEngine.camelotDistance(0, 0)) // C major <-> C major
        // Relative minor (C major = 0 <-> A minor = 21) = 1
        assertEquals(1, VibeFlowEngine.camelotDistance(0, 21))
        // Fifth apart (C major = 0 <-> G major = 7) = 1
        assertEquals(1, VibeFlowEngine.camelotDistance(0, 7))
        // Tritone apart (C major = 0 <-> F# major = 6) = 6
        assertEquals(6, VibeFlowEngine.camelotDistance(0, 6))
    }

    @Test fun unwindArcOrdersFromHigherToLowerEnergy() {
        val pool = listOf(
            track("calm", "A1", bpm = 78.0, keyIdx = 21, loudDb = -18.0),
            track("mid", "A2", bpm = 105.0, keyIdx = 0, loudDb = -12.0),
            track("high", "A3", bpm = 136.0, keyIdx = 7, loudDb = -6.0),
            track("deep", "A4", bpm = 70.0, keyIdx = 21, loudDb = -20.0),
        )
        val plan = VibeFlowEngine.sequenceByArc(pool, FlowArc.UNWIND)
        assertEquals(4, plan.tracks.size)
        assertTrue(
            "Unwind should finish lower energy than it starts",
            plan.energyCurve.last() < plan.energyCurve.first(),
        )
    }

    @Test fun matchVibeRanksAcousticallyClosestTracksFirst() {
        val seed = track("seed", "Artist0", bpm = 128.0, keyIdx = 0, loudDb = -6.0, vocal = 0.2f)
        val close = track("close", "Artist1", bpm = 126.0, keyIdx = 7, loudDb = -6.5, vocal = 0.25f)
        val far = track("far", "Artist2", bpm = 72.0, keyIdx = 18, loudDb = -20.0, vocal = 0.9f)

        val matched = VibeFlowEngine.matchVibe(seed, listOf(seed, far, close))
        assertEquals("seed", matched[0].key)
        assertEquals("close", matched[1].key)
    }

    @Test fun skipAwareShufflerSteersAwayFromSkippedHighEnergyTracks() {
        val shuffler = SkipAwareShuffler()
        val intense = track("intense", "LoudBand", bpm = 148.0, keyIdx = 0, loudDb = -4.0)
        val chill = track("chill", "CalmBand", bpm = 86.0, keyIdx = 21, loudDb = -17.0)

        shuffler.recordSkip(intense)
        shuffler.recordSkip(intense)
        val ranked = shuffler.rankUpcoming(listOf(intense, chill))
        assertEquals("chill", ranked.first().key)
    }
}
