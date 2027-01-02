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

    @Test
    fun tcBug027_reducedExportDisplaysDisclosureAndQrMatchesDecodedPayload() {
        val cjkArtists = (0..9).map { digit ->
            TasteArtistWeight(name = "音".repeat(31) + digit.toString(), weight = 100)
        }
        val profile = TasteDnaProfile(
            nickname = "Listener",
            topArtists = cjkArtists,
            clockQuadrants = listOf(25, 25, 25, 25),
            explorerScore = 50,
            avgBpm = null,
            totalListens = 10,
            archetype = "Daylight Nomad",
        )
        val export = TasteDnaEngine.encodeDetailed(profile)
        val decoded = requireNotNull(TasteDnaEngine.decode(export.code))
        org.junit.Assert.assertEquals(export.exportedProfile, decoded)
        assertTrue(export.omittedArtistCount >= 1)

        // QR bitmap renders cleanly for bounded exported code and rejects >1400-char code.
        val qr = com.music.spotui.ui.components.TasteDnaShareCard.renderQrBitmap(export.code, 256)
        org.junit.Assert.assertNotNull(qr)
        qr?.recycle()
        org.junit.Assert.assertNull(
            com.music.spotui.ui.components.TasteDnaShareCard.renderQrBitmap(export.code + "A".repeat(1401), 256),
        )

        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val disclosure = requireNotNull(formatExportDisclosure(ctx, export))
        org.junit.Assert.assertTrue(
            "Disclosure should mention omitted artist: $disclosure",
            disclosure.contains("1 lower-ranked artist omitted"),
        )

        // Verify combined artist + text disclosure formatting when both are reduced.
        val combinedExport = export.copy(trimmedNickname = true)
        val combinedDisclosure = requireNotNull(formatExportDisclosure(ctx, combinedExport))
        org.junit.Assert.assertTrue(
            "Combined disclosure must mention both omitted artist and shortened label: $combinedDisclosure",
            combinedDisclosure.contains("1 lower-ranked artist omitted") && combinedDisclosure.contains("shortened"),
        )
        val multiCombinedDisclosure = requireNotNull(formatExportDisclosure(ctx, export.copy(omittedArtistCount = 2, trimmedArchetype = true)))
        org.junit.Assert.assertTrue(
            multiCombinedDisclosure.contains("2 lower-ranked artists omitted") && multiCombinedDisclosure.contains("shortened"),
        )
        org.junit.Assert.assertNull(
            formatExportDisclosure(ctx, export.copy(omittedArtistCount = 0, trimmedNickname = false, trimmedArchetype = false)),
        )

        rule.setContent {
            MaterialTheme {
                ImmersiveTasteDnaContent(
                    profile = export.exportedProfile,
                    myCode = export.code,
                    nickname = export.exportedProfile.nickname,
                    friendCodeInput = "",
                    matchResult = null,
                    errorMessage = null,
                    exportDisclosure = disclosure,
                    onBack = {},
                    onNicknameChange = {},
                    onCopyCode = {},
                    onShareDna = {},
                    onFriendCodeChange = {},
                    onCompareFriendCode = {},
                    onScanFriendQr = {},
                    onShareMatch = {},
                )
            }
        }

        rule.onNode(hasScrollAction()).performScrollToNode(hasText(disclosure))
        rule.onNodeWithText(disclosure).assertIsDisplayed()
    }

    @Test
    fun tcBug031_shareButtonsDisabledWhileSharingAndLocalizedFailureMessagesFormatted() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val writeMsg = formatShareFailureMessage(
            ctx,
            com.music.spotui.ui.components.TasteDnaShareCard.ShareOutcome.Failed(
                com.music.spotui.ui.components.TasteDnaShareCard.ShareFailureReason.WRITE_FAILED,
            ),
        )
        val launchMsg = formatShareFailureMessage(
            ctx,
            com.music.spotui.ui.components.TasteDnaShareCard.ShareOutcome.Failed(
                com.music.spotui.ui.components.TasteDnaShareCard.ShareFailureReason.LAUNCH_FAILED,
            ),
        )
        assertTrue(writeMsg.isNotBlank())
        assertTrue(launchMsg.isNotBlank())
        org.junit.Assert.assertNotEquals(writeMsg, launchMsg)

        var shareDnaCalls = 0
        var shareMatchCalls = 0
        val profile = TasteDnaProfile(
            nickname = "Darryl",
            topArtists = listOf(TasteArtistWeight("Daft Punk", 100)),
            clockQuadrants = listOf(10, 20, 30, 40),
            explorerScore = 72,
            avgBpm = null,
            totalListens = 12,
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
                    friendCodeInput = "",
                    matchResult = match,
                    errorMessage = null,
                    sharing = true,
                    onBack = {},
                    onNicknameChange = {},
                    onCopyCode = {},
                    onShareDna = { shareDnaCalls++ },
                    onFriendCodeChange = {},
                    onCompareFriendCode = {},
                    onScanFriendQr = {},
                    onShareMatch = { shareMatchCalls++ },
                )
            }
        }

        // Double-tap while sharing=true must not launch duplicate DNA share.
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Share card"))
        rule.onNodeWithText("Share card").performClick()
        rule.onNodeWithText("Share card").performClick()
        org.junit.Assert.assertEquals(0, shareDnaCalls)

        // Switch to Friend Match and verify Share match poster is also disabled while sharing=true.
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Friend Match"))
        rule.onNodeWithText("Friend Match").performClick()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Share match poster"))
        rule.onNodeWithText("Share match poster").performClick()
        org.junit.Assert.assertEquals(0, shareMatchCalls)
    }
}
