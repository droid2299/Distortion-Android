package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.ai.DailyMixSnapshot
import com.music.spotui.data.ai.DailyMixStore
import com.music.spotui.data.ai.GeneratedMix
import com.music.spotui.data.ai.LocalMixPlayback
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveCircleButton
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.ImmersiveShelfCard
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.ImmersiveSpotlightCard
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.screens.HeaderGutter
import com.music.spotui.ui.immersive.screens.SLEEVE_FRACTION
import com.music.spotui.ui.immersive.screens.SLEEVE_MAX_HEIGHT
import com.music.spotui.ui.immersive.screens.SleeveShadow
import com.music.spotui.ui.immersive.screens.SleeveShape
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopBarHeight
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.navigation.dailyMixRoute
import com.music.spotui.ui.navigation.localPlaylistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppSpacing
import kotlinx.coroutines.launch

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

/**
 * Detail page for a locally generated Daylist or Daily Mix. Matches
 * [com.music.spotui.ui.immersive.screens.ImmersiveContextScreen] 1:1 in both Signed-In and Guest modes.
 */
@Composable
internal fun ImmersiveDailyMixScreen(
    navController: NavController,
    mixId: String,
    isGuest: Boolean = GuestSession.active,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mix by remember(mixId) { mutableStateOf(DailyMixStore.find(mixId)) }
    LaunchedEffect(mixId, isGuest) {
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
    ImmersiveDailyMixContent(
        mix = currentMix,
        isGuest = isGuest,
        onBack = { navController.popBackStack() },
        onPlay = { index, shuffle ->
            scope.launch {
                val ok = LocalMixPlayback.play(context, currentMix.title, currentMix.tracks, index, shuffle, isGuest)
                if (!ok) {
                    Toast.makeText(context, R.string.ai_mix_play_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
        onSaveLocal = {
            scope.launch {
                val id = LocalMixPlayback.saveAsLocalPlaylist(context, currentMix.title, currentMix.tracks)
                if (id != null) {
                    Toast.makeText(context, R.string.ai_mix_saved_local, Toast.LENGTH_SHORT).show()
                    navController.navigate(localPlaylistRoute(id))
                } else {
                    Toast.makeText(context, R.string.ai_mix_save_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
        onSaveSpotify = if (!isGuest && currentMix.tracks.any { it.spotifyTrackId.isNotBlank() }) {
            {
                scope.launch {
                    val uri = LocalMixPlayback.saveAsSpotifyPlaylist(currentMix.title, currentMix.tracks)
                    if (uri != null) {
                        navController.navigate(playlistRoute(uri.substringAfterLast(':'), currentMix.title))
                    } else {
                        Toast.makeText(context, R.string.ai_mix_save_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else null,
    )
}

@Composable
internal fun ImmersiveDailyMixContent(
    mix: GeneratedMix,
    isGuest: Boolean,
    onBack: () -> Unit,
    onPlay: (index: Int, shuffle: Boolean) -> Unit,
    onSaveLocal: () -> Unit,
    onSaveSpotify: (() -> Unit)?,
) {
    var showWhy by remember(mix.id) { mutableStateOf(false) }
    if (showWhy) {
        ImmersiveAlertDialog(
            onDismissRequest = { showWhy = false },
            title = { Text(stringResource(R.string.ai_mix_why_title), color = Immersive.Text) },
            text = { Text(mix.reason, color = Immersive.TextSecondary) },
            confirmButton = {
                TextButton(onClick = { showWhy = false }) {
                    Text(stringResource(R.string.bottom_actions_close), color = Immersive.Accent)
                }
            },
        )
    }

    val playingNow = Graph.currentSongState.playingState.value
    val currentUri = SongPlayer.nowPlaying.value.uri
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
        val sleeve = minOf(maxWidth * SLEEVE_FRACTION, maxHeight * SLEEVE_MAX_HEIGHT)
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = Immersive.BottomChrome),
            modifier = Modifier.fillMaxSize().immersiveHazeSource(),
        ) {
            item(key = "header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Immersive.scheme.surfaceContainerLow)
                        .padding(top = immersiveTopContentPadding(), bottom = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(sleeve).then(
                            if (app.myspoti.power.LocalLightweightUi.current) Modifier else Modifier.shadow(SleeveShadow, SleeveShape),
                        ),
                    ) {
                        MixCollageSleeve(mix.coverCollage, mix.coverUri, Modifier.matchParentSize())
                    }
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        shape = CircleShape,
                        color = Immersive.scheme.secondaryContainer,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = Immersive.scheme.onSecondaryContainer,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = stringResource(if (mix.isDaylist) R.string.ai_daylist_badge else R.string.ai_daily_mix_badge),
                                style = Immersive.Caption.copy(
                                    color = Immersive.scheme.onSecondaryContainer,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = mix.title,
                        style = Immersive.LargeTitle.copy(fontSize = 28.sp, lineHeight = 34.sp),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = HeaderGutter),
                    )
                    if (mix.subtitle.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = mix.subtitle,
                            style = Immersive.Subhead,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = HeaderGutter),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    val meta = buildList {
                        add(stringResource(R.string.ai_mix_track_count, mix.tracks.size))
                        mix.moodLabel?.let { add(it) }
                        mix.avgBpm?.let { add("$it BPM") }
                    }.joinToString(" • ")
                    Text(
                        text = meta,
                        style = Immersive.Caption.copy(fontWeight = FontWeight.Medium),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = HeaderGutter),
                    )

                    Spacer(Modifier.height(18.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (mix.tracks.size > 1) {
                            ImmersiveCircleButton(
                                icon = Icons.Rounded.Shuffle,
                                contentDescription = stringResource(R.string.immersive_shell_shuffle),
                                onClick = { onPlay(0, true) },
                                tint = Immersive.Text,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Immersive.Accent)
                                .immersiveClickable(onClick = { onPlay(0, false) })
                                .height(44.dp)
                                .padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Immersive.scheme.onPrimary)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(R.string.immersive_shell_play),
                                color = Immersive.scheme.onPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        ImmersiveCircleButton(
                            icon = Icons.Rounded.PlaylistAdd,
                            contentDescription = stringResource(if (onSaveSpotify != null && !isGuest) R.string.ai_mix_save_spotify else R.string.ai_mix_save_local),
                            onClick = { if (onSaveSpotify != null && !isGuest) onSaveSpotify() else onSaveLocal() },
                            tint = Immersive.Text,
                        )
                        ImmersiveCircleButton(
                            icon = Icons.Rounded.Info,
                            contentDescription = stringResource(R.string.ai_mix_why_button),
                            onClick = { showWhy = true },
                            tint = Immersive.Text,
                        )
                    }
                }
            }

            itemsIndexed(mix.tracks, key = { index, track -> "${track.key}:$index" }) { index, track ->
                val song = LocalMixPlayback.toSongsModel(track, index)
                val isCurrent = currentUri.isNotBlank() && (currentUri == song.url || currentUri == track.key)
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

@Composable
private fun MixCollageSleeve(covers: List<String>, fallback: String, modifier: Modifier = Modifier) {
    val distinct = covers.filter { it.isNotBlank() }.distinct()
    if (distinct.size >= 4) {
        Column(modifier.clip(SleeveShape)) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                ImmersiveCover(distinct[0], Modifier.weight(1f).aspectRatio(1f), shape = androidx.compose.ui.graphics.RectangleShape, border = false)
                ImmersiveCover(distinct[1], Modifier.weight(1f).aspectRatio(1f), shape = androidx.compose.ui.graphics.RectangleShape, border = false)
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                ImmersiveCover(distinct[2], Modifier.weight(1f).aspectRatio(1f), shape = androidx.compose.ui.graphics.RectangleShape, border = false)
                ImmersiveCover(distinct[3], Modifier.weight(1f).aspectRatio(1f), shape = androidx.compose.ui.graphics.RectangleShape, border = false)
            }
        }
    } else {
        ImmersiveCover(
            url = distinct.firstOrNull() ?: fallback,
            modifier = modifier,
            shape = SleeveShape,
            placeholderIcon = Icons.Rounded.QueueMusic,
        )
    }
}
