package com.music.spotui.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoodClassifierTest {

    @Test fun classifiesHighBpmHighEnergyTrackAsWorkoutOrEnergetic() {
        val acoustic = MoodAcousticInput(bpm = 138.0, key = 0, loudnessDb = -5.0, bassEnergy = 0.85f, brightness = 0.78f, vocalDensity = 0.45f, steady = true)
        val (moods, conf, src) = MoodClassifier.classify("Sprint", acoustic = acoustic)
        assertEquals(MoodSignalSource.ACOUSTIC, src)
        assertTrue(conf >= 0.60f)
        assertTrue("Expected WORKOUT or ENERGETIC, got $moods", TrackMood.WORKOUT in moods || TrackMood.ENERGETIC in moods)
    }

    @Test fun classifiesLowEnergySteadyLowVocalTrackAsFocusOrChill() {
        val acoustic = MoodAcousticInput(bpm = 88.0, key = 21, loudnessDb = -16.0, bassEnergy = 0.25f, brightness = 0.35f, vocalDensity = 0.10f, steady = true)
        val (moods, _, src) = MoodClassifier.classify("Ambient Study", acoustic = acoustic)
        assertEquals(MoodSignalSource.ACOUSTIC, src)
        assertTrue("Expected CHILL or FOCUS, got $moods", TrackMood.CHILL in moods || TrackMood.FOCUS in moods)
    }

    @Test fun respectsUserPinnedMoodOverride() {
        val (moods, conf, src) = MoodClassifier.classify("Heavy Metal", pinnedMoods = listOf(TrackMood.CHILL))
        assertEquals(listOf(TrackMood.CHILL), moods)
        assertEquals(1.0f, conf, 0.001f)
        assertEquals(MoodSignalSource.USER_PINNED, src)
    }

    @Test fun usesContextAndLexicalCuesWhenAcousticAnalysisAbsent() {
        val (moods, _, src) = MoodClassifier.classify("Midnight Rain (Acoustic)", peakHour = 23)
        assertEquals(MoodSignalSource.CONTEXT, src)
        assertTrue("Expected DARK or ACOUSTIC, got $moods", TrackMood.DARK in moods || TrackMood.ACOUSTIC in moods)
    }
}
