package com.music.spotui.ui.immersive.sheets

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SleepTimerSheetUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun showsLiveCountdownExtendButtonsAndWindDownAction() {
        var extendedBy = 0
        var windDownMinutes = 0

        rule.setContent {
            MaterialTheme {
                ImmersiveSleepTimerContent(
                    remainingMs = 862_000L,
                    endOfTrack = false,
                    shakeToExtend = true,
                    startingWindDown = false,
                    onSelectMinutes = {},
                    onExtend = { extendedBy = it },
                    onTurnOff = {},
                    onToggleShake = {},
                    onStartWindDown = { windDownMinutes = it },
                )
            }
        }

        rule.onNodeWithText("14:22").assertIsDisplayed()
        rule.onNodeWithText("+10m").performClick()
        assertEquals(10, extendedBy)

        rule.onNodeWithText("Start 30-min Wind-Down").performClick()
        assertEquals(30, windDownMinutes)
    }
}
