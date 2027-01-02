package com.music.spotui.ui.immersive.pages

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import app.myspoti.engine.R
import com.music.spotui.data.ai.DailyMixSnapshot
import com.music.spotui.data.ai.DailyMixTrack
import com.music.spotui.data.ai.DaySlot
import com.music.spotui.data.ai.GeneratedMix
import com.music.spotui.data.ai.GeneratedPlaybackEngine
import com.music.spotui.data.ai.GeneratedPlaybackTransport
import com.music.spotui.data.ai.GeneratedSessionTracker
import com.music.spotui.data.ai.PlaybackStartResult
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalTrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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

    @Test fun tcReg003A_selectRow3AndPauseResumeStateTransitions() {
        val mix = sampleMix().copy(
            tracks = listOf(
                DailyMixTrack("k1", "Row One", "Coldplay", listOf("Coldplay"), "Parachutes", "", "1234567890123456789011", ListenHistory.Source.SPOTIFY, 5, 10.0),
                DailyMixTrack("k2", "Row Two", "Keane", listOf("Keane"), "Hopes", "", "1234567890123456789012", ListenHistory.Source.SPOTIFY, 4, 9.0),
                DailyMixTrack("k3", "Row Three", "Muse", listOf("Muse"), "Absolution", "", "1234567890123456789013", ListenHistory.Source.SPOTIFY, 3, 8.0),
                DailyMixTrack("k4", "Row Four", "Air", listOf("Air"), "Moon Safari", "", "1234567890123456789014", ListenHistory.Source.SPOTIFY, 2, 7.0),
            ),
        )
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        var playingHere by mutableStateOf(false)
        var playingNow by mutableStateOf(false)
        var currentUri by mutableStateOf("")
        val pickedIndices = mutableListOf<Int>()
        var pauses = 0
        var resumes = 0

        rule.setContent {
            MaterialTheme {
                ImmersiveDailyMixContent(
                    mix = mix,
                    isGuest = false,
                    playingNow = playingNow,
                    playingHere = playingHere,
                    currentUri = currentUri,
                    onBack = {},
                    onPlay = { index, _ ->
                        pickedIndices += index
                        playingHere = true
                        playingNow = true
                        currentUri = "spotify:track:${mix.tracks[index].spotifyTrackId}"
                    },
                    onPause = {
                        pauses++
                        playingNow = false
                    },
                    onResume = {
                        resumes++
                        playingNow = true
                    },
                    onSaveLocal = {},
                    onSaveSpotify = null,
                )
            }
        }

        // Select row 3 (index 2)
        rule.onNodeWithText("Row Three").performClick()
        rule.runOnIdle {
            assertEquals(listOf(2), pickedIndices)
            assertEquals("spotify:track:1234567890123456789013", currentUri)
        }

        // While playing here, transport button switches to Pause and pauses without restarting
        rule.onNodeWithText(ctx.getString(R.string.notif_action_pause)).performClick()
        rule.runOnIdle {
            assertEquals(1, pauses)
            assertEquals(0, resumes)
            assertEquals(listOf(2), pickedIndices)
        }

        // While paused here, transport button switches back to Play and invokes Resume (not onPlay)
        rule.onNodeWithText(ctx.getString(R.string.immersive_shell_play)).performClick()
        rule.runOnIdle {
            assertEquals(1, pauses)
            assertEquals(1, resumes)
            assertEquals("Resume must not restart playback from index 0", listOf(2), pickedIndices)
        }
    }

    @Test fun tcReg003B_backDuringPendingResolverDisposesScreenWithZeroLateStart() {
        GeneratedSessionTracker.clear()
        try {
            val mix = sampleMix().copy(
                tracks = listOf(
                    DailyMixTrack("k1", "Row One", "Coldplay", listOf("Coldplay"), "Parachutes", "", "1234567890123456789011", ListenHistory.Source.SPOTIFY, 5, 10.0),
                    DailyMixTrack("k2", "Row Two", "Keane", listOf("Keane"), "Hopes", "", "1234567890123456789012", ListenHistory.Source.SPOTIFY, 4, 9.0),
                    DailyMixTrack("k3", "Row Three", "Muse", listOf("Muse"), "Absolution", "", "1234567890123456789013", ListenHistory.Source.SPOTIFY, 3, 8.0),
                ),
            )
            val resolverEntered = CompletableDeferred<Unit>()
            val resolverGate = CompletableDeferred<Unit>()
            var transportStarts = 0
            val recordingTransport = object : GeneratedPlaybackTransport {
                override fun playLocal(tracks: List<LocalTrack>, startIndex: Int, mixTitle: String) {
                    transportStarts++
                }
                override fun isLocalConfirmed(mixTitle: String): Boolean = true
                override fun playSpotify(
                    context: android.content.Context?,
                    selectedUrl: String,
                    contextUri: String,
                    order: List<String>,
                    songs: List<SongsModel>,
                    mixTitle: String,
                ) {
                    transportStarts++
                }
                override fun isSpotifyConfirmed(selectedUrl: String, mixTitle: String): Boolean = true
            }
            var showScreen by mutableStateOf(true)

            rule.setContent {
                MaterialTheme {
                    val navController = rememberNavController()
                    if (showScreen) {
                        ImmersiveDailyMixScreen(
                            navController = navController,
                            mixId = mix.id,
                            isGuest = false,
                            initialMix = mix,
                            playbackUiState = {
                                DailyMixPlaybackUiState(
                                    playingNow = false,
                                    playingHere = false,
                                    currentUri = "",
                                )
                            },
                            playMix = { c, title, items, startIndex, shuffle, guest, isActive ->
                                GeneratedPlaybackEngine.playWithTransport(
                                    context = c,
                                    mixTitle = title,
                                    tracks = items,
                                    startIndex = startIndex,
                                    shuffle = shuffle,
                                    isGuest = guest,
                                    dataSaverActive = false,
                                    isScreenActive = isActive,
                                    resolveTracks = {
                                        resolverEntered.complete(Unit)
                                        resolverGate.await()
                                        List(it.size) { null }
                                    },
                                    transport = recordingTransport,
                                    mainDispatcher = Dispatchers.Unconfined,
                                    ackTimeoutMs = 100L,
                                    ackPollIntervalMs = 5L,
                                )
                            },
                        )
                    }
                }
            }

            // Tap row 3, wait until resolver is actively awaiting, then navigate Back / dispose screen.
            rule.onNodeWithText("Row Three").performClick()
            rule.waitUntil(timeoutMillis = 2_000L) { resolverEntered.isCompleted }
            rule.runOnUiThread { showScreen = false }
            rule.waitForIdle()

            // Unblock the slow resolver after the screen is disposed.
            resolverGate.complete(Unit)
            rule.waitForIdle()

            assertEquals("Disposed Daily Mix screen must never trigger a late start", 0, transportStarts)
            assertEquals(null, GeneratedSessionTracker.activeRevision)
        } finally {
            GeneratedSessionTracker.clear()
        }
    }

    @Test fun tcReg003B_lifecyclePauseDuringExitTransitionPreventsLateStart() {
        GeneratedSessionTracker.clear()
        try {
            val mix = sampleMix().copy(
                tracks = listOf(
                    DailyMixTrack("k1", "Row One", "Coldplay", listOf("Coldplay"), "Parachutes", "", "1234567890123456789011", ListenHistory.Source.SPOTIFY, 5, 10.0),
                    DailyMixTrack("k2", "Row Two", "Keane", listOf("Keane"), "Hopes", "", "1234567890123456789012", ListenHistory.Source.SPOTIFY, 4, 9.0),
                    DailyMixTrack("k3", "Row Three", "Muse", listOf("Muse"), "Absolution", "", "1234567890123456789013", ListenHistory.Source.SPOTIFY, 3, 8.0),
                ),
            )
            val resolverEntered = CompletableDeferred<Unit>()
            val resolverGate = CompletableDeferred<Unit>()
            var transportStarts = 0
            val recordingTransport = object : GeneratedPlaybackTransport {
                override fun playLocal(tracks: List<LocalTrack>, startIndex: Int, mixTitle: String) {
                    transportStarts++
                }
                override fun isLocalConfirmed(mixTitle: String): Boolean = true
                override fun playSpotify(
                    context: android.content.Context?,
                    selectedUrl: String,
                    contextUri: String,
                    order: List<String>,
                    songs: List<SongsModel>,
                    mixTitle: String,
                ) {
                    transportStarts++
                }
                override fun isSpotifyConfirmed(selectedUrl: String, mixTitle: String): Boolean = true
            }
            val fakeOwner = object : androidx.lifecycle.LifecycleOwner {
                val registry = androidx.lifecycle.LifecycleRegistry(this)
                override val lifecycle: androidx.lifecycle.Lifecycle get() = registry
            }
            rule.runOnUiThread {
                fakeOwner.registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
            }

            rule.setContent {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.lifecycle.compose.LocalLifecycleOwner provides fakeOwner,
                ) {
                    MaterialTheme {
                        val navController = rememberNavController()
                        ImmersiveDailyMixScreen(
                            navController = navController,
                            mixId = mix.id,
                            isGuest = false,
                            initialMix = mix,
                            playbackUiState = {
                                DailyMixPlaybackUiState(
                                    playingNow = false,
                                    playingHere = false,
                                    currentUri = "",
                                )
                            },
                            playMix = { c, title, items, startIndex, shuffle, guest, isActive ->
                                GeneratedPlaybackEngine.playWithTransport(
                                    context = c,
                                    mixTitle = title,
                                    tracks = items,
                                    startIndex = startIndex,
                                    shuffle = shuffle,
                                    isGuest = guest,
                                    dataSaverActive = false,
                                    isScreenActive = isActive,
                                    resolveTracks = {
                                        resolverEntered.complete(Unit)
                                        resolverGate.await()
                                        List(it.size) { null }
                                    },
                                    transport = recordingTransport,
                                    mainDispatcher = Dispatchers.Unconfined,
                                    ackTimeoutMs = 100L,
                                    ackPollIntervalMs = 5L,
                                )
                            },
                        )
                    }
                }
            }

            // Tap row 3, wait until resolver is awaiting, then simulate NavHost exit transition:
            // RESUMED -> STARTED (ON_PAUSE) while composable remains mounted during popExit animation!
            rule.onNodeWithText("Row Three").performClick()
            rule.waitUntil(timeoutMillis = 2_000L) { resolverEntered.isCompleted }
            rule.runOnUiThread {
                fakeOwner.registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_PAUSE)
            }
            rule.waitForIdle()

            // Unblock the slow resolver during the exit animation (before onDispose).
            resolverGate.complete(Unit)
            rule.waitForIdle()

            assertEquals("Exiting Daily Mix (ON_PAUSE during NavHost popExit) must never trigger a late start", 0, transportStarts)
            assertEquals(null, GeneratedSessionTracker.activeRevision)
        } finally {
            GeneratedSessionTracker.clear()
        }
    }
}
