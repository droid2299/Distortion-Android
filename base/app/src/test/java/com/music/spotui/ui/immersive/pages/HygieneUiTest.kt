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
import com.music.spotui.data.local.HygieneScanHealth
import com.music.spotui.data.local.HygieneSourceHealth
import com.music.spotui.data.local.StaleDownloadEntry
import org.junit.Assert.assertEquals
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
    fun requiresSelectionAndConfirmationBeforeRemovingDuplicates() {
        var cleanedEntries: List<DuplicatePlaylistEntry> = emptyList()
        val firstDup = DuplicatePlaylistEntry("p1", "Workout", "k2", "Blinding Lights", "The Weeknd")
        val secondDup = DuplicatePlaylistEntry("p1", "Workout", "k3", "Save Your Tears", "The Weeknd")
        val report = HygieneReport(
            duplicatePlaylistTracks = listOf(firstDup, secondDup),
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
                    onCleanDuplicates = { cleanedEntries = it },
                    onPruneMissing = {},
                    onCleanStaleDownloads = {},
                )
            }
        }

        rule.onAllNodesWithText("Library Hygiene").onFirst().assertIsDisplayed()
        rule.onNodeWithText("3 cleanup opportunities found").assertIsDisplayed()

        // Uncheck the second duplicate so only the first is removed.
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Remove selected (2)"))
        rule.onNodeWithText("Save Your Tears · Workout").performClick()
        rule.onNodeWithText("Remove selected (1)").performClick()

        // Confirmation dialog must appear and nothing should be cleaned until confirmed.
        assertEquals(emptyList<DuplicatePlaylistEntry>(), cleanedEntries)
        rule.onNodeWithText("Confirm cleanup").assertIsDisplayed()
        rule.onNodeWithText("Remove").performClick()

        assertEquals(listOf(firstDup), cleanedEntries)
    }

    @Test
    fun bug022A_unreadableHistoryShowsIncompleteWarningAndRetryInsteadOfSpotless() {
        var retries = 0
        val report = HygieneReport(
            duplicatePlaylistTracks = emptyList(),
            missingPlaylistEntries = emptyList(),
            staleDownloads = emptyList(),
            duplicateLocalFiles = emptyList(),
            scannedPlaylists = 1,
            scannedDownloads = 1,
            scannedLocalFiles = 5,
            scanHealth = HygieneScanHealth(
                playlists = HygieneSourceHealth.OK,
                localMedia = HygieneSourceHealth.OK,
                offlineIndex = HygieneSourceHealth.OK,
                listenHistory = HygieneSourceHealth.READ_ERROR,
            ),
        )

        rule.setContent {
            MaterialTheme {
                ImmersiveHygieneContent(
                    report = report,
                    scanning = false,
                    isGuest = false,
                    onBack = {},
                    onRescan = { retries++ },
                    onCleanDuplicates = {},
                    onPruneMissing = {},
                    onCleanStaleDownloads = {},
                )
            }
        }

        rule.onNodeWithText("Incomplete scan · partial results").assertIsDisplayed()
        rule.onNodeWithText("Partial scan warning").assertIsDisplayed()
        rule.onNodeWithText("Your library is spotless").assertDoesNotExist()
        rule.onNodeWithText("Retry scan").performClick()
        assertEquals(1, retries)

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Downloads protected — complete verified scan required"))
        rule.onNodeWithText("Downloads protected — complete verified scan required").assertIsDisplayed()
    }

    @Test
    fun bug022B_deniedMediaPermissionShowsPlaylistOnlyPartialWarningAndDisablesStaleAutoSelection() {
        var staleCleaned: List<StaleDownloadEntry> = emptyList()
        val report = HygieneReport(
            duplicatePlaylistTracks = listOf(
                DuplicatePlaylistEntry("p1", "Accessible Playlist", "k2", "Repeat Song", "Band"),
            ),
            missingPlaylistEntries = emptyList(),
            staleDownloads = listOf(
                StaleDownloadEntry("t1", "Protected Download", "Artist", 9L * 1024L * 1024L, 90),
            ),
            duplicateLocalFiles = emptyList(),
            scannedPlaylists = 1,
            scannedDownloads = 1,
            scannedLocalFiles = 0,
            scanHealth = HygieneScanHealth(
                playlists = HygieneSourceHealth.OK,
                localMedia = HygieneSourceHealth.PERMISSION_DENIED,
                offlineIndex = HygieneSourceHealth.OK,
                listenHistory = HygieneSourceHealth.OK,
            ),
        )

        rule.setContent {
            MaterialTheme {
                ImmersiveHygieneContent(
                    report = report,
                    scanning = false,
                    isGuest = false,
                    onBack = {},
                    onRescan = {},
                    onCleanDuplicates = {},
                    onPruneMissing = {},
                    onCleanStaleDownloads = { staleCleaned = it },
                )
            }
        }

        rule.onNodeWithText("Incomplete scan · partial results").assertIsDisplayed()
        rule.onNodeWithText("Your library is spotless").assertDoesNotExist()
        rule.onNodeWithText(
            "Media permission denied — playlist-only scan shown while offline downloads remain protected.",
        ).assertIsDisplayed()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Downloads protected — complete verified scan required"))
        rule.onNodeWithText("Downloads protected — complete verified scan required").assertIsDisplayed()
        rule.onNodeWithText("Delete selected (1 · 9.0 MB)").assertDoesNotExist()
        assertEquals(emptyList<StaleDownloadEntry>(), staleCleaned)
    }
}
