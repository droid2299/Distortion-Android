package com.music.spotui.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptDjEngineTest {

    private fun candidate(
        id: String,
        title: String,
        artist: String,
        bpm: Double? = null,
        loudnessDb: Double = -11.0,
        key: Int = 0,
        bass: Float = 0.5f,
        brightness: Float = 0.5f,
        vocal: Float = 0.5f,
        steady: Boolean = true,
        plays: Int = 2,
        hour: Int? = null,
    ) = DjCandidate(
        key = id,
        title = title,
        artist = artist,
        album = "Album $id",
        coverUri = "",
        spotifyTrackId = id,
        acoustic = bpm?.let {
            DjAcousticProfile(
                bpm = it,
                key = key,
                loudnessDb = loudnessDb,
                bassEnergy = bass,
                brightness = brightness,
                vocalDensity = vocal,
                steady = steady,
            )
        },
        playCount = plays,
        typicalHour = hour,
    )

    @Test
    fun parsePromptExtractsExplicitBpmRangeAndMoods() {
        val intent = PromptDjEngine.parsePrompt("Late-night rainy dark drive 110-125 bpm instrumental")
        assertTrue(DjVibeTag.LATE_NIGHT in intent.vibes)
        assertTrue(DjVibeTag.DARK in intent.vibes)
        assertEquals(110.0, intent.bpmMin!!, 0.01)
        assertEquals(125.0, intent.bpmMax!!, 0.01)
        assertEquals(VocalPreference.INSTRUMENTAL, intent.vocalPreference)
        assertEquals(TimeBucket.LATE_NIGHT, intent.timeHint)
    }

    @Test
    fun parsePromptExtractsSingleBpmTarget() {
        val intent = PromptDjEngine.parsePrompt("High energy sprint 145 bpm")
        assertEquals(133.0, intent.bpmMin!!, 0.01)
        assertEquals(157.0, intent.bpmMax!!, 0.01)
        assertTrue(DjVibeTag.WORKOUT in intent.vibes || DjVibeTag.ENERGETIC in intent.vibes)
    }

    @Test
    fun workoutPromptRanksHighBpmEnergeticTracksFirst() {
        val pool = listOf(
            candidate("slow1", "Quiet Rain", "Soft Trio", bpm = 74.0, loudnessDb = -18.0, bass = 0.25f),
            candidate("slow2", "Acoustic Porch", "Folk Duo", bpm = 82.0, loudnessDb = -16.0, bass = 0.30f),
            candidate("fast1", "Turbo Sprint", "Volt", bpm = 144.0, loudnessDb = -6.0, bass = 0.88f),
            candidate("fast2", "Peak Pulse", "Neon Runner", bpm = 152.0, loudnessDb = -5.5, bass = 0.92f),
        )
        val result = PromptDjEngine.generateSet("High-BPM workout", pool, maxTracks = 2)
        assertEquals(2, result.tracks.size)
        val keys = result.tracks.map { it.candidate.key }.toSet()
        assertEquals(setOf("fast1", "fast2"), keys)
        assertNotNull(result.averageBpm)
        assertTrue(result.averageBpm!! >= 140)
    }

    @Test
    fun instrumentalFocusPrefersLowVocalTracks() {
        val pool = listOf(
            candidate("vocal1", "Pop Anthem", "Singer A", bpm = 104.0, vocal = 0.95f),
            candidate("inst1", "Study Waves", "Ambient Lab", bpm = 96.0, vocal = 0.08f, loudnessDb = -15.0),
            candidate("inst2", "Deep Focus Drift", "Synth Calm", bpm = 100.0, vocal = 0.12f, loudnessDb = -16.0),
        )
        val result = PromptDjEngine.generateSet("Deep instrumental focus", pool, maxTracks = 2)
        assertEquals(setOf("inst1", "inst2"), result.tracks.map { it.candidate.key }.toSet())
    }

    @Test
    fun artistMentionBoostsRequestedArtist() {
        val pool = listOf(
            candidate("a1", "Track One", "Other Band", bpm = 100.0),
            candidate("a2", "Track Two", "Daft Punk", bpm = 122.0),
            candidate("a3", "Track Three", "Another Act", bpm = 105.0),
        )
        val result = PromptDjEngine.generateSet("chill Daft Punk", pool, maxTracks = 1)
        assertEquals("a2", result.tracks.single().candidate.key)
        assertTrue(result.tracks.single().matchReason.contains("Artist"))
    }

    @Test
    fun capsSingleArtistDiversityWhenNotExplicitlyRequested() {
        val pool = (1..8).map { i ->
            candidate("same$i", "Song $i", "Dominant Artist", bpm = 140.0, loudnessDb = -6.0, plays = 10)
        } + (1..4).map { i ->
            candidate("alt$i", "Alt $i", "Artist $i", bpm = 138.0, loudnessDb = -7.0, plays = 2)
        }
        val result = PromptDjEngine.generateSet("High-BPM workout", pool, maxTracks = 6)
        val dominantCount = result.tracks.count { it.candidate.artist == "Dominant Artist" }
        assertTrue("Expected artist diversity cap <= 3, got $dominantCount", dominantCount <= 3)
    }

    @Test
    fun emptyLibraryReturnsCleanEmptyResult() {
        val result = PromptDjEngine.generateSet("Late-night drive", emptyList())
        assertTrue(result.tracks.isEmpty())
        assertTrue(result.djNote.isNotBlank())
    }
}
