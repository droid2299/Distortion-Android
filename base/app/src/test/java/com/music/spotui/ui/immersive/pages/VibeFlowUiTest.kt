package com.music.spotui.ui.immersive.pages

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.music.spotui.data.ai.FlowArc
import com.music.spotui.data.ai.GeneratedPlaybackPlan
import com.music.spotui.data.ai.VibeAudio
import com.music.spotui.data.ai.VibeTrack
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
class VibeFlowUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun rendersExpressiveArcCardsAndPlayAction() {
        var pickedArc = FlowArc.WAVE
        var played = 0
        val tracks = listOf(
            VibeTrack("k1", "Strobe", "Deadmau5", "Album", "", audio = VibeAudio(128.0, 21, -7.0, 0.8f, 0.7f, 0.2f, true)),
            VibeTrack("k2", "Yellow", "Coldplay", "Parachutes", "", audio = VibeAudio(88.0, 0, -11.0, 0.5f, 0.6f, 0.8f, true)),
        )
        rule.setContent {
            MaterialTheme {
                ImmersiveVibeFlowContent(
                    candidates = tracks,
                    mode = 0,
                    arc = FlowArc.WAVE,
                    skipAware = true,
                    selectedSeedKey = null,
                    onBack = {},
                    onModeChange = {},
                    onSelectArc = { pickedArc = it },
                    onToggleSkipAware = {},
                    onSelectSeed = {},
                    onPlay = { _, _, _, _ -> played++ },
                    onSaveLocal = { _, _ -> },
                )
            }
        }
        rule.onNodeWithText("Peak").performClick()
        rule.onNodeWithText("Play Flow").performClick()
        rule.onNodeWithText("Strobe").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(FlowArc.PEAK, pickedArc)
            assertEquals(1, played)
        }
    }

    @Test fun signedInEnergyCurveAndMatchVibeUseRealSpotifyContextAndPreserveOrder() {
        val tracks = listOf(
            VibeTrack("sp_c", "High Energy", "Artist C", "Album", "", spotifyTrackId = "sp_c"),
            VibeTrack("sp_b", "Mid Energy", "Artist B", "Album", "", spotifyTrackId = "sp_b"),
            VibeTrack("sp_a", "Low Energy", "Artist A", "Album", "", spotifyTrackId = "sp_a"),
        )
        // Energy Curve tab (mode 0) picking index 1
        val arcPlan = vibePlaybackPlan("Vibe Flow · Unwind", tracks, index = 1, isGuest = false)
            as GeneratedPlaybackPlan.SpotifyQueue
        assertEquals("spotify:track:sp_b", arcPlan.contextUri)
        assertFalse(arcPlan.contextUri.startsWith("distortion:"))
        assertEquals(listOf("spotify:track:sp_c", "spotify:track:sp_b", "spotify:track:sp_a"), arcPlan.order)

        // Match Vibe tab (mode 1) starting at seed index 0
        var modePlayed = 0
        rule.setContent {
            MaterialTheme {
                ImmersiveVibeFlowContent(
                    candidates = tracks,
                    mode = 1,
                    arc = FlowArc.WAVE,
                    skipAware = false,
                    selectedSeedKey = "sp_b",
                    onBack = {},
                    onModeChange = {},
                    onSelectArc = {},
                    onToggleSkipAware = {},
                    onSelectSeed = {},
                    onPlay = { title, list, idx, _ ->
                        val matchPlan = vibePlaybackPlan(title, list, idx, isGuest = false)
                            as GeneratedPlaybackPlan.SpotifyQueue
                        assertFalse(matchPlan.contextUri.startsWith("distortion:"))
                        assertEquals(list.map { "spotify:track:${it.spotifyTrackId}" }, matchPlan.order)
                        modePlayed++
                    },
                    onSaveLocal = { _, _ -> },
                )
            }
        }
        rule.onNodeWithText("Play Flow").performClick()
        rule.runOnIdle { assertEquals(1, modePlayed) }
    }
}
