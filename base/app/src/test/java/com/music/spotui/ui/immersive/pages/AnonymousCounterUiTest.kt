package com.music.spotui.ui.immersive.pages

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.music.spotui.data.api.AnonymousActiveCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnonymousCounterUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun rendersPayloadGuaranteesAndTogglesOptOut() {
        var toggledTo: Boolean? = null
        val status = AnonymousActiveCounter.LocalStatus(
            enabled = true,
            configured = true,
            lastDay = "2026-06-15",
            lastMonth = "2026-06",
            lastPingAtMs = 1_781_524_800_000L,
            samplePayload = """{"d":true,"m":true,"v":"2.4"}""",
        )

        rule.setContent {
            MaterialTheme {
                ImmersiveAnonymousCounterContent(
                    status = status,
                    onToggle = { toggledTo = it },
                    onBack = {},
                )
            }
        }

        rule.onAllNodesWithText("Anonymous User Count").onFirst().assertIsDisplayed()
        rule.onNodeWithText("Counting anonymously").assertIsDisplayed()
        rule.onNodeWithText("""{"d":true,"m":true,"v":"2.4"}""").assertIsDisplayed()
        rule.onNodeWithText("Counting anonymously").performClick()
        assertEquals(false, toggledTo)
    }

    @Test
    fun noticeDialogShowsPayloadAndSupportsImmediateOptOut() {
        var turnedOff = false

        rule.setContent {
            MaterialTheme {
                AnonymousCounterNoticeDialog(
                    samplePayload = """{"d":true,"m":true,"v":"2.4"}""",
                    onKeepOn = {},
                    onTurnOff = { turnedOff = true },
                )
            }
        }

        rule.onNodeWithText("Anonymous user count").assertIsDisplayed()
        rule.onNodeWithText("""{"d":true,"m":true,"v":"2.4"}""").assertIsDisplayed()
        rule.onNodeWithText("Turn off").performClick()
        assertTrue(turnedOff)
    }
}
