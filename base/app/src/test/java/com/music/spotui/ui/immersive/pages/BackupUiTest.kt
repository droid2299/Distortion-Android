package com.music.spotui.ui.immersive.pages

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.music.spotui.data.local.BackupRestoreMode
import com.music.spotui.data.local.LocalBackupSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun rendersSummaryTilesAndTogglesRestoreMode() {
        var mode = BackupRestoreMode.MERGE
        var exported = false

        rule.setContent {
            MaterialTheme {
                ImmersiveBackupContent(
                    summary = LocalBackupSummary(
                        listenCount = 42,
                        localPlaylistCount = 5,
                        savedBookmarkCount = 12,
                        searchHistoryCount = 3,
                        hasMoodTags = true,
                        isGuest = true,
                    ),
                    isGuest = true,
                    restoreMode = mode,
                    onSelectRestoreMode = { mode = it },
                    busy = false,
                    banner = null,
                    onBack = {},
                    onStartExport = { exported = true },
                    onStartImport = {},
                )
            }
        }

        rule.onAllNodesWithText("Encrypted Backup").onFirst().assertIsDisplayed()
        rule.onNodeWithText("42").assertIsDisplayed()
        rule.onNodeWithText("5").assertIsDisplayed()
        rule.onNodeWithText("12").assertIsDisplayed()

        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Export Encrypted File"))
        rule.onNodeWithText("Export Encrypted File").performClick()
        assertTrue(exported)

        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Replace"))
        rule.onNodeWithText("Replace").performClick()
        assertEquals(BackupRestoreMode.REPLACE, mode)
    }
}
