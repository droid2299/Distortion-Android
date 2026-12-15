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
import com.music.spotui.data.ai.MatchHeadline
import com.music.spotui.data.ai.TasteArtistWeight
import com.music.spotui.data.ai.TasteDnaEngine
import com.music.spotui.data.ai.TasteDnaProfile
import com.music.spotui.data.ai.TasteMatchResult
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TasteDnaUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun switchesToFriendMatchAndDisplaysMatchResult() {
        var compared = false
        val profile = TasteDnaProfile(
            nickname = "Darryl",
            topArtists = listOf(TasteArtistWeight("Daft Punk", 100), TasteArtistWeight("Justice", 75)),
            clockQuadrants = listOf(10, 20, 30, 40),
            explorerScore = 72,
            avgBpm = null,
            totalListens = 42,
            archetype = "Midnight Explorer",
        )
        val match = TasteMatchResult(
            scorePercent = 88,
            artistOverlapPercent = 80,
            clockSimilarityPercent = 95,
            sharedArtists = listOf("Daft Punk"),
            discoveriesFromFriend = listOf("Parcels"),
            friendName = "Sam",
            headlineKey = MatchHeadline.SOULMATES,
        )

        rule.setContent {
            MaterialTheme {
                ImmersiveTasteDnaContent(
                    profile = profile,
                    myCode = TasteDnaEngine.encode(profile),
                    nickname = "Darryl",
                    friendCodeInput = "DSTDNA1:abc",
                    matchResult = match,
                    errorMessage = null,
                    onBack = {},
                    onNicknameChange = {},
                    onCopyCode = {},
                    onShareDna = {},
                    onFriendCodeChange = {},
                    onCompareFriendCode = { compared = true },
                    onScanFriendQr = {},
                    onShareMatch = {},
                )
            }
        }

        rule.onAllNodesWithText("Taste DNA").onFirst().assertIsDisplayed()
        rule.onNodeWithText("Midnight Explorer").assertIsDisplayed()
        rule.onNodeWithText("72% Explorer · 42 plays").assertIsDisplayed()

        rule.onNodeWithText("Friend Match").performClick()
        rule.onNodeWithText("Compute Sonic Match").performClick()
        assertTrue(compared)

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("88%"))
        rule.onNodeWithText("88%").assertIsDisplayed()
        rule.onNodeWithText("Sonic Soulmates").assertIsDisplayed()
    }
}
