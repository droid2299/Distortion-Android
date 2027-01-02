package com.music.spotui.ui.immersive.pages

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.music.spotui.data.ai.MatchHeadline
import com.music.spotui.data.ai.TasteArtistWeight
import com.music.spotui.data.ai.TasteDnaEngine
import com.music.spotui.data.ai.TasteDnaProfile
import com.music.spotui.data.ai.TasteMatchOutcome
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
    fun tcBug030_emptyPayloadRejectedZeroHistoryShowsInsufficientDataAndEditClearsPriorMatch() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val activeProfile = TasteDnaProfile(
            nickname = "Darryl",
            topArtists = listOf(TasteArtistWeight("Daft Punk", 100)),
            clockQuadrants = listOf(10, 20, 30, 40),
            explorerScore = 72,
            avgBpm = null,
            totalListens = 12,
            archetype = "Midnight Explorer",
        )
        val validFriendCode = TasteDnaEngine.encode(activeProfile.copy(nickname = "Sam"))
        val zeroFriendCode = TasteDnaEngine.encode(
            activeProfile.copy(nickname = "Newbie", topArtists = emptyList(), totalListens = 0),
        )

        var friendInput by mutableStateOf("")
        var matchResult by mutableStateOf<TasteMatchResult?>(null)
        var errorMessage by mutableStateOf<String?>(null)

        rule.setContent {
            MaterialTheme {
                ImmersiveTasteDnaContent(
                    profile = activeProfile,
                    myCode = TasteDnaEngine.encode(activeProfile),
                    nickname = "Darryl",
                    friendCodeInput = friendInput,
                    matchResult = matchResult,
                    errorMessage = errorMessage,
                    onBack = {},
                    onNicknameChange = {},
                    onCopyCode = {},
                    onShareDna = {},
                    onFriendCodeChange = {
                        friendInput = it
                        matchResult = null
                        errorMessage = null
                    },
                    onCompareFriendCode = {
                        val decoded = TasteDnaEngine.decode(friendInput)
                        if (decoded == null) {
                            errorMessage = ctx.getString(app.myspoti.engine.R.string.taste_dna_invalid_code)
                            matchResult = null
                        } else when (val outcome = TasteDnaEngine.compareDnaOrReason(activeProfile, decoded)) {
                            is TasteMatchOutcome.Matched -> {
                                errorMessage = null
                                matchResult = outcome.result
                            }
                            is TasteMatchOutcome.InsufficientHistory -> {
                                errorMessage = ctx.getString(app.myspoti.engine.R.string.taste_dna_insufficient_history)
                                matchResult = null
                            }
                        }
                    },
                    onScanFriendQr = {},
                    onShareMatch = {},
                )
            }
        }

        rule.onNodeWithText("Friend Match").performClick()

        // 1. Empty payload DSTDNA1:e30 shows invalid code and NO match score.
        rule.onNodeWithText("Or paste a DSTDNA1 code").performTextReplacement("DSTDNA1:e30")
        rule.onNodeWithText("Compute Sonic Match").performClick()
        rule.onNodeWithText(ctx.getString(app.myspoti.engine.R.string.taste_dna_invalid_code)).assertIsDisplayed()
        org.junit.Assert.assertNull(matchResult)

        // 2. Valid friend code computes match, then editing clears previous match cleanly.
        rule.onNodeWithText("Or paste a DSTDNA1 code").performTextReplacement(validFriendCode)
        rule.onNodeWithText("Compute Sonic Match").performClick()
        org.junit.Assert.assertNotNull(matchResult)
        rule.onNodeWithText("Or paste a DSTDNA1 code").performTextReplacement(zeroFriendCode)
        org.junit.Assert.assertNull("Editing friend code must clear previous match", matchResult)

        // 3. Valid zero-history code shows insufficient-history error and NO match score.
        rule.onNodeWithText("Compute Sonic Match").performClick()
        rule.onNodeWithText(ctx.getString(app.myspoti.engine.R.string.taste_dna_insufficient_history)).assertIsDisplayed()
        org.junit.Assert.assertNull(matchResult)
    }
}
