package com.music.spotui.ui.immersive.pages

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.music.spotui.di.VocalBalance
import org.junit.Assert.assertEquals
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
}
