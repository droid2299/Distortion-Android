package com.music.spotui.ui.immersive.pages

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.music.spotui.data.ai.WrappedEngine
import com.music.spotui.data.ai.WrappedPeriod
import com.music.spotui.data.local.ListenHistory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi", application = Application::class)
class WrappedUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun rendersEmptyStateCleanly() {
        val empty = WrappedEngine.compute(emptyList(), WrappedPeriod.MONTH, isGuest = true)
        rule.setContent {
            MaterialTheme {
                ImmersiveWrappedContent(
                    report = empty,
                    period = WrappedPeriod.MONTH,
                    busy = false,
                    onSelectPeriod = {},
                    onClose = {},
                    onPlayTrack = {},
                    onShare = {},
                    onSavePlaylist = {},
                )
            }
        }
        rule.onNodeWithText("Your story is just starting").assertIsDisplayed()
    }

    @Test fun rendersPopulatedStoryAndPeriodSwitcher() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 12, 4, 21, 0, 0, 0, zone).toInstant().toEpochMilli()
        val listens = listOf(
            ListenHistory.Listen(now - 3_600_000L, "local:1", "Yellow", "Coldplay", "Parachutes", "", 240_000L, ListenHistory.Source.LOCAL, listOf("Coldplay")),
            ListenHistory.Listen(now - 1_800_000L, "local:2", "Viva La Vida", "Coldplay", "Viva", "", 240_000L, ListenHistory.Source.LOCAL, listOf("Coldplay")),
        )
        val report = WrappedEngine.compute(listens, WrappedPeriod.MONTH, isGuest = true, nowMs = now, zone = zone)
        var pickedPeriod = WrappedPeriod.MONTH

        rule.setContent {
            MaterialTheme {
                ImmersiveWrappedContent(
                    report = report,
                    period = WrappedPeriod.MONTH,
                    busy = false,
                    onSelectPeriod = { pickedPeriod = it },
                    onClose = {},
                    onPlayTrack = {},
                    onShare = {},
                    onSavePlaylist = {},
                )
            }
        }

        rule.onNodeWithText("8").assertIsDisplayed()
        rule.onNodeWithText("minutes listened").assertIsDisplayed()
        rule.onNodeWithText("7D").performClick()
        rule.runOnIdle { assertEquals(WrappedPeriod.WEEK, pickedPeriod) }
    }
}
