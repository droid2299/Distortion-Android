package com.music.spotui.ui.immersive.pages

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.music.spotui.data.ai.GeneratedPlaybackPlan
import com.music.spotui.data.ai.MoodSignalSource
import com.music.spotui.data.ai.TaggedTrack
import com.music.spotui.data.ai.TrackMood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi", application = Application::class)
class MoodsUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun rendersMoodGridAndFiltersTracks() {
        var picked: TrackMood? = null
        val tracks = listOf(
            TaggedTrack("k1", "Midnight Walk", "Band A", "Album", "", moods = listOf(TrackMood.CHILL), confidence = 0.9f, signalSource = MoodSignalSource.ACOUSTIC),
            TaggedTrack("k2", "Power Run", "Band B", "Album", "", moods = listOf(TrackMood.WORKOUT), confidence = 0.85f, signalSource = MoodSignalSource.ACOUSTIC),
        )
        rule.setContent {
            MaterialTheme {
                ImmersiveMoodsContent(
                    tracks = tracks,
                    selectedMood = TrackMood.CHILL,
                    onBack = {},
                    onSelectMood = { picked = it },
                    onPlay = { _, _, _, _ -> },
                )
            }
        }
        rule.onNodeWithText("Chill").assertIsDisplayed()
        rule.onNodeWithText("Play Chill").assertIsDisplayed()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Workout"))
        rule.onNodeWithText("Workout").performClick()
        rule.runOnIdle { assertEquals(TrackMood.WORKOUT, picked) }
    }

    @Test fun signedInPlayAllAndSpecificMoodUseRealSpotifyContextAndPreserveOrder() {
        val tracks = listOf(
            TaggedTrack("sp_1", "Midnight Walk", "Band A", "Album", "", spotifyTrackId = "sp_1", moods = listOf(TrackMood.CHILL), confidence = 0.9f, signalSource = MoodSignalSource.ACOUSTIC),
            TaggedTrack("sp_2", "Power Run", "Band B", "Album", "", spotifyTrackId = "sp_2", moods = listOf(TrackMood.WORKOUT), confidence = 0.85f, signalSource = MoodSignalSource.ACOUSTIC),
            TaggedTrack("sp_3", "Evening Rain", "Band C", "Album", "", spotifyTrackId = "sp_3", moods = listOf(TrackMood.CHILL), confidence = 0.8f, signalSource = MoodSignalSource.ACOUSTIC),
        )

        // Play All Moods (signed in)
        val allPlan = moodPlaybackPlan("All Moods", tracks, index = 0, isGuest = false)
            as GeneratedPlaybackPlan.SpotifyQueue
        assertEquals("spotify:track:sp_1", allPlan.contextUri)
        assertFalse(allPlan.contextUri.startsWith("distortion:"))
        assertEquals(listOf("spotify:track:sp_1", "spotify:track:sp_2", "spotify:track:sp_3"), allPlan.order)

        // Specific mood (Chill) triggered from UI Play button
        var triggered = 0
        rule.setContent {
            MaterialTheme {
                ImmersiveMoodsContent(
                    tracks = tracks,
                    selectedMood = TrackMood.CHILL,
                    onBack = {},
                    onSelectMood = {},
                    onPlay = { label, list, idx, _ ->
                        val plan = moodPlaybackPlan(label, list, idx, isGuest = false)
                            as GeneratedPlaybackPlan.SpotifyQueue
                        assertEquals("spotify:track:sp_1", plan.contextUri)
                        assertFalse(plan.contextUri.startsWith("distortion:"))
                        assertEquals(listOf("spotify:track:sp_1", "spotify:track:sp_3"), plan.order)
                        triggered++
                    },
                )
            }
        }
        rule.onNodeWithText("Play Chill").performClick()
        rule.runOnIdle { assertEquals(1, triggered) }
    }
}
