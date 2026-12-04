package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.ai.FlowArc
import com.music.spotui.data.ai.SkipAwareShuffler
import com.music.spotui.data.ai.VibeFlowEngine
import com.music.spotui.data.ai.VibeFlowPlan
import com.music.spotui.data.ai.VibeTrack
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.expressivePress
import com.music.spotui.ui.immersive.components.immersiveSongListSkeleton
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.localPlaylistRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ImmersiveVibeFlowScreen(
    navController: NavController,
    isGuest: Boolean = GuestSession.active,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by rememberSaveable { mutableIntStateOf(0) } // 0 = Energy Curve DJ, 1 = Match This Vibe
    var selectedArc by rememberSaveable { mutableStateOf(FlowArc.WAVE) }
    var skipAware by rememberSaveable { mutableStateOf(true) }
    var selectedSeedKey by rememberSaveable { mutableStateOf<String?>(null) }

    val candidates by produceState<List<VibeTrack>?>(null, isGuest) {
        value = withContext(Dispatchers.IO) { VibeFlowEngine.loadCandidates(context, isGuest) }
    }

    val shuffler = remember { SkipAwareShuffler() }

    ImmersiveVibeFlowContent(
        candidates = candidates,
        mode = mode,
        arc = selectedArc,
        skipAware = skipAware,
        selectedSeedKey = selectedSeedKey,
        onBack = { navController.popBackStack() },
        onModeChange = { mode = it },
        onSelectArc = { selectedArc = it },
        onToggleSkipAware = { skipAware = !skipAware },
        onSelectSeed = { selectedSeedKey = it.key },
        onPlay = { title, tracks, index, shuffle ->
            scope.launch {
                val ordered = if (shuffle && skipAware) shuffler.rankUpcoming(tracks.shuffled())
                else if (shuffle) tracks.shuffled()
                else tracks
                val ok = playVibeTracks(context, title, ordered, if (shuffle) 0 else index, isGuest)
                if (!ok) {
                    Toast.makeText(context, R.string.vibe_flow_play_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
        onSaveLocal = { title, tracks ->
            scope.launch {
                val id = saveVibeTracksAsLocalPlaylist(title, tracks)
                if (id != null) {
                    Toast.makeText(context, R.string.vibe_flow_saved_local, Toast.LENGTH_SHORT).show()
                    navController.navigate(localPlaylistRoute(id))
                } else {
                    Toast.makeText(context, R.string.vibe_flow_save_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImmersiveVibeFlowContent(
    candidates: List<VibeTrack>?,
    mode: Int,
    arc: FlowArc,
    skipAware: Boolean,
    selectedSeedKey: String?,
    onBack: () -> Unit,
    onModeChange: (Int) -> Unit,
    onSelectArc: (FlowArc) -> Unit,
    onToggleSkipAware: () -> Unit,
    onSelectSeed: (VibeTrack) -> Unit,
    onPlay: (title: String, tracks: List<VibeTrack>, index: Int, shuffle: Boolean) -> Unit,
    onSaveLocal: (title: String, tracks: List<VibeTrack>) -> Unit,
) {
    val reduceMotion = rememberReduceMotion()
    val scheme = MaterialTheme.colorScheme
    val pool = candidates.orEmpty()
    val plan: VibeFlowPlan? = remember(pool, arc) {
        if (pool.isEmpty()) null else VibeFlowEngine.sequenceByArc(pool, arc)
    }
    val seed: VibeTrack? = remember(pool, selectedSeedKey) {
        pool.firstOrNull { it.key == selectedSeedKey } ?: pool.firstOrNull()
    }
    val matchedTracks: List<VibeTrack> = remember(pool, seed) {
        if (seed == null) emptyList() else VibeFlowEngine.matchVibe(seed, pool)
    }
    val activeTracks = if (mode == 0) plan?.tracks.orEmpty() else matchedTracks
    val activeTitle = if (mode == 0) "Vibe Flow · ${arc.label}" else "Match Vibe · ${seed?.title.orEmpty()}"
    val playingNow = Graph.currentSongState.playingState.value
    val currentUri = SongPlayer.nowPlaying.value.uri

    ImmersivePage(
        title = stringResource(R.string.vibe_flow_title),
        subtitle = stringResource(R.string.vibe_flow_subtitle),
        onBack = onBack,
    ) {
        // Material 3 Expressive segmented mode selector.
        item(key = "vibe:mode") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ExpressiveModePill(
                    label = stringResource(R.string.vibe_flow_mode_arc),
                    icon = Icons.Rounded.Waves,
                    selected = mode == 0,
                    reduceMotion = reduceMotion,
                    onClick = { onModeChange(0) },
                    modifier = Modifier.weight(1f),
                )
                ExpressiveModePill(
                    label = stringResource(R.string.vibe_flow_mode_match),
                    icon = Icons.Rounded.Radio,
                    selected = mode == 1,
                    reduceMotion = reduceMotion,
                    onClick = { onModeChange(1) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        when {
            candidates == null -> immersiveSongListSkeleton(count = 6, keyPrefix = "vibe:skeleton")
            pool.isEmpty() -> item(key = "vibe:empty") {
                ImmersiveMessageState(stringResource(R.string.vibe_flow_empty))
            }
            else -> {
                if (mode == 0) {
                    // Expressive Arc Selector (4 morphing tonal cards).
                    item(key = "vibe:arcs") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = Immersive.Gutter, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(FlowArc.entries, key = { it.name }) { candidate ->
                                ExpressiveArcCard(
                                    arc = candidate,
                                    selected = candidate == arc,
                                    reduceMotion = reduceMotion,
                                    onClick = { onSelectArc(candidate) },
                                )
                            }
                        }
                    }

                    // Material 3 Expressive Energy Curve Visualizer card.
                    plan?.let { p ->
                        item(key = "vibe:curve") {
                            EnergyCurveCard(plan = p, modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 10.dp))
                        }
                    }
                } else {
                    // Match This Vibe seed picker carousel.
                    item(key = "vibe:seed-header") {
                        SectionHeader(stringResource(R.string.vibe_flow_pick_seed))
                    }
                    item(key = "vibe:seeds") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = Immersive.Gutter),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(pool.take(15), key = { it.key }) { track ->
                                val isSeed = track.key == seed?.key
                                Surface(
                                    onClick = { onSelectSeed(track) },
                                    shape = RoundedCornerShape(if (isSeed) 24.dp else 16.dp),
                                    color = if (isSeed) scheme.primaryContainer else scheme.surfaceContainer,
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        ImmersiveCover(track.coverUri, Modifier.size(40.dp), shape = Immersive.CoverSmall, border = false)
                                        Column(Modifier.width(120.dp)) {
                                            Text(
                                                track.title,
                                                style = Immersive.BodyStrong.copy(
                                                    color = if (isSeed) scheme.onPrimaryContainer else scheme.onSurface,
                                                ),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                track.artist,
                                                style = Immersive.Caption.copy(
                                                    color = if (isSeed) scheme.onPrimaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant,
                                                ),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Expressive Action Bar + Skip-Aware Shuffle toggle.
                item(key = "vibe:actions") {
                    val playInteraction = remember { MutableInteractionSource() }
                    Column(Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(
                                onClick = { onPlay(activeTitle, activeTracks, 0, false) },
                                shape = CircleShape,
                                interactionSource = playInteraction,
                                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                                modifier = Modifier.weight(1f).expressivePress(playInteraction),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.vibe_flow_play_set), fontWeight = FontWeight.SemiBold)
                            }
                            FilledTonalIconButton(
                                onClick = { onPlay(activeTitle, activeTracks, 0, true) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.Shuffle, contentDescription = stringResource(R.string.immersive_shell_shuffle))
                            }
                            FilledTonalIconButton(
                                onClick = { onSaveLocal(activeTitle, activeTracks) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.PlaylistAdd, contentDescription = stringResource(R.string.vibe_flow_save_local))
                            }
                        }
                        FilterChip(
                            selected = skipAware,
                            onClick = onToggleSkipAware,
                            leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Text(stringResource(R.string.vibe_flow_skip_aware)) },
                        )
                    }
                }

                item(key = "vibe:tracks-header") {
                    SectionHeader(stringResource(R.string.vibe_flow_up_next, activeTracks.size))
                }
                itemsIndexed(activeTracks, key = { idx, t -> "vt:${t.key}:$idx" }) { index, track ->
                    val song = vibeTrackToSong(track, index)
                    val isCurrent = currentUri.isNotBlank() && (currentUri == song.url || currentUri == track.key)
                    ImmersiveSongRow(
                        song = song,
                        playing = isCurrent && playingNow,
                        current = isCurrent,
                        trackNumber = index + 1,
                        onClick = { onPlay(activeTitle, activeTracks, index, false) },
                        onMore = null,
                    )
                    if (index < activeTracks.lastIndex) {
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
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExpressiveModePill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val corner by animateDpAsState(
        targetValue = if (selected) 26.dp else 14.dp,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "modeCorner",
    )
    val bg by animateColorAsState(
        targetValue = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
        label = "modeBg",
    )
    val fg = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(corner),
        color = bg,
        interactionSource = interaction,
        modifier = modifier.expressivePress(interaction),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, color = fg, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExpressiveArcCard(
    arc: FlowArc,
    selected: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val corner by animateDpAsState(
        targetValue = if (selected) 28.dp else 18.dp,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "arcCorner",
    )
    val bg by animateColorAsState(
        targetValue = if (selected) scheme.tertiaryContainer else scheme.surfaceContainer,
        label = "arcBg",
    )
    val fg = if (selected) scheme.onTertiaryContainer else scheme.onSurface
    val icon = when (arc) {
        FlowArc.WAVE -> Icons.Rounded.Waves
        FlowArc.PEAK -> Icons.Rounded.Bolt
        FlowArc.FLOW -> Icons.Rounded.GraphicEq
        FlowArc.UNWIND -> Icons.Rounded.NightsStay
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(corner),
        color = bg,
        interactionSource = interaction,
        modifier = Modifier.width(152.dp).expressivePress(interaction),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(24.dp))
            Text(arc.label, color = fg, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(arc.tagline, color = fg.copy(alpha = 0.78f), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2)
        }
    }
}

@Composable
private fun EnergyCurveCard(plan: VibeFlowPlan, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = scheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(
                        stringResource(R.string.vibe_flow_smoothness, plan.smoothnessPercent),
                        style = Immersive.Headline.copy(fontWeight = FontWeight.Bold),
                    )
                    val meta = buildList {
                        add("${plan.tracks.size} tracks")
                        plan.bpmRange?.let { add("${it.first}–${it.last} BPM") }
                        if (plan.analyzedCount > 0) add("${plan.analyzedCount} acoustic profiles")
                    }.joinToString(" · ")
                    Text(meta, style = Immersive.Caption)
                }
                Surface(shape = CircleShape, color = scheme.primaryContainer) {
                    Text(
                        plan.arc.label,
                        color = scheme.onPrimaryContainer,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            val lineColor = scheme.primary
            val fillColor = scheme.primary.copy(alpha = 0.18f)
            val points = plan.energyCurve
            Canvas(Modifier.fillMaxWidth().height(76.dp)) {
                if (points.size < 2) return@Canvas
                val stepX = size.width / (points.size - 1)
                val path = Path()
                val fillPath = Path()
                points.forEachIndexed { i, e ->
                    val x = i * stepX
                    val y = size.height * (1f - e.coerceIn(0.1f, 0.95f))
                    if (i == 0) {
                        path.moveTo(x, y)
                        fillPath.moveTo(x, size.height)
                        fillPath.lineTo(x, y)
                    } else {
                        val prevX = (i - 1) * stepX
                        val prevY = size.height * (1f - points[i - 1].coerceIn(0.1f, 0.95f))
                        val cx = (prevX + x) / 2f
                        path.cubicTo(cx, prevY, cx, y, x, y)
                        fillPath.cubicTo(cx, prevY, cx, y, x, y)
                    }
                }
                fillPath.lineTo(size.width, size.height)
                fillPath.close()
                drawPath(fillPath, Brush.verticalGradient(listOf(fillColor, fillColor.copy(alpha = 0f))))
                drawPath(path, color = lineColor, style = Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                points.forEachIndexed { i, e ->
                    if (i == 0 || i == points.lastIndex || i == points.size / 2) {
                        drawCircle(lineColor, radius = 7f, center = Offset(i * stepX, size.height * (1f - e.coerceIn(0.1f, 0.95f))))
                    }
                }
            }
        }
    }
}

private fun vibeTrackToSong(track: VibeTrack, index: Int): SongsModel = SongsModel(
    id = track.key.hashCode().let { if (it == 0) index + 1 else it },
    title = track.title,
    album = track.album,
    singer = track.artist,
    coverUri = track.coverUri,
    url = if (track.spotifyTrackId.isNotBlank()) "spotify:track:${track.spotifyTrackId}" else track.key,
    spotifyTrackId = track.spotifyTrackId,
)

private suspend fun playVibeTracks(
    context: android.content.Context,
    title: String,
    tracks: List<VibeTrack>,
    index: Int,
    isGuest: Boolean,
): Boolean {
    if (tracks.isEmpty()) return false
    val safeIndex = index.coerceIn(tracks.indices)
    val picked = tracks[safeIndex]
    val localPlayable = tracks.mapNotNull { it.localTrack }.filter { it.uri.scheme != ExtensionAudio.SCHEME }
    if (picked.localTrack != null && picked.localTrack.uri.scheme != ExtensionAudio.SCHEME) {
        val localIdx = localPlayable.indexOfFirst { it.id == picked.localTrack.id }.coerceAtLeast(0)
        withContext(Dispatchers.Main) { LocalPlayer.play(localPlayable, localIdx, context = title) }
        return true
    }
    if (!isGuest && picked.spotifyTrackId.isNotBlank()) {
        val songs = tracks.mapIndexedNotNull { i, t -> t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { vibeTrackToSong(t, i) } }
        val start = songs.firstOrNull { it.spotifyTrackId == picked.spotifyTrackId } ?: return false
        val uris = songs.map { it.url }
        withContext(Dispatchers.Main) {
            SongPlayer.registerContext(uris, "distortion:vibeflow:${title.hashCode()}")
            SongPlayer.playSong(start.url, context, order = uris, songs = songs)
        }
        return true
    }
    if (picked.spotifyTrackId.isNotBlank()) {
        val songs = tracks.mapIndexedNotNull { i, t -> t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { vibeTrackToSong(t, i) } }
        val start = songs.firstOrNull { it.spotifyTrackId == picked.spotifyTrackId } ?: return false
        return ExtensionAudio.playList(songs, start, title, false)
    }
    if (localPlayable.isNotEmpty()) {
        withContext(Dispatchers.Main) { LocalPlayer.play(localPlayable, 0, context = title) }
        return true
    }
    return false
}

private suspend fun saveVibeTracksAsLocalPlaylist(title: String, tracks: List<VibeTrack>): String? {
    val locals = tracks.mapIndexedNotNull { i, t ->
        t.localTrack ?: t.spotifyTrackId.takeIf { it.isNotBlank() }?.let {
            ExtensionAudio.localTrack(vibeTrackToSong(t, i))
        }
    }
    if (locals.isEmpty()) return null
    return withContext(Dispatchers.Main) {
        val created = LocalPlaylists.create(title)
        locals.forEach { LocalPlaylists.add(created.id, it) }
        created.id
    }
}
