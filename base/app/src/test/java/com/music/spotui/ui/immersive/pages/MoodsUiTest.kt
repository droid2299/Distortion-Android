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
import com.music.spotui.data.ai.MoodSignalSource
import com.music.spotui.data.ai.TaggedTrack
import com.music.spotui.data.ai.TrackMood
import org.junit.Assert.assertEquals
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
}
