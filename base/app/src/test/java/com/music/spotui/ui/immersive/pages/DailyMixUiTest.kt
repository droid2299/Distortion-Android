package com.music.spotui.ui.immersive.pages

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.myspoti.engine.R
import com.music.spotui.data.ai.DailyMixSnapshot
import com.music.spotui.data.ai.DailyMixTrack
import com.music.spotui.data.ai.DaySlot
import com.music.spotui.data.ai.GeneratedMix
import com.music.spotui.data.ai.GeneratedSessionTracker
import com.music.spotui.data.local.ListenHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi", application = Application::class)
class DailyMixUiTest {
    @get:Rule val rule = createComposeRule()

    private fun sampleMix() = GeneratedMix(
        id = "daylist",
        title = "Velvet Late-Night Mix",
        subtitle = "Coldplay and Keane · ~112 BPM",
        reason = "Built on-device from your late night habits (12 plays) · 100% private",
        isDaylist = true,
        tone = 3,
        coverUri = "",
        coverCollage = emptyList(),
        tracks = listOf(
            DailyMixTrack("k1", "Yellow", "Coldplay", listOf("Coldplay"), "Parachutes", "", "1234567890123456789012", ListenHistory.Source.SPOTIFY, 5, 10.0),
            DailyMixTrack("k2", "Somewhere Only We Know", "Keane", listOf("Keane"), "Hopes and Fears", "", "1234567890123456789013", ListenHistory.Source.LOCAL, 3, 8.0),
        ),
        avgBpm = 112,
        moodLabel = "Chill",
    )

    @Test fun unavailableRowRemainsVisibleAndCanBeRetried() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        var picked = -1
        rule.setContent {
            MaterialTheme {
                ImmersiveDailyMixContent(
                    mix = sampleMix(), isGuest = true, playingNow = true, playingHere = true,
                    currentUri = "k2", onBack = {}, onPlay = { index, _ -> picked = index },
                    onPause = {}, onResume = {}, onSaveLocal = {}, onSaveSpotify = null,
                    unavailableKeys = setOf("k1"),
                )
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.ai_mix_play_failed), substring = true).assertIsDisplayed()
        rule.onNodeWithText("Yellow").performClick()
        rule.runOnIdle { assertEquals(0, picked) }
    }

    @Test fun dailyMixHomeSectionOpensTappedMix() {
        var opened = ""
        val mix = sampleMix()
        val snapshot = DailyMixSnapshot(
            date = LocalDate.of(2026, 12, 4),
            slot = DaySlot.LATE_NIGHT,
            isGuest = true,
            totalListens = 12,
            daylist = mix,
            dailyMixes = listOf(mix.copy(id = "daily-mix-1", title = "Daily Mix 1", isDaylist = false)),
        )
        rule.setContent {
            MaterialTheme {
                DailyMixHomeSection(snapshot = snapshot, onOpenMix = { opened = it })
            }
        }
        rule.onNodeWithText("Made on this device").assertIsDisplayed()
        rule.onNodeWithText("Velvet Late-Night Mix").performClick()
        rule.runOnIdle { assertEquals("daylist", opened) }
    }

    @Test fun dailyMixContentRendersHeaderTracksAndActions() {
        var playCalls = 0
        var pickedIndex = -1
        var saveLocalCalls = 0
        val mix = sampleMix()
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        rule.setContent {
            MaterialTheme {
                ImmersiveDailyMixContent(
                    mix = mix,
                    isGuest = true,
                    playingNow = false,
                    playingHere = false,
                    currentUri = "",
                    onBack = {},
                    onPlay = { index, _ -> playCalls++; pickedIndex = index },
                    onPause = {},
                    onResume = {},
                    onSaveLocal = { saveLocalCalls++ },
                    onSaveSpotify = null,
                )
            }
        }
        rule.onAllNodesWithText("Velvet Late-Night Mix").onFirst().assertIsDisplayed()
        rule.onNodeWithText("Yellow").assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.immersive_shell_play)).performClick()
        rule.onNodeWithText("Yellow").performClick()
        rule.onNodeWithContentDescription(ctx.getString(R.string.ai_mix_save_local)).performClick()
        rule.onNodeWithContentDescription(ctx.getString(R.string.ai_mix_why_button)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.ai_mix_why_title)).assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(2, playCalls)
            assertEquals(0, pickedIndex)
            assertEquals(1, saveLocalCalls)
        }
    }

    @Test fun playingMixShowsPauseAndPausesWithoutRestarting() {
        var pauses = 0
        var starts = 0
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        rule.setContent {
            MaterialTheme {
                ImmersiveDailyMixContent(
                    mix = sampleMix(), isGuest = true, playingNow = true, playingHere = true,
                    currentUri = "spotify:track:1234567890123456789012", onBack = {},
                    onPlay = { _, _ -> starts++ }, onPause = { pauses++ }, onResume = {},
                    onSaveLocal = {}, onSaveSpotify = null,
                )
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.notif_action_pause)).performClick()
        rule.runOnIdle { assertEquals(1, pauses); assertEquals(0, starts) }
    }

    @Test fun bug013_sameTitleDifferentOrderRevisionShowsPlayInsteadOfResume() {
        val original = sampleMix()
        val reordered = original.copy(tracks = original.tracks.reversed())
        GeneratedSessionTracker.clear()
        try {
            val origRev = GeneratedSessionTracker.computeRevision(original.title, original.tracks.map { it.key })
            GeneratedSessionTracker.markStarted(original.title, origRev)

            assertTrue(
                GeneratedSessionTracker.isRevisionActive(
                    mixTitle = original.title,
                    orderedKeys = original.tracks.map { it.key },
                    isLocalActive = true,
                    localContextName = original.title,
                    nowPlayingContextUri = "",
                    nowPlayingContextName = "",
                    knownContextName = { "" },
                ),
            )
            assertFalse(
                GeneratedSessionTracker.isRevisionActive(
                    mixTitle = reordered.title,
                    orderedKeys = reordered.tracks.map { it.key },
                    isLocalActive = true,
                    localContextName = original.title,
                    nowPlayingContextUri = "",
                    nowPlayingContextName = "",
                    knownContextName = { "" },
                ),
            )
        } finally {
            GeneratedSessionTracker.clear()
        }
    }

    @Test fun bug015_saveButtonDisabledWhileSavingPreventsDuplicateSubmits() {
        var saveCalls = 0
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        rule.setContent {
            MaterialTheme {
                ImmersiveDailyMixContent(
                    mix = sampleMix(),
                    isGuest = false,
                    playingNow = false,
                    playingHere = false,
                    currentUri = "",
                    onBack = {},
                    onPlay = { _, _ -> },
                    onPause = {},
                    onResume = {},
                    onSaveLocal = {},
                    onSaveSpotify = { saveCalls++ },
                    saving = true,
                )
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.ai_mix_save_spotify)).performClick()
        rule.runOnIdle { assertEquals("Disabled Save button must ignore taps while in flight", 0, saveCalls) }
    }
}
