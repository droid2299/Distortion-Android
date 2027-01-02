package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.ai.DailyMixSnapshot
import com.music.spotui.data.ai.DailyMixStore
import com.music.spotui.data.ai.GeneratedMix
import com.music.spotui.data.ai.GeneratedPlaybackEngine
import com.music.spotui.data.ai.GeneratedSessionTracker
import com.music.spotui.data.ai.LocalMixPlayback
import com.music.spotui.data.ai.PlaybackStartResult
import com.music.spotui.data.ai.toGeneratedItem
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.ImmersiveShelfCard
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.ImmersiveSpotlightCard
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.expressivePress
import com.music.spotui.ui.immersive.screens.HeaderGutter
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopBarHeight
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.navigation.localPlaylistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppSpacing
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

/**
 * Shared "Made on this device" section rendered identically on both Signed-In
 * [com.music.spotui.ui.immersive.screens.ImmersiveHomeScreen] and Guest
 * [com.music.spotui.ui.screens.GuestHome].
 */
@Composable
internal fun DailyMixHomeSection(
    snapshot: DailyMixSnapshot?,
    onOpenMix: (String) -> Unit,
) {
    val mixes = snapshot?.allMixes.orEmpty()
    if (mixes.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(bottom = AppSpacing.Section)) {
        SectionHeader(stringResource(R.string.ai_mixes_section_title))
        snapshot?.daylist?.let { daylist ->
            ImmersiveSpotlightCard(
                title = daylist.title,
                subtitle = daylist.subtitle,
                imageUrl = daylist.coverUri,
                tone = daylist.tone,
                onClick = { onOpenMix(daylist.id) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter)
                    .padding(bottom = AppSpacing.L),
            )
        }
        val dailyMixes = snapshot?.dailyMixes.orEmpty()
        if (dailyMixes.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.L),
                contentPadding = PaddingValues(horizontal = Immersive.Gutter),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(dailyMixes, key = { it.id }) { mix ->
                    ImmersiveShelfCard(
                        title = mix.title,
                        subtitle = mix.subtitle,
                        imageUrl = mix.coverUri,
                        onClick = { onOpenMix(mix.id) },
                        modifier = Modifier.width(168.dp),
                    )
                }
            }
        }
    }
}

internal data class DailyMixPlaybackUiState(
    val playingNow: Boolean,
    val playingHere: Boolean,
    val currentUri: String,
    val currentMediaUri: String = "",
)

/**
 * Detail page for a locally generated Daylist or Daily Mix with Material 3 Expressive sculptural
 * artwork collage and PixelPlayer-inspired tactile transport controls.
 */
@Composable
internal fun ImmersiveDailyMixScreen(
    navController: NavController,
    mixId: String,
    isGuest: Boolean = GuestSession.active,
    initialMix: GeneratedMix? = null,
    playbackUiState: (@Composable (GeneratedMix) -> DailyMixPlaybackUiState)? = null,
    playMix: suspend (
        context: android.content.Context,
        mixTitle: String,
        tracks: List<com.music.spotui.data.ai.GeneratedTrackItem>,
        startIndex: Int,
        shuffle: Boolean,
        isGuest: Boolean,
        isScreenActive: () -> Boolean,
    ) -> PlaybackStartResult = { ctx, title, items, startIndex, shuffle, guest, active ->
        GeneratedPlaybackEngine.play(
            context = ctx,
            mixTitle = title,
            tracks = items,
            startIndex = startIndex,
            shuffle = shuffle,
            isGuest = guest,
            isScreenActive = active,
        )
    },
    onPauseAction: () -> Unit = { SongPlayer.pause() },
    onResumeAction: () -> Unit = { SongPlayer.play() },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var playJob by remember(mixId) { mutableStateOf<Job?>(null) }
    var screenActive by remember(mixId) { mutableStateOf(true) }
    var mix by remember(mixId, initialMix) { mutableStateOf(initialMix ?: DailyMixStore.find(mixId)) }
    LaunchedEffect(mixId, isGuest, initialMix) {
        if (mix == null) {
            mix = DailyMixStore.ensureLoaded(context, isGuest = isGuest).find(mixId)
        }
    }
    val currentMix = mix
    if (currentMix == null) {
        Box(Modifier.fillMaxSize().background(Immersive.Page)) {
            ImmersiveMessageState(
                message = stringResource(R.string.ai_mix_not_found),
                modifier = Modifier.padding(top = immersiveTopBarHeight()),
            )
            ImmersiveTopBar(title = "", collapse = { 0f }, onBack = { navController.popBackStack() })
        }
        return
    }
    val playbackState = if (playbackUiState != null) {
        playbackUiState(currentMix)
    } else {
        val nowPlaying = SongPlayer.nowPlaying.value
        val activeTrackedRevision by GeneratedSessionTracker.activeRevisionState.collectAsState()
        val playingHere = activeTrackedRevision.let {
            GeneratedSessionTracker.isRevisionActive(
                mixTitle = currentMix.title,
                orderedKeys = currentMix.tracks.map { it.key },
                isLocalActive = LocalPlayer.active.value,
                localContextName = LocalPlayer.contextName,
                nowPlayingContextUri = nowPlaying.contextUri,
                nowPlayingContextName = nowPlaying.contextName,
                knownContextName = SongPlayer::knownContextName,
            )
        }
        val currentMediaUri = if (LocalPlayer.active.value) {
            LocalPlayer.current()?.let(com.music.spotui.data.local.TrackIdentity::mediaUriOf).orEmpty()
        } else ""
        DailyMixPlaybackUiState(
            playingNow = Graph.currentSongState.playingState.value,
            playingHere = playingHere,
            currentUri = nowPlaying.uri,
            currentMediaUri = currentMediaUri,
        )
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val screenSessionGen = remember(currentMix.id, currentMix.tracks) {
        com.music.spotui.di.SessionActions.generation
    }
    val screenAccountId = remember(currentMix.id, currentMix.tracks) {
        com.music.spotui.data.api.ProfileCache.id?.trim()?.ifBlank { null }
    }
    var saving by remember(currentMix.id, currentMix.tracks) { mutableStateOf(false) }
    var pendingReconcile by remember(currentMix.id, currentMix.tracks) {
        mutableStateOf<LocalMixPlayback.SpotifySaveOutcome.NeedsUserReconciliation?>(null)
    }

    androidx.compose.runtime.DisposableEffect(mixId, lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START,
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    screenActive = true
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                        saving = false
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_STOP,
                androidx.lifecycle.Lifecycle.Event.ON_DESTROY -> {
                    screenActive = false
                    playJob?.cancel()
                    playJob = null
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            screenActive = false
            playJob?.cancel()
            playJob = null
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    fun launchSpotifySave() {
        if (saving || !lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        saving = true
        scope.launch {
            var navigated = false
            try {
                when (val outcome = LocalMixPlayback.saveAsSpotifyPlaylistOutcome(
                    scope = "daily_mix:${currentMix.id}",
                    name = currentMix.title,
                    tracks = currentMix.tracks,
                    sessionGeneration = screenSessionGen,
                    accountId = screenAccountId,
                )) {
                    is LocalMixPlayback.SpotifySaveOutcome.Saved -> {
                        if (outcome.omittedCount > 0) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.ai_mix_saved_spotify_partial, outcome.savedCount, outcome.omittedCount),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                        if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                            navigated = true
                            navController.navigate(playlistRoute(outcome.uri.substringAfterLast(':'), currentMix.title))
                        }
                    }
                    LocalMixPlayback.SpotifySaveOutcome.AlreadyInFlight -> Unit
                    is LocalMixPlayback.SpotifySaveOutcome.RetryableFailure -> {
                        Toast.makeText(context, R.string.ai_mix_save_retry_known, Toast.LENGTH_LONG).show()
                    }
                    is LocalMixPlayback.SpotifySaveOutcome.NeedsUserReconciliation -> {
                        pendingReconcile = outcome
                    }
                    LocalMixPlayback.SpotifySaveOutcome.SessionChanged -> {
                        Toast.makeText(context, R.string.ai_mix_save_session_changed, Toast.LENGTH_SHORT).show()
                    }
                    LocalMixPlayback.SpotifySaveOutcome.NoEligibleTracks,
                    is LocalMixPlayback.SpotifySaveOutcome.PreconditionFailure -> {
                        Toast.makeText(context, R.string.ai_mix_save_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                if (!navigated) saving = false
            }
        }
    }

    pendingReconcile?.let { pending ->
        val scheme = MaterialTheme.colorScheme
        ImmersiveAlertDialog(
            onDismissRequest = { pendingReconcile = null },
            title = { Text(stringResource(R.string.ai_mix_reconcile_title), color = scheme.onSurface) },
            text = { Text(stringResource(R.string.ai_mix_reconcile_body, pending.title), color = scheme.onSurfaceVariant) },
            dismissButton = {
                TextButton(onClick = { pendingReconcile = null }) {
                    Text(stringResource(R.string.ai_mix_reconcile_cancel), color = scheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingReconcile = null
                    if (LocalMixPlayback.confirmAmbiguousCreateRetry(pending.draftKey)) {
                        launchSpotifySave()
                    } else {
                        Toast.makeText(context, R.string.ai_mix_save_session_changed, Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text(stringResource(R.string.ai_mix_reconcile_create_new), color = scheme.primary)
                }
            },
        )
    }

    ImmersiveDailyMixContent(
        mix = currentMix,
        isGuest = isGuest,
        playingNow = playbackState.playingNow,
        playingHere = playbackState.playingHere,
        currentUri = playbackState.currentUri,
        currentMediaUri = playbackState.currentMediaUri,
        onBack = {
            screenActive = false
            playJob?.cancel()
            playJob = null
            navController.popBackStack()
        },
        onPlay = { index, shuffle ->
            if (!screenActive || !lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                return@ImmersiveDailyMixContent
            }
            playJob?.cancel()
            playJob = scope.launch {
                val stillActive = {
                    screenActive && lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                }
                val result = playMix(
                    context,
                    currentMix.title,
                    currentMix.tracks.map { it.toGeneratedItem() },
                    index,
                    shuffle,
                    isGuest,
                    stillActive,
                )
                if (!stillActive()) return@launch
                when (result) {
                    is PlaybackStartResult.Started, PlaybackStartResult.Cancelled -> Unit
                    PlaybackStartResult.BlockedDataSaver ->
                        Toast.makeText(context, R.string.data_saver_blocked, Toast.LENGTH_SHORT).show()
                    is PlaybackStartResult.Unavailable, is PlaybackStartResult.TimedOut, is PlaybackStartResult.Failed ->
                        Toast.makeText(context, R.string.ai_mix_play_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
        onPause = {
            playJob?.cancel()
            playJob = null
            onPauseAction()
        },
        onResume = {
            playJob?.cancel()
            playJob = null
            onResumeAction()
        },
        onSaveLocal = {
            if (saving || !lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@ImmersiveDailyMixContent
            saving = true
            scope.launch {
                var navigated = false
                try {
                    val id = LocalMixPlayback.saveAsLocalPlaylist(context, currentMix.title, currentMix.tracks)
                    if (id != null) {
                        Toast.makeText(context, R.string.ai_mix_saved_local, Toast.LENGTH_SHORT).show()
                        if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                            navigated = true
                            navController.navigate(localPlaylistRoute(id))
                        }
                    } else {
                        Toast.makeText(context, R.string.ai_mix_save_failed, Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    if (!navigated) saving = false
                }
            }
        },
        onSaveSpotify = if (!isGuest && currentMix.tracks.any { it.spotifyTrackId.isNotBlank() }) {
            { launchSpotifySave() }
        } else null,
        saving = saving,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImmersiveDailyMixContent(
    mix: GeneratedMix,
    isGuest: Boolean,
    playingNow: Boolean,
    playingHere: Boolean,
    currentUri: String,
    onBack: () -> Unit,
    onPlay: (index: Int, shuffle: Boolean) -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onSaveLocal: () -> Unit,
    onSaveSpotify: (() -> Unit)?,
    saving: Boolean = false,
    currentMediaUri: String = "",
) {
    val scheme = MaterialTheme.colorScheme
    var showWhy by remember(mix.id) { mutableStateOf(false) }
    if (showWhy) {
        ImmersiveAlertDialog(
            onDismissRequest = { showWhy = false },
            title = { Text(stringResource(R.string.ai_mix_why_title), color = scheme.onSurface) },
            text = { Text(mix.reason, color = scheme.onSurfaceVariant) },
            confirmButton = {
                TextButton(onClick = { showWhy = false }) {
                    Text(stringResource(R.string.bottom_actions_close), color = scheme.primary)
                }
            },
        )
    }

    val listState = rememberLazyListState()
    val barPx = with(LocalDensity.current) { immersiveTopBarHeight().toPx() }
    val fadePx = with(LocalDensity.current) { 40.dp.toPx() }
    val collapse = remember(listState, barPx, fadePx) {
        val fraction: () -> Float = {
            if (listState.firstVisibleItemIndex > 0) 1f
            else {
                val header = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.toFloat() ?: 0f
                if (header <= 0f) 0f
                else ((listState.firstVisibleItemScrollOffset - (header - barPx - fadePx)) / fadePx).coerceIn(0f, 1f)
            }
        }
        fraction
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Immersive.Page)) {
        val stageSize = minOf(maxWidth * 0.78f, 286.dp)
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = Immersive.BottomChrome),
            modifier = Modifier.fillMaxSize().immersiveHazeSource(),
        ) {
            item(key = "header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(scheme.surfaceContainerLow)
                        .padding(top = immersiveTopContentPadding(), bottom = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ExpressiveMixCollage(
                        covers = mix.coverCollage,
                        fallback = mix.coverUri,
                        tone = mix.tone,
                        isDaylist = mix.isDaylist,
                        cutoutColor = scheme.surfaceContainerLow,
                        stageSize = stageSize,
                    )
                    Spacer(Modifier.height(14.dp))
                    Surface(
                        shape = CircleShape,
                        color = scheme.tertiaryContainer,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = scheme.onTertiaryContainer,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = stringResource(if (mix.isDaylist) R.string.ai_daylist_badge else R.string.ai_daily_mix_badge),
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.onTertiaryContainer,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = mix.title,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = 30.sp,
                            lineHeight = 35.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = (-0.5).sp,
                        ),
                        color = scheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = HeaderGutter),
                    )
                    if (mix.subtitle.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = mix.subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = HeaderGutter),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    val meta = buildList {
                        add(stringResource(R.string.ai_mix_track_count, mix.tracks.size))
                        mix.moodLabel?.let { add(it) }
                        mix.avgBpm?.let { add("$it BPM") }
                    }.joinToString(" • ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = HeaderGutter),
                    )

                    Spacer(Modifier.height(18.dp))
                    // PixelPlayer-inspired Expressive transport cluster (pill Play + tonal squircle actions).
                    val playInteraction = remember { MutableInteractionSource() }
                    val shuffleInteraction = remember { MutableInteractionSource() }
                    val saveInteraction = remember { MutableInteractionSource() }
                    val infoInteraction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Immersive.Gutter),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (mix.tracks.size > 1) {
                            FilledTonalIconButton(
                                onClick = { onPlay(0, true) },
                                shape = RoundedCornerShape(18.dp),
                                interactionSource = shuffleInteraction,
                                modifier = Modifier.size(52.dp).expressivePress(shuffleInteraction),
                            ) {
                                Icon(
                                    Icons.Rounded.Shuffle,
                                    contentDescription = stringResource(R.string.immersive_shell_shuffle),
                                )
                            }
                        }
                        Button(
                            onClick = {
                                when {
                                    playingHere && playingNow -> onPause()
                                    playingHere -> onResume()
                                    else -> onPlay(0, false)
                                }
                            },
                            shape = CircleShape,
                            interactionSource = playInteraction,
                            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp),
                            modifier = Modifier.height(52.dp).expressivePress(playInteraction),
                        ) {
                            Icon(if (playingHere && playingNow) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(if (playingHere && playingNow) R.string.notif_action_pause else R.string.immersive_shell_play),
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                            )
                        }
                        FilledTonalIconButton(
                            onClick = { if (onSaveSpotify != null && !isGuest) onSaveSpotify() else onSaveLocal() },
                            enabled = !saving,
                            shape = RoundedCornerShape(18.dp),
                            interactionSource = saveInteraction,
                            modifier = Modifier.size(52.dp).expressivePress(saveInteraction),
                        ) {
                            Icon(
                                Icons.Rounded.PlaylistAdd,
                                contentDescription = stringResource(
                                    if (onSaveSpotify != null && !isGuest) R.string.ai_mix_save_spotify else R.string.ai_mix_save_local,
                                ),
                            )
                        }
                        FilledTonalIconButton(
                            onClick = { showWhy = true },
                            shape = RoundedCornerShape(18.dp),
                            interactionSource = infoInteraction,
                            modifier = Modifier.size(52.dp).expressivePress(infoInteraction),
                        ) {
                            Icon(
                                Icons.Rounded.Info,
                                contentDescription = stringResource(R.string.ai_mix_why_button),
                            )
                        }
                    }
                }
            }

            itemsIndexed(mix.tracks, key = { index, track -> "${track.key}:$index" }) { index, track ->
                val song = LocalMixPlayback.toSongsModel(track, index)
                val isCurrent = LocalMixPlayback.isTrackCurrent(track, currentUri, currentMediaUri)
                ImmersiveSongRow(
                    song = song,
                    playing = isCurrent && playingNow,
                    current = isCurrent,
                    onClick = { onPlay(index, false) },
                    onMore = null,
                )
                if (index < mix.tracks.lastIndex) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = ImmersiveRowDividerInset)
                            .height(0.5.dp)
                            .background(Immersive.Separator),
                    )
                }
            }
        }
        ImmersiveTopBar(title = mix.title, collapse = collapse, onBack = onBack)
    }
}

/**
 * Playful Material 3 Expressive sculptural album collage: a large central hero cover clipped to an
 * organic `MaterialShapes` silhouette surrounded by overlapping, tilted satellite covers in
 * contrasting Material 3 Expressive shapes (Clover, Arch, Pill/Circle) with cutout borders.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExpressiveMixCollage(
    covers: List<String>,
    fallback: String,
    tone: Int,
    isDaylist: Boolean,
    cutoutColor: Color,
    stageSize: Dp,
) {
    val scheme = MaterialTheme.colorScheme
    val distinct = remember(covers, fallback) {
        (covers + fallback).filter { it.isNotBlank() }.distinct()
    }
    val heroShape: Shape = when {
        isDaylist -> MaterialShapes.Cookie9Sided.toShape()
        tone % 3 == 0 -> MaterialShapes.Flower.toShape()
        tone % 3 == 1 -> MaterialShapes.Cookie6Sided.toShape()
        else -> MaterialShapes.Clover4Leaf.toShape()
    }
    val auraShape: Shape = MaterialShapes.SoftBurst.toShape()
    val cloverShape: Shape = MaterialShapes.Clover4Leaf.toShape()
    val archShape: Shape = MaterialShapes.Arch.toShape()
    val gemShape: Shape = MaterialShapes.Cookie4Sided.toShape()
    val lightweight = app.myspoti.power.LocalLightweightUi.current

    Box(
        modifier = Modifier.size(stageSize),
        contentAlignment = Alignment.Center,
    ) {
        // Playful tonal MaterialShapes aura behind the collage
        Box(
            modifier = Modifier
                .size(stageSize * 0.88f)
                .rotate(14f)
                .clip(auraShape)
                .background(scheme.primaryContainer.copy(alpha = 0.55f)),
        )

        if (distinct.size >= 4) {
            // Back-left tilted Clover satellite cover
            SculptedSatelliteCover(
                url = distinct[1],
                shape = cloverShape,
                size = stageSize * 0.38f,
                rotation = -11f,
                cutoutColor = cutoutColor,
                lightweight = lightweight,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(x = 6.dp, y = 10.dp),
            )

            // Back-right tilted Arch satellite cover
            SculptedSatelliteCover(
                url = distinct[2],
                shape = archShape,
                size = stageSize * 0.37f,
                rotation = 10f,
                cutoutColor = cutoutColor,
                lightweight = lightweight,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-6).dp, y = 18.dp),
            )

            // Center hero sculpted cover (Cookie9Sided / Flower)
            SculptedSatelliteCover(
                url = distinct[0],
                shape = heroShape,
                size = stageSize * 0.64f,
                rotation = -2f,
                cutoutColor = cutoutColor,
                lightweight = lightweight,
                borderWidth = 4.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset(y = 10.dp),
            )

            // Front-bottom-right overlapping Circle satellite cover
            SculptedSatelliteCover(
                url = distinct[3],
                shape = CircleShape,
                size = stageSize * 0.35f,
                rotation = -6f,
                cutoutColor = cutoutColor,
                lightweight = lightweight,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = (-8).dp, y = (-6).dp),
            )

            // Playful bottom-left expressive sparkle charm balancing the composition
            Surface(
                shape = gemShape,
                color = scheme.tertiaryContainer,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(x = 18.dp, y = (-14).dp)
                    .size(46.dp)
                    .rotate(-12f)
                    .border(3.dp, cutoutColor, gemShape),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = scheme.onTertiaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        } else if (distinct.size >= 2) {
            SculptedSatelliteCover(
                url = distinct[1],
                shape = archShape,
                size = stageSize * 0.44f,
                rotation = 12f,
                cutoutColor = cutoutColor,
                lightweight = lightweight,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-8).dp, y = 10.dp),
            )
            SculptedSatelliteCover(
                url = distinct[0],
                shape = heroShape,
                size = stageSize * 0.68f,
                rotation = -3f,
                cutoutColor = cutoutColor,
                lightweight = lightweight,
                borderWidth = 4.dp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(x = 12.dp, y = (-10).dp),
            )
            if (distinct.size >= 3) {
                SculptedSatelliteCover(
                    url = distinct[2],
                    shape = CircleShape,
                    size = stageSize * 0.36f,
                    rotation = -8f,
                    cutoutColor = cutoutColor,
                    lightweight = lightweight,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = (-10).dp, y = (-6).dp),
                )
            }
        } else {
            SculptedSatelliteCover(
                url = distinct.firstOrNull().orEmpty(),
                shape = heroShape,
                size = stageSize * 0.78f,
                rotation = 0f,
                cutoutColor = cutoutColor,
                lightweight = lightweight,
                borderWidth = 4.dp,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

@Composable
private fun SculptedSatelliteCover(
    url: String,
    shape: Shape,
    size: Dp,
    rotation: Float,
    cutoutColor: Color,
    lightweight: Boolean,
    modifier: Modifier = Modifier,
    borderWidth: Dp = 3.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .rotate(rotation)
            .then(if (lightweight) Modifier else Modifier.shadow(10.dp, shape, clip = false))
            .clip(shape)
            .border(borderWidth, cutoutColor, shape),
    ) {
        ImmersiveCover(
            url = url,
            modifier = Modifier.fillMaxSize(),
            shape = shape,
            border = false,
            placeholderIcon = Icons.Rounded.QueueMusic,
        )
    }
}
