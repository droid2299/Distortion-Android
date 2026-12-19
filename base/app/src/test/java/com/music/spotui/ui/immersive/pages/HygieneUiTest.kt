package com.music.spotui.ui.immersive.pages

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.music.spotui.data.local.DuplicateMatchKind
import com.music.spotui.data.local.DuplicatePlaylistEntry
import com.music.spotui.data.local.HygieneReport
import com.music.spotui.data.local.HygieneScanHealth
import com.music.spotui.data.local.HygieneSourceHealth
import com.music.spotui.data.local.MissingPlaylistEntry
import com.music.spotui.data.local.StaleDownloadEntry
import com.music.spotui.data.local.UriPresence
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
    fun defaultsDuplicatesUncheckedDisplaysDetailsAndRequiresExplicitSelectionAndConfirmation() {
        var cleanedEntries: List<DuplicatePlaylistEntry> = emptyList()
        val exactDup = DuplicatePlaylistEntry(
            playlistId = "p1",
            playlistName = "Workout",
            itemKey = "k2",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            uri = "file:///music/blinding.flac",
            sourceLabel = "Local file",
            durationMs = 200_000L,
            occurrenceIndex = 2,
            matchKind = DuplicateMatchKind.EXACT_URI,
        )
        val possibleDup = DuplicatePlaylistEntry(
            playlistId = "p1",
            playlistName = "Workout",
            itemKey = "k3",
            title = "Dreams",
            artist = "Fleetwood Mac",
            album = "Greatest Hits",
            uri = "file:///music/dreams_gh.flac",
            sourceLabel = "Local file",
            durationMs = 258_000L,
            occurrenceIndex = 3,
            matchKind = DuplicateMatchKind.POSSIBLE_METADATA,
        )
        val report = HygieneReport(
            duplicatePlaylistTracks = listOf(exactDup, possibleDup),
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

        // Both exact repeated URI and possible metadata match must default UNCHECKED -> button shows (0) and is disabled.
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Remove selected (0)"))
        rule.onNodeWithText("Remove selected (0)").assertIsNotEnabled()

        // Separate section headers & full metadata (album, source, duration, occurrence) are shown; metadata row never called exact.
        rule.onNodeWithText("Repeated URI (same file)").assertIsDisplayed()
        rule.onNodeWithText("Possible matches (different files — review before removing)").assertIsDisplayed()
        rule.onNodeWithText("Same URI · #2 · After Hours · Local file · 3:20").assertIsDisplayed()
        rule.onNodeWithText("Possible match · #3 · Greatest Hits · Local file · 4:18").assertIsDisplayed()

        // Explicitly select only the exact duplicate and confirm removal.
        rule.onNodeWithText("Blinding Lights · Workout").performClick()
        rule.onNodeWithText("Remove selected (1)").performClick()

        // Confirmation dialog must appear showing selected details before anything is cleaned.
        assertEquals(emptyList<DuplicatePlaylistEntry>(), cleanedEntries)
        rule.onNodeWithText("Confirm cleanup").assertIsDisplayed()
        rule.onNodeWithText("Remove").performClick()

        assertEquals(listOf(exactDup), cleanedEntries)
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

    @Test
    fun reg002B_onlyVerifiedMissingLinksCanBeSelectedAndConfirmed() {
        var prunedEntries: List<MissingPlaylistEntry> = emptyList()
        val verifiedMissing = MissingPlaylistEntry(
            playlistId = "p1",
            playlistName = "Local List",
            itemKey = "k_deleted",
            title = "Confirmed Deleted",
            artist = "Artist",
            uri = "file:///music/gone.mp3",
            presence = UriPresence.MISSING,
        )
        val uncertainEntry = MissingPlaylistEntry(
            playlistId = "p1",
            playlistName = "Local List",
            itemKey = "k_unknown",
            title = "Transient Provider Error",
            artist = "Artist",
            uri = "content://media/external/audio/media/77",
            presence = UriPresence.UNKNOWN,
        )
        val report = HygieneReport(
            duplicatePlaylistTracks = emptyList(),
            missingPlaylistEntries = listOf(verifiedMissing, uncertainEntry),
            staleDownloads = emptyList(),
            duplicateLocalFiles = emptyList(),
            scannedPlaylists = 1,
            scannedDownloads = 0,
            scannedLocalFiles = 1,
        )

        rule.setContent {
            MaterialTheme {
                ImmersiveHygieneContent(
                    report = report,
                    scanning = false,
                    isGuest = true,
                    onBack = {},
                    onRescan = {},
                    onCleanDuplicates = {},
                    onPruneMissing = { prunedEntries = it },
                    onCleanStaleDownloads = {},
                )
            }
        }

        // Only the verified missing link is offered; transient/UNKNOWN link is never selectable.
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Prune selected (0)"))
        rule.onNodeWithText("Prune selected (0)").assertIsNotEnabled()
        rule.onNodeWithText("Confirmed Deleted · Local List").assertIsDisplayed()
        rule.onNodeWithText("Transient Provider Error · Local List").assertDoesNotExist()

        // Explicitly select the verified missing link and confirm removal.
        rule.onNodeWithText("Confirmed Deleted · Local List").performClick()
        rule.onNodeWithText("Prune selected (1)").performClick()
        assertEquals(emptyList<MissingPlaylistEntry>(), prunedEntries)
        rule.onNodeWithText("Confirm cleanup").assertIsDisplayed()
        rule.onNodeWithText("Remove").performClick()

        assertEquals(listOf(verifiedMissing), prunedEntries)
    }

    @Test
    fun bug024B_disablesDoubleSubmitUntilNextScanReport() {
        var submitCount = 0
        val dup = DuplicatePlaylistEntry(
            playlistId = "p1",
            playlistName = "Mix",
            itemKey = "k2",
            title = "Song One",
            artist = "Artist",
            uri = "file:///music/one.flac",
            occurrenceIndex = 2,
            matchKind = DuplicateMatchKind.EXACT_URI,
        )
        val report = HygieneReport(
            duplicatePlaylistTracks = listOf(dup),
            missingPlaylistEntries = emptyList(),
            staleDownloads = emptyList(),
            duplicateLocalFiles = emptyList(),
            scannedPlaylists = 1,
            scannedDownloads = 0,
            scannedLocalFiles = 1,
            scanGeneration = 7L,
        )

        rule.setContent {
            MaterialTheme {
                ImmersiveHygieneContent(
                    report = report,
                    scanning = false,
                    cleaning = false,
                    isGuest = true,
                    onBack = {},
                    onRescan = {},
                    onCleanDuplicates = { submitCount++ },
                    onPruneMissing = {},
                    onCleanStaleDownloads = {},
                )
            }
        }

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Remove selected (0)"))
        rule.onNodeWithText("Song One · Mix").performClick()
        rule.onNodeWithText("Remove selected (1)").performClick()
        rule.onNodeWithText("Confirm cleanup").assertIsDisplayed()
        rule.onNodeWithText("Remove").performClick()

        assertEquals(1, submitCount)
        // Double-submit for the same scan generation must be disabled until a fresh report arrives.
        rule.onNodeWithText("Remove selected (1)").assertIsNotEnabled()
    }

    @Test
    fun bug025B_displaysCleanupProgressAndRendersLargeLazyList() {
        val largeDups = (1..300).map { i ->
            DuplicatePlaylistEntry(
                playlistId = "p1",
                playlistName = "Big Mix",
                itemKey = "k_$i",
                title = "Track $i",
                artist = "Artist",
                uri = "file:///music/dup.flac",
                occurrenceIndex = i + 1,
                matchKind = DuplicateMatchKind.EXACT_URI,
            )
        }
        val report = HygieneReport(
            duplicatePlaylistTracks = largeDups,
            missingPlaylistEntries = emptyList(),
            staleDownloads = emptyList(),
            duplicateLocalFiles = emptyList(),
            scannedPlaylists = 1,
            scannedDownloads = 0,
            scannedLocalFiles = 1,
            scanGeneration = 9L,
        )

        rule.setContent {
            MaterialTheme {
                ImmersiveHygieneContent(
                    report = report,
                    scanning = false,
                    cleaning = true,
                    cleanupProgress = 120 to 300,
                    isGuest = true,
                    onBack = {},
                    onRescan = {},
                    onCleanDuplicates = {},
                    onPruneMissing = {},
                    onCleanStaleDownloads = {},
                )
            }
        }

        // Progress banner must show live batch progress.
        rule.onNodeWithText("120 / 300").assertIsDisplayed()
        // Rows are hoisted into LazyColumn items so the 300th row is not eagerly composed while at top.
        rule.onNodeWithText("Track 300 · Big Mix").assertDoesNotExist()
    }

    @Test
    fun bug026B_coordinatorCancelsSupersededScanClearsBusyInFinallyAndPublishesLatestMode() = kotlinx.coroutines.runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val published = mutableListOf<HygieneReport>()
        val busyStates = mutableListOf<Boolean>()
        var isGuest = true
        var mediaPerm = true
        var firstCancelled = false

        val coordinator = HygieneScanCoordinator(
            scope = this,
            currentIsGuest = { isGuest },
            checkMediaPermission = { mediaPerm },
            runScan = { guestMode, refresh ->
                org.junit.Assert.assertTrue(refresh)
                if (guestMode) {
                    try {
                        gate.await()
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        firstCancelled = true
                        throw ce
                    }
                }
                HygieneReport(
                    duplicatePlaylistTracks = emptyList(),
                    missingPlaylistEntries = emptyList(),
                    staleDownloads = emptyList(),
                    duplicateLocalFiles = emptyList(),
                    scannedPlaylists = if (guestMode) 1 else 2,
                    scannedDownloads = 0,
                    scannedLocalFiles = if (guestMode) 1 else 5,
                )
            },
            onScanningChanged = { busyStates += it },
            onReportPublished = { published += it },
        )

        // Start slow guest scan, then supersede with signed-in scan -> first scan must be cancelled.
        val firstJob = coordinator.trigger(refresh = true)
        kotlinx.coroutines.yield()
        isGuest = false
        val secondJob = coordinator.trigger(refresh = true)
        secondJob.join()
        firstJob.join()

        org.junit.Assert.assertTrue("Superseded scan must be cancelled", firstCancelled)
        assertEquals(1, published.size)
        assertEquals(5, published.single().scannedLocalFiles)
        org.junit.Assert.assertFalse("Busy flag must be cleared in finally", busyStates.last())
    }
}
