package com.music.spotui.ui.immersive.pages

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.music.spotui.data.ai.MatchHeadline
import com.music.spotui.data.ai.TasteArtistWeight
import com.music.spotui.data.ai.TasteDnaEngine
import com.music.spotui.data.ai.TasteDnaProfile
import com.music.spotui.data.ai.TasteMatchResult
import com.music.spotui.data.local.ListenHistory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    fun tcBug028A_tenThousandListensAndTwentyKeystrokesLoadHistoryOnceOffMainAndFinalQrMatchesFinalNickname() {
        TasteDnaEngine.clearSessionCache()
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "ui-dna-io") }
        val compExec = Executors.newSingleThreadExecutor { r -> Thread(r, "ui-dna-comp") }
        try {
            val base = Instant.parse("2026-12-10T20:00:00Z").toEpochMilli()
            val tenThousand = List(10_000) { idx ->
                val artist = "Artist ${idx % 12}"
                ListenHistory.Listen(
                    atMs = base + idx * 1_000L,
                    key = "k${idx % 100}",
                    title = "Track ${idx % 100}",
                    artist = artist,
                    album = "Album",
                    cover = "",
                    playedMs = 180_000L,
                    source = ListenHistory.Source.LOCAL,
                    artists = listOf(artist),
                )
            }
            val historyLoads = AtomicInteger(0)
            val historyReadOnMain = AtomicBoolean(false)
            val qrRenderOnMain = AtomicBoolean(false)
            val renderedCodes = CopyOnWriteArrayList<String>()

            rule.setContent {
                MaterialTheme {
                    ImmersiveTasteDnaScreenHost(
                        onBack = {},
                        isGuest = true,
                        sessionGenerationOverride = 1L,
                        historyRevisionOverride = 1L,
                        ownerKeyOverride = "guest",
                        ioDispatcher = ioExec.asCoroutineDispatcher(),
                        computeDispatcher = compExec.asCoroutineDispatcher(),
                        historyLoader = {
                            if (Looper.getMainLooper().isCurrentThread) historyReadOnMain.set(true)
                            historyLoads.incrementAndGet()
                            tenThousand
                        },
                        renderQr = { code ->
                            kotlinx.coroutines.withContext(compExec.asCoroutineDispatcher()) {
                                if (Looper.getMainLooper().isCurrentThread) qrRenderOnMain.set(true)
                                renderedCodes.add(code)
                                Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                            }
                        },
                    )
                }
            }

            // Wait for background load & initial QR render to complete.
            rule.waitUntil(timeoutMillis = 5_000L) {
                historyLoads.get() == 1 && renderedCodes.isNotEmpty()
            }
            rule.waitForIdle()
            rule.onNodeWithText("Artist 0").assertIsDisplayed()

            // Type 20 characters sequentially into the nickname field.
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Card nickname"))
            val expected = StringBuilder()
            for (i in 1..20) {
                expected.append(('A' + (i - 1) % 26))
                rule.onNodeWithText("Card nickname").performTextReplacement(expected.toString())
            }

            val finalNick = expected.toString()
            rule.waitUntil(timeoutMillis = 5_000L) {
                renderedCodes.lastOrNull()?.let { TasteDnaEngine.decode(it)?.nickname == finalNick } == true
            }
            rule.waitForIdle()

            assertEquals("20 keystrokes must NOT reload 10,000 listens", 1, historyLoads.get())
            assertFalse("History must never be read on main thread", historyReadOnMain.get())
            assertFalse("QR generation must never run on main thread", qrRenderOnMain.get())
            assertEquals(finalNick, TasteDnaEngine.decode(renderedCodes.last())?.nickname)
            rule.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Offline Taste DNA QR code"))
            rule.onNodeWithContentDescription("Offline Taste DNA QR code").assertIsDisplayed()
        } finally {
            TasteDnaEngine.clearSessionCache()
            ioExec.shutdownNow()
            compExec.shutdownNow()
        }
    }

    @Test
    fun tcBug028B_rotateDuringGenerationThenSwitchSessionClearsStaleBitmapAndNeverReadsHistoryOnMain() {
        TasteDnaEngine.clearSessionCache()
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "ui-dna-io-b") }
        val compExec = Executors.newSingleThreadExecutor { r -> Thread(r, "ui-dna-comp-b") }
        try {
            val base = Instant.parse("2026-12-10T21:00:00Z").toEpochMilli()
            fun singleListen(artist: String) = listOf(
                ListenHistory.Listen(
                    atMs = base,
                    key = "k:$artist",
                    title = "Track $artist",
                    artist = artist,
                    album = "Album",
                    cover = "",
                    playedMs = 180_000L,
                    source = ListenHistory.Source.LOCAL,
                    artists = listOf(artist),
                ),
            )

            val historyLoads = AtomicInteger(0)
            val historyReadOnMain = AtomicBoolean(false)
            val sessionAQrEntered = CompletableDeferred<Unit>()
            val sessionAQrGate = CompletableDeferred<Unit>()
            val sessionAQrBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            val sessionBQrRendered = AtomicBoolean(false)

            var mounted by mutableStateOf(true)
            var sessionGen by mutableLongStateOf(1L)
            var ownerKey by mutableStateOf("acctA")

            rule.setContent {
                MaterialTheme {
                    if (mounted) {
                        ImmersiveTasteDnaScreenHost(
                            onBack = {},
                            isGuest = false,
                            sessionGenerationOverride = sessionGen,
                            historyRevisionOverride = 1L,
                            ownerKeyOverride = ownerKey,
                            ioDispatcher = ioExec.asCoroutineDispatcher(),
                            computeDispatcher = compExec.asCoroutineDispatcher(),
                            historyLoader = {
                                if (Looper.getMainLooper().isCurrentThread) historyReadOnMain.set(true)
                                historyLoads.incrementAndGet()
                                if (ownerKey == "acctA") singleListen("Alpha Artist") else singleListen("Beta Artist")
                            },
                            renderQr = { code ->
                                kotlinx.coroutines.withContext(compExec.asCoroutineDispatcher()) {
                                    val decoded = TasteDnaEngine.decode(code)
                                    val isSessionA = decoded?.topArtists?.any { it.name == "Alpha Artist" } == true
                                    if (isSessionA) {
                                        sessionAQrEntered.complete(Unit)
                                        sessionAQrGate.await()
                                        sessionAQrBitmap
                                    } else {
                                        sessionBQrRendered.set(true)
                                        Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                                    }
                                }
                            },
                        )
                    }
                }
            }

            // Wait until Session A profile loads and QR generation starts.
            rule.waitUntil(timeoutMillis = 5_000L) { sessionAQrEntered.isCompleted }
            assertEquals(1, historyLoads.get())

            // Simulate rotation during QR generation (unmount + remount same sessionKey/historyRevision):
            // must hit revision cache (still 1 history load!).
            rule.runOnUiThread { mounted = false }
            rule.waitForIdle()
            rule.runOnUiThread { mounted = true }
            rule.waitForIdle()
            assertEquals("Rotation within same session/revision must not reload history", 1, historyLoads.get())

            // Now switch session from acctA -> acctB while Session A's slow QR gate is still pending.
            rule.runOnUiThread {
                TasteDnaEngine.clearSessionCache()
                sessionGen = 2L
                ownerKey = "acctB"
            }
            // Release Session A's stale QR gate right after switching session.
            sessionAQrGate.complete(Unit)

            rule.waitUntil(timeoutMillis = 5_000L) { sessionBQrRendered.get() }
            rule.waitForIdle()

            assertFalse("History must never be read on main thread", historyReadOnMain.get())
            assertEquals("Session B should trigger exactly one new load", 2, historyLoads.get())
            rule.onNodeWithText("Beta Artist").assertIsDisplayed()
            assertTrue(
                "Alpha Artist from retired session must not remain visible",
                rule.onAllNodesWithText("Alpha Artist").fetchSemanticsNodes().isEmpty(),
            )
        } finally {
            TasteDnaEngine.clearSessionCache()
            ioExec.shutdownNow()
            compExec.shutdownNow()
        }
    }

    @Test
    fun tcBug032_uiDisplaysPlayWeightedLocalBpmAndClearsAfterPermissionRevocation() {
        TasteDnaEngine.clearSessionCache()
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "ui-dna-032-io") }
        val compExec = Executors.newSingleThreadExecutor { r -> Thread(r, "ui-dna-032-comp") }
        try {
            val base = Instant.parse("2026-12-10T20:00:00Z").toEpochMilli()
            val t120 = com.music.spotui.data.local.LocalTrack(
                301L,
                android.net.Uri.parse("content://media/external/audio/media/301"),
                "Fast FLAC",
                "Artist",
                "Album",
                180_000L,
                android.net.Uri.EMPTY,
                mediaStoreId = 301L,
            )
            val t90 = com.music.spotui.data.local.LocalTrack(
                302L,
                android.net.Uri.parse("content://media/external/audio/media/302"),
                "Chill FLAC",
                "Artist",
                "Album",
                180_000L,
                android.net.Uri.EMPTY,
                mediaStoreId = 302L,
            )
            val listens = listOf(
                ListenHistory.Listen(base, "local:ms:301", "Fast FLAC", "Artist", "Album", "", 180_000L, ListenHistory.Source.LOCAL, listOf("Artist"), mediaUri = t120.uri.toString(), mediaStoreId = 301L),
                ListenHistory.Listen(base + 60_000L, "local:ms:301", "Fast FLAC", "Artist", "Album", "", 180_000L, ListenHistory.Source.LOCAL, listOf("Artist"), mediaUri = t120.uri.toString(), mediaStoreId = 301L),
                ListenHistory.Listen(base + 120_000L, "local:ms:302", "Chill FLAC", "Artist", "Album", "", 180_000L, ListenHistory.Source.LOCAL, listOf("Artist"), mediaUri = t90.uri.toString(), mediaStoreId = 302L),
            )
            var hasPerm by mutableStateOf(true)

            rule.setContent {
                MaterialTheme {
                    ImmersiveTasteDnaScreenHost(
                        onBack = {},
                        isGuest = true,
                        sessionGenerationOverride = 1L,
                        historyRevisionOverride = 1L,
                        ownerKeyOverride = "guest",
                        hasAudioPermissionOverride = hasPerm,
                        ioDispatcher = ioExec.asCoroutineDispatcher(),
                        computeDispatcher = compExec.asCoroutineDispatcher(),
                        historyLoader = { listens },
                        resolutionContextLoader = { _, perm ->
                            com.music.spotui.data.local.TrackIdentity.ResolutionContext(
                                localTracks = listOf(t120, t90),
                                hasAudioPermission = perm,
                            )
                        },
                        resolvedFeatureLookup = { _, resolved ->
                            when (resolved?.id) {
                                301L -> com.music.spotui.data.ai.AudioProfile(120.0, 0, -10.0, 0.5f, 0.5f, 0.5f, true)
                                302L -> com.music.spotui.data.ai.AudioProfile(90.0, 0, -10.0, 0.5f, 0.5f, 0.5f, true)
                                else -> null
                            }
                        },
                        renderQr = { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888) },
                    )
                }
            }

            // 2x120 + 1x90 -> 110 BPM displayed
            rule.waitUntil(timeoutMillis = 5_000L) {
                rule.onAllNodesWithText("110 BPM", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("110 BPM", substring = true).assertIsDisplayed()

            // Revoke audio permission -> BPM disappears with no invented value
            rule.runOnUiThread { hasPerm = false }
            rule.waitUntil(timeoutMillis = 5_000L) {
                rule.onAllNodesWithText("BPM", substring = true).fetchSemanticsNodes().isEmpty()
            }
            assertTrue(rule.onAllNodesWithText("BPM", substring = true).fetchSemanticsNodes().isEmpty())
        } finally {
            TasteDnaEngine.clearSessionCache()
            ioExec.shutdownNow()
            compExec.shutdownNow()
        }
    }
}
