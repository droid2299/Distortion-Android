package com.music.spotui.ui.immersive.pages

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.di.VocalBalance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VocalBalanceUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun presetsSwitchBetweenKaraokeBalancedAndPodcastBoost() {
        var current by mutableFloatStateOf(VocalBalance.NEUTRAL)

        rule.setContent {
            MaterialTheme {
                VocalBalanceExpressiveCard(
                    balance = current,
                    onBalanceChange = { current = it },
                    onBalanceCommit = {},
                    onPresetClick = { current = it },
                )
            }
        }

        rule.onNodeWithText("Vocal Balance").assertIsDisplayed()
        rule.onAllNodesWithText("Balanced").onFirst().assertIsDisplayed()

        rule.onNodeWithText("Karaoke").performClick()
        assertEquals(VocalBalance.KARAOKE_PRESET, current, 0.001f)
        rule.onNodeWithText("Karaoke -85%").assertIsDisplayed()

        rule.onNodeWithText("Podcast Boost").performClick()
        assertEquals(VocalBalance.PODCAST_BOOST_PRESET, current, 0.001f)
        rule.onNodeWithText("Boost +75%").assertIsDisplayed()
    }

    @Test
    fun tcBug035a_plusFiveShowsBoostWithoutBalancedSelectedAndEachPresetSelectsOnlyItself() {
        var current by mutableFloatStateOf(VocalBalance.NEUTRAL)

        rule.setContent {
            MaterialTheme {
                VocalBalanceExpressiveCard(
                    balance = current,
                    onBalanceChange = { current = it },
                    onBalanceCommit = {},
                    onPresetClick = { current = it },
                )
            }
        }

        // Balanced starts selected exclusively.
        rule.onNodeWithTag("vocal_balance_preset_balanced").assertIsSelected()
        rule.onNodeWithTag("vocal_balance_preset_karaoke").assertIsNotSelected()
        rule.onNodeWithTag("vocal_balance_preset_podcast").assertIsNotSelected()

        // Adjust +5% (0.05f): shows "Boost +5%" and Balanced is NO LONGER selected.
        rule.runOnIdle { current = 0.05f }
        rule.waitForIdle()
        rule.onNodeWithText("Boost +5%").assertIsDisplayed()
        rule.onNodeWithTag("vocal_balance_preset_balanced").assertIsNotSelected()
        rule.onNodeWithTag("vocal_balance_preset_karaoke").assertIsNotSelected()
        rule.onNodeWithTag("vocal_balance_preset_podcast").assertIsNotSelected()

        // Exact Karaoke (-85%) selects only Karaoke.
        rule.onNodeWithTag("vocal_balance_preset_karaoke").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Karaoke -85%").assertIsDisplayed()
        rule.onNodeWithTag("vocal_balance_preset_karaoke").assertIsSelected()
        rule.onNodeWithTag("vocal_balance_preset_balanced").assertIsNotSelected()
        rule.onNodeWithTag("vocal_balance_preset_podcast").assertIsNotSelected()

        // Exact Podcast Boost (+75%) selects only Podcast Boost.
        rule.onNodeWithTag("vocal_balance_preset_podcast").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Boost +75%").assertIsDisplayed()
        rule.onNodeWithTag("vocal_balance_preset_podcast").assertIsSelected()
        rule.onNodeWithTag("vocal_balance_preset_balanced").assertIsNotSelected()
        rule.onNodeWithTag("vocal_balance_preset_karaoke").assertIsNotSelected()

        // Off-preset neighbor +70% deselects Podcast Boost.
        rule.runOnIdle { current = 0.70f }
        rule.waitForIdle()
        rule.onNodeWithText("Boost +70%").assertIsDisplayed()
        rule.onNodeWithTag("vocal_balance_preset_podcast").assertIsNotSelected()
    }

    @Test
    fun tcBug035b_minusEightyThenMinusEightyFivePersistsAndOnlyMinusEightyFiveSelectsKaraoke() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        EqualizerPref.setEnabled(ctx, false)
        EqualizerPref.setSpatial(ctx, false)
        EqualizerPref.setVocalBalance(ctx, VocalBalance.NEUTRAL, save = true)

        rule.setContent {
            MaterialTheme {
                VocalBalanceExpressiveCard(
                    balance = EqualizerPref.vocalBalance,
                    onBalanceChange = { EqualizerPref.setVocalBalance(ctx, it, save = false) },
                    onBalanceCommit = { EqualizerPref.setVocalBalance(ctx, EqualizerPref.vocalBalance, save = true) },
                    onPresetClick = { EqualizerPref.setVocalBalance(ctx, it, save = true) },
                )
            }
        }

        // Step 1: Set -80% (-0.80f) and persist.
        rule.runOnIdle { EqualizerPref.setVocalBalance(ctx, -0.80f, save = true) }
        rule.waitForIdle()
        assertEquals(-0.80f, EqualizerPref.vocalBalance, 0f)
        assertEquals(-0.80f, VocalBalance.current, 0f)
        rule.onNodeWithText("Karaoke -80%").assertIsDisplayed()
        rule.onNodeWithTag("vocal_balance_preset_karaoke").assertIsNotSelected()
        rule.onNodeWithTag("vocal_balance_preset_balanced").assertIsNotSelected()

        // Simulate relaunch after -80%: persisted value reloads cleanly and Karaoke stays unselected.
        rule.runOnIdle {
            EqualizerPref.setVocalBalance(ctx, VocalBalance.NEUTRAL, save = false)
            EqualizerPref.reloadVocalBalance(ctx)
        }
        rule.waitForIdle()
        assertEquals(-0.80f, EqualizerPref.vocalBalance, 0f)
        rule.onNodeWithText("Karaoke -80%").assertIsDisplayed()
        rule.onNodeWithTag("vocal_balance_preset_karaoke").assertIsNotSelected()

        // Step 2: Set -85% (-0.85f) and persist.
        rule.runOnIdle { EqualizerPref.setVocalBalance(ctx, -0.85f, save = true) }
        rule.waitForIdle()
        assertEquals(VocalBalance.KARAOKE_PRESET, EqualizerPref.vocalBalance, 0f)
        assertEquals(VocalBalance.KARAOKE_PRESET, VocalBalance.current, 0f)
        rule.onNodeWithText("Karaoke -85%").assertIsDisplayed()
        rule.onNodeWithTag("vocal_balance_preset_karaoke").assertIsSelected()
        rule.onNodeWithTag("vocal_balance_preset_balanced").assertIsNotSelected()
        rule.onNodeWithTag("vocal_balance_preset_podcast").assertIsNotSelected()

        // Step 3: Simulate relaunch after -85%: persisted -85% restores and ONLY Karaoke is selected.
        rule.runOnIdle {
            EqualizerPref.setVocalBalance(ctx, VocalBalance.NEUTRAL, save = false)
            EqualizerPref.reloadVocalBalance(ctx)
        }
        rule.waitForIdle()
        assertEquals(VocalBalance.KARAOKE_PRESET, EqualizerPref.vocalBalance, 0f)
        assertEquals(VocalBalance.KARAOKE_PRESET, VocalBalance.current, 0f)
        rule.onNodeWithText("Karaoke -85%").assertIsDisplayed()
        rule.onNodeWithTag("vocal_balance_preset_karaoke").assertIsSelected()
        rule.onNodeWithTag("vocal_balance_preset_balanced").assertIsNotSelected()
        rule.onNodeWithTag("vocal_balance_preset_podcast").assertIsNotSelected()

        // Vocal balance remains independent from EQ & Spatial toggles.
        assertFalse(EqualizerPref.enabled)
        assertFalse(EqualizerPref.spatial)
    }
}
