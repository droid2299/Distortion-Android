package com.music.spotui.ui.immersive.pages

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
import com.music.spotui.data.ai.DjAcousticProfile
import com.music.spotui.data.ai.DjCandidate
import com.music.spotui.data.ai.GeneratedPlaybackPlan
import com.music.spotui.data.ai.OnDeviceAiStatus
import com.music.spotui.data.ai.PromptDjEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiDjUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun rendersExpressiveHeroAndTriggersPlay() {
        val candidates = listOf(
            DjCandidate(
                key = "k1",
                title = "Midnight Cruise",
                artist = "Kavinsky",
                album = "OutRun",
                coverUri = "",
                spotifyTrackId = "track1",
                acoustic = DjAcousticProfile(
                    bpm = 104.0,
                    key = 14,
                    loudnessDb = -11.0,
                    bassEnergy = 0.72f,
                    brightness = 0.45f,
                    vocalDensity = 0.25f,
                    steady = true,
                ),
            ),
        )
        val result = PromptDjEngine.generateSet("Late-night rainy drive", candidates)
        var playedTitle = ""
        var playedCount = 0

        rule.setContent {
            MaterialTheme {
                ImmersiveAiDjContent(
                    aiStatus = OnDeviceAiStatus(true, "On-Device AI · Gemini Nano ready"),
                    prompt = "Late-night rainy drive",
                    onPromptChange = {},
                    onSubmitPrompt = {},
                    onRemix = {},
                    result = result,
                    libraryEmpty = false,
                    onBack = {},
                    onPlay = { title, list, _, _ ->
                        playedTitle = title
                        playedCount = list.size
                    },
                    onSaveLocal = { _, _ -> },
                )
            }
        }

        rule.onAllNodesWithText("AI DJ").onFirst().assertIsDisplayed()
        rule.onNodeWithText("On-Device AI · Gemini Nano ready").assertIsDisplayed()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Play Set"))
        rule.onNodeWithText("Play Set").performClick()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Midnight Cruise"))
        rule.onNodeWithText("Midnight Cruise").assertIsDisplayed()

        assertEquals(result.title, playedTitle)
        assertEquals(1, playedCount)
    }

    @Test
    fun rendersEmptyStateWhenLibraryHasNoTracks() {
        val empty = PromptDjEngine.generateSet("Workout", emptyList())
        rule.setContent {
            MaterialTheme {
                ImmersiveAiDjContent(
                    aiStatus = OnDeviceAiStatus(false, "On-Device AI · Offline Engine"),
                    prompt = "Workout",
                    onPromptChange = {},
                    onSubmitPrompt = {},
                    onRemix = {},
                    result = empty,
                    libraryEmpty = true,
                    onBack = {},
                    onPlay = { _, _, _, _ -> },
                    onSaveLocal = { _, _ -> },
                )
            }
        }

        rule.onNodeWithText("On-Device AI · Offline Engine").assertIsDisplayed()
        rule.onAllNodesWithText("AI DJ").onFirst().assertIsDisplayed()
    }

    @Test
    fun bug007_signedInAiDjSetUsesRealSpotifyContextAndPreservesOrder() {
        val set = listOf(
            DjCandidate("sp_a", "Track A", "Artist A", "Album", "", spotifyTrackId = "sp_a"),
            DjCandidate("sp_b", "Track B", "Artist B", "Album", "", spotifyTrackId = "sp_b"),
            DjCandidate("sp_c", "Track C", "Artist C", "Album", "", spotifyTrackId = "sp_c"),
        )
        val plan = djPlaybackPlan("Late-night Rainy Drive", set, index = 1, isGuest = false)
            as GeneratedPlaybackPlan.SpotifyQueue
        assertEquals("spotify:track:sp_b", plan.contextUri)
        assertFalse(plan.contextUri.startsWith("distortion:"))
        assertEquals("spotify:track:sp_b", plan.selected.url)
        assertEquals(listOf("spotify:track:sp_a", "spotify:track:sp_b", "spotify:track:sp_c"), plan.order)
        assertEquals(1, plan.selectedOrderIndex)
    }
}
