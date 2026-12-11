package com.music.spotui.ui.immersive.pages

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.music.spotui.data.local.DuplicatePlaylistEntry
import com.music.spotui.data.local.HygieneReport
import com.music.spotui.data.local.StaleDownloadEntry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HygieneUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun rendersIssuesAndTriggersDuplicateCleanup() {
        var cleanedDupes = false
        val report = HygieneReport(
            duplicatePlaylistTracks = listOf(
                DuplicatePlaylistEntry("p1", "Workout", "k2", "Blinding Lights", "The Weeknd"),
            ),
            missingPlaylistEntries = emptyList(),
            staleDownloads = listOf(
                StaleDownloadEntry("t1", "Old Song", "Artist", 10L * 1024L * 1024L, 75),
            ),
            duplicateLocalFiles = emptyList(),
            scannedPlaylists = 1,
            scannedDownloads = 1,
            scannedLocalFiles = 0,
        )

        rule.setContent {
            MaterialTheme {
                ImmersiveHygieneContent(
                    report = report,
                    scanning = false,
                    isGuest = false,
                    onBack = {},
                    onRescan = {},
                    onCleanDuplicates = { cleanedDupes = true },
                    onPruneMissing = {},
                    onCleanStaleDownloads = {},
                )
            }
        }

        rule.onAllNodesWithText("Library Hygiene").onFirst().assertIsDisplayed()
        rule.onNodeWithText("2 cleanup opportunities found").assertIsDisplayed()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Remove duplicates"))
        rule.onNodeWithText("Remove duplicates").performClick()
        assertTrue(cleanedDupes)
    }
}
