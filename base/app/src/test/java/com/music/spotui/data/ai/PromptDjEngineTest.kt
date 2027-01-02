package com.music.spotui.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun tcBug033a_wordBoundaryTokenizationPreventsSubstringFalseTags() {
        val workoutIntent = PromptDjEngine.parsePrompt("workout")
        assertTrue(DjVibeTag.WORKOUT in workoutIntent.vibes)
        assertFalse("workout must not trigger FOCUS via substring 'work'", DjVibeTag.FOCUS in workoutIntent.vibes)
        assertFalse(workoutIntent.cueLabels.contains("Focus"))

        val brunoIntent = PromptDjEngine.parsePrompt("Bruno Mars")
        assertFalse("Bruno must not trigger WORKOUT via substring 'run'", DjVibeTag.WORKOUT in brunoIntent.vibes)
        assertTrue(brunoIntent.vibes.isEmpty())

        val brunoSingleIntent = PromptDjEngine.parsePrompt("Bruno")
        assertFalse(DjVibeTag.WORKOUT in brunoSingleIntent.vibes)
        assertTrue(brunoSingleIntent.vibes.isEmpty())

        val coldplayIntent = PromptDjEngine.parsePrompt("Coldplay")
        assertFalse("Coldplay must not trigger THROWBACK via substring 'old'", DjVibeTag.THROWBACK in coldplayIntent.vibes)
        assertTrue(coldplayIntent.vibes.isEmpty())

        val breakfastIntent = PromptDjEngine.parsePrompt("breakfast")
        assertEquals(TimeBucket.MORNING, breakfastIntent.timeHint)
        assertFalse("breakfast must not trigger ENERGETIC via substring 'fast'", DjVibeTag.ENERGETIC in breakfastIntent.vibes)
        assertNull(breakfastIntent.bpmMin)

        // Explicit safe stems still work on word boundaries.
        assertTrue(DjVibeTag.DARK in PromptDjEngine.parsePrompt("melancholic rain").vibes)
        assertTrue(DjVibeTag.FOCUS in PromptDjEngine.parsePrompt("concentrating at work").vibes)
        assertTrue(DjVibeTag.THROWBACK in PromptDjEngine.parsePrompt("nostalgic classics").vibes)
        assertTrue(DjVibeTag.HAPPY in PromptDjEngine.parsePrompt("uplifting groove").vibes)
    }

    @Test
    fun tcBug033a_preservesExactArtistSpansBeforeTagMatching() {
        val knownArtists = listOf("Bruno Mars", "Coldplay", "The Midnight", "Run The Jewels", "Daft Punk")

        val midnightIntent = PromptDjEngine.parsePrompt("The Midnight", knownArtists)
        assertEquals(listOf("The Midnight"), midnightIntent.artistSpans)
        assertFalse("Artist span 'The Midnight' must not add LATE_NIGHT tag", DjVibeTag.LATE_NIGHT in midnightIntent.vibes)
        assertNull(midnightIntent.timeHint)

        val rtjIntent = PromptDjEngine.parsePrompt("Run The Jewels chill", knownArtists)
        assertEquals(listOf("Run The Jewels"), rtjIntent.artistSpans)
        assertEquals(setOf(DjVibeTag.CHILL), rtjIntent.vibes)
        assertFalse("Artist span 'Run The Jewels' must not add WORKOUT tag", DjVibeTag.WORKOUT in rtjIntent.vibes)

        val brunoIntent = PromptDjEngine.parsePrompt("Bruno Mars", knownArtists)
        assertEquals(listOf("Bruno Mars"), brunoIntent.artistSpans)
        assertTrue(brunoIntent.vibes.isEmpty())

        val coldplayIntent = PromptDjEngine.parsePrompt("Coldplay", knownArtists)
        assertEquals(listOf("Coldplay"), coldplayIntent.artistSpans)
        assertTrue(coldplayIntent.vibes.isEmpty())

        // Word-boundary artist scoring: 'run' must not match 'Bruno Mars' as Artist match.
        val pool = listOf(
            candidate("bruno", "Locked Out", "Bruno Mars", bpm = 144.0, loudnessDb = -7.0),
            candidate("runner", "Morning Run", "Track Runners", bpm = 148.0, loudnessDb = -6.0),
        )
        val runResult = PromptDjEngine.generateSet("run", pool, maxTracks = 2)
        val brunoEntry = runResult.tracks.first { it.candidate.key == "bruno" }
        assertFalse("Substring 'run' in Bruno must not produce Artist match", brunoEntry.matchReason.contains("Artist"))

        // Negated artist span is excluded rather than boosted.
        val exclusionPool = listOf(
            candidate("cp", "Yellow", "Coldplay", bpm = 86.0, plays = 5),
            candidate("other", "Soft Mist", "Quiet Waves", bpm = 88.0, plays = 2),
        )
        val noColdplay = PromptDjEngine.generateSet("no Coldplay, chill", exclusionPool, maxTracks = 1)
        assertEquals(listOf("Coldplay"), noColdplay.intent.excludedArtistSpans)
        assertEquals("other", noColdplay.tracks.single().candidate.key)
    }

    @Test
    fun tcBug033b_negatedTagsAndCuesAreExcludedAndBoundsNormalized() {
        val intent = PromptDjEngine.parsePrompt("No workout, focus 90–110 BPM")
        assertTrue(DjVibeTag.FOCUS in intent.vibes)
        assertFalse(DjVibeTag.WORKOUT in intent.vibes)
        assertTrue(DjVibeTag.WORKOUT in intent.excludedVibes)
        assertFalse("Excluded tag must not appear in cueLabels", intent.cueLabels.any { it.equals("Workout", ignoreCase = true) })
        assertFalse("Negated token must not appear in keywords", "workout" in intent.keywords)
        assertEquals(90.0, intent.bpmMin!!, 0.01)
        assertEquals(110.0, intent.bpmMax!!, 0.01)
        assertTrue(intent.hasExplicitBpm)
        assertTrue(intent.conflicts.isEmpty())

        // Reversed explicit bounds normalize cleanly to min..max.
        val reversed = PromptDjEngine.parsePrompt("No workout, focus 110–90 BPM")
        assertEquals(90.0, reversed.bpmMin!!, 0.01)
        assertEquals(110.0, reversed.bpmMax!!, 0.01)

        // Negated tags, tempo cues, and vocals ("no dark, not slow, without vocals").
        val multiNeg = PromptDjEngine.parsePrompt("no dark, not slow, without vocals")
        assertFalse(DjVibeTag.DARK in multiNeg.vibes)
        assertTrue(DjVibeTag.DARK in multiNeg.excludedVibes)
        assertFalse(DjVibeTag.CHILL in multiNeg.vibes)
        assertTrue(multiNeg.excludedSlowTempo)
        assertNull("not slow must not apply slow implied BPM", multiNeg.bpmMin)
        assertEquals(VocalPreference.INSTRUMENTAL, multiNeg.vocalPreference)
        assertTrue(multiNeg.conflicts.isEmpty())

        // Multi-word negated phrase stops negating before subsequent unrelated positive tag.
        val phraseNeg = PromptDjEngine.parsePrompt("no late night focus")
        assertTrue(DjVibeTag.LATE_NIGHT in phraseNeg.excludedVibes)
        assertFalse(DjVibeTag.LATE_NIGHT in phraseNeg.vibes)
        assertTrue(DjVibeTag.FOCUS in phraseNeg.vibes)

        // Ranking honors excluded workout and explicit 90-110 BPM bounds.
        val pool = listOf(
            candidate("w1", "Workout Blast", "Gym Crew", bpm = 152.0, loudnessDb = -5.0, bass = 0.9f),
            candidate("f1", "Calm Focus", "Desk Notes", bpm = 100.0, loudnessDb = -15.0, vocal = 0.2f),
            candidate("f2", "Steady Study", "Mono Flow", bpm = 96.0, loudnessDb = -14.0, vocal = 0.2f),
        )
        val result = PromptDjEngine.generateSet("No workout, focus 90–110 BPM", pool, maxTracks = 2)
        assertEquals(setOf("f1", "f2"), result.tracks.map { it.candidate.key }.toSet())
    }

    @Test
    fun tcBug033b_conflictingCuesOfferEditableClarification() {
        // Opposing vibes: chill vs workout.
        val chillWorkout = PromptDjEngine.parsePrompt("chill workout")
        assertTrue("Expected conflict between Chill and Workout", chillWorkout.conflicts.isNotEmpty())
        val options = chillWorkout.conflicts.first().options
        assertEquals(2, options.size)
        val keepChill = options.first { it.label == "Keep Chill" }
        val clarifiedChill = PromptDjEngine.parsePrompt(keepChill.suggestedPrompt)
        assertTrue(DjVibeTag.CHILL in clarifiedChill.vibes)
        assertFalse(DjVibeTag.WORKOUT in clarifiedChill.vibes)
        assertTrue(clarifiedChill.conflicts.isEmpty())

        // Self-contradiction: exclusion wins and conflict offers editable clarification.
        val selfConflict = PromptDjEngine.parsePrompt("workout, no workout")
        assertFalse("Exclusion must win when tag is both requested and negated", DjVibeTag.WORKOUT in selfConflict.vibes)
        assertTrue(DjVibeTag.WORKOUT in selfConflict.excludedVibes)
        assertTrue(selfConflict.conflicts.isNotEmpty())
        val excludeOpt = selfConflict.conflicts.first().options.first { it.label == "Exclude Workout" }
        val reParsed = PromptDjEngine.parsePrompt(excludeOpt.suggestedPrompt)
        assertFalse(DjVibeTag.WORKOUT in reParsed.vibes)
        assertTrue(reParsed.conflicts.isEmpty())

        // Conflicting vocal cues.
        val vocalConflict = PromptDjEngine.parsePrompt("instrumental karaoke")
        assertTrue(vocalConflict.conflicts.any { it.summary.contains("vocal", ignoreCase = true) })

        // Conflicting explicit BPM ranges.
        val bpmConflict = PromptDjEngine.parsePrompt("focus 90 bpm and 180 bpm")
        assertTrue(bpmConflict.conflicts.any { it.summary.contains("tempo", ignoreCase = true) })
    }

    @Test
    fun tcBug033b_impossibleAndUnmeasuredTempoConstraintsDisclosed() {
        val poolAnalyzed = listOf(
            candidate("t1", "Track One", "Artist A", bpm = 98.0),
            candidate("t2", "Track Two", "Artist B", bpm = 112.0),
        )

        // 1. Out-of-range / impossible tempo request (500 BPM and 10-25 BPM).
        val impossibleSingle = PromptDjEngine.generateSet("focus 500 bpm", poolAnalyzed)
        assertNull(impossibleSingle.intent.bpmMin)
        assertNull(impossibleSingle.intent.bpmMax)
        assertTrue(impossibleSingle.constraintNotices.any { it.contains("500 BPM") && it.contains("40–240 BPM") })
        assertTrue(impossibleSingle.djNote.contains("500 BPM"))
        assertTrue(impossibleSingle.tracks.all { it.candidate.key in setOf("t1", "t2") })

        val impossibleRange = PromptDjEngine.parsePrompt("focus 10-25 bpm")
        assertNull(impossibleRange.bpmMin)
        assertTrue(impossibleRange.disclosures.any { it.contains("10–25 BPM") && it.contains("40–240 BPM") })

        // 2. Partially out-of-range explicit bounds normalized and disclosed.
        val clampedRange = PromptDjEngine.parsePrompt("focus 180-300 bpm")
        assertEquals(180.0, clampedRange.bpmMin!!, 0.01)
        assertEquals(240.0, clampedRange.bpmMax!!, 0.01)
        assertTrue(clampedRange.disclosures.any { it.contains("180–240 BPM") })

        // 3. Library lacks acoustic tempo coverage: explicit BPM constraint is transparently disclosed.
        val unanalyzedPool = listOf(
            candidate("u1", "Unmeasured Focus", "Quiet Studio", bpm = null, plays = 4),
            candidate("u2", "Desk Ambient", "Calm Lab", bpm = null, plays = 2),
        )
        val unmeasuredResult = PromptDjEngine.generateSet("No workout, focus 90–110 BPM", unanalyzedPool)
        assertEquals(2, unmeasuredResult.tracks.size)
        assertNull(unmeasuredResult.averageBpm)
        assertEquals(0, unmeasuredResult.acousticCoverage)
        assertTrue(
            "Expected unmeasured BPM disclosure, got: ${unmeasuredResult.constraintNotices}",
            unmeasuredResult.constraintNotices.any { it.contains("90–110 BPM") && it.contains("measured", ignoreCase = true) },
        )

        // 4. Library has acoustic data, but zero candidates match requested explicit range.
        val unmatchedResult = PromptDjEngine.generateSet("focus 185–205 BPM", poolAnalyzed)
        assertEquals(2, unmatchedResult.tracks.size)
        assertTrue(
            "Expected unmatched range disclosure, got: ${unmatchedResult.constraintNotices}",
            unmatchedResult.constraintNotices.any { it.contains("185–205 BPM") && it.contains("98–112 BPM") },
        )
    }
}
