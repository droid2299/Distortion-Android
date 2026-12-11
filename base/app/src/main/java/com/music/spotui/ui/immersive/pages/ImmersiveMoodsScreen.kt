package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.RoundedPolygon
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.ai.MoodSignalSource
import com.music.spotui.data.ai.MoodTagStore
import com.music.spotui.data.ai.TaggedTrack
import com.music.spotui.data.ai.TrackMood
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.expressivePress
import com.music.spotui.ui.immersive.components.immersiveSongListSkeleton
import com.music.spotui.ui.immersive.components.rememberExpressiveMorphShape
import com.music.spotui.ui.look.rememberReduceMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ImmersiveMoodsScreen(
    navController: NavController,
    isGuest: Boolean = GuestSession.active,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedMood by rememberSaveable { mutableStateOf<TrackMood?>(null) }

    val tagged by produceState<List<TaggedTrack>?>(null, isGuest) {
        value = withContext(Dispatchers.IO) { MoodTagStore.loadTaggedLibrary(context, isGuest) }
    }

    ImmersiveMoodsContent(
        tracks = tagged,
        selectedMood = selectedMood,
        onBack = { navController.popBackStack() },
        onSelectMood = { mood -> selectedMood = if (selectedMood == mood) null else mood },
        onPlay = { moodLabel, list, index, shuffle ->
            scope.launch {
                val ordered = if (shuffle) list.shuffled() else list
                val ok = playMoodTracks(context, moodLabel, ordered, if (shuffle) 0 else index, isGuest)
                if (!ok) {
                    Toast.makeText(context, R.string.moods_play_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImmersiveMoodsContent(
    tracks: List<TaggedTrack>?,
    selectedMood: TrackMood?,
    onBack: () -> Unit,
    onSelectMood: (TrackMood) -> Unit,
    onPlay: (label: String, tracks: List<TaggedTrack>, index: Int, shuffle: Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reduceMotion = rememberReduceMotion()
    val all = tracks.orEmpty()
    val countsByMood = remember(all) {
        TrackMood.entries.associateWith { mood -> all.count { mood in it.moods } }
    }
    val shown = remember(all, selectedMood) {
        if (selectedMood == null) all else all.filter { selectedMood in it.moods }
    }
    val acousticCount = remember(all) { all.count { it.signalSource == MoodSignalSource.ACOUSTIC } }
    val playingNow = Graph.currentSongState.playingState.value
    val currentUri = SongPlayer.nowPlaying.value.uri

    ImmersivePage(
        title = stringResource(R.string.moods_title),
        subtitle = stringResource(R.string.moods_subtitle),
        onBack = onBack,
    ) {
        when {
            tracks == null -> immersiveSongListSkeleton(count = 6, keyPrefix = "moods:skeleton")
            all.isEmpty() -> item(key = "moods:empty") {
                ImmersiveMessageState(stringResource(R.string.moods_empty))
            }
            else -> {
                // Lightweight Material 3 Expressive status pill (not a bulky rectangle box).
                item(key = "moods:meta") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Immersive.Gutter, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = scheme.secondaryContainer,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = scheme.onSecondaryContainer,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    stringResource(R.string.moods_summary_badge, all.size, acousticCount),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSecondaryContainer,
                                )
                            }
                        }
                    }
                }

                // Play / Shuffle expressive action bar right at the top so it's never buried below the grid.
                if (shown.isNotEmpty()) {
                    val moodLabel = selectedMood?.label ?: "All Moods"
                    item(key = "moods:play-bar") {
                        val playInteraction = remember { MutableInteractionSource() }
                        val shuffleInteraction = remember { MutableInteractionSource() }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = { onPlay(moodLabel, shown, 0, false) },
                                shape = CircleShape,
                                interactionSource = playInteraction,
                                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .expressivePress(playInteraction),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(R.string.moods_play_label, moodLabel),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                )
                            }
                            FilledTonalIconButton(
                                onClick = { onPlay(moodLabel, shown, 0, true) },
                                shape = RoundedCornerShape(18.dp),
                                interactionSource = shuffleInteraction,
                                modifier = Modifier
                                    .size(52.dp)
                                    .expressivePress(shuffleInteraction),
                            ) {
                                Icon(Icons.Rounded.Shuffle, contentDescription = stringResource(R.string.immersive_shell_shuffle))
                            }
                        }
                    }
                }

                // Material 3 Expressive sculptural shape grid (8 distinct MaterialShapes polygons).
                itemsIndexed(TrackMood.entries.chunked(2), key = { idx, _ -> "mood-row:$idx" }) { _, pair ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        pair.forEach { mood ->
                            ExpressiveMoodShapeTile(
                                mood = mood,
                                count = countsByMood[mood] ?: 0,
                                selected = selectedMood == mood,
                                reduceMotion = reduceMotion,
                                onClick = { onSelectMood(mood) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }

                if (selectedMood != null) {
                    item(key = "moods:selected-tagline") {
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = scheme.tertiaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    moodIcon(selectedMood),
                                    contentDescription = null,
                                    tint = scheme.onTertiaryContainer,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = "${selectedMood.label} · ${selectedMood.tagline}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onTertiaryContainer,
                                )
                            }
                        }
                    }
                }

                if (shown.isNotEmpty()) {
                    val moodLabel = selectedMood?.label ?: "All Moods"
                    item(key = "moods:tracks-header") {
                        SectionHeader("$moodLabel · ${shown.size}")
                    }
                    itemsIndexed(shown, key = { idx, t -> "mt:${t.key}:$idx" }) { index, track ->
                        val song = moodTrackToSong(track, index)
                        val isCurrent = currentUri.isNotBlank() && (currentUri == song.url || currentUri == track.key)
                        ImmersiveSongRow(
                            song = song,
                            playing = isCurrent && playingNow,
                            current = isCurrent,
                            onClick = { onPlay(moodLabel, shown, index, false) },
                            onMore = null,
                        )
                        if (index < shown.lastIndex) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = ImmersiveRowDividerInset)
                                    .height(0.5.dp)
                                    .background(Immersive.Separator),
                            )
                        }
                    }
                } else if (selectedMood != null) {
                    item(key = "moods:filter-empty") {
                        ImmersiveMessageState(stringResource(R.string.moods_filter_empty, selectedMood.label))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExpressiveMoodShapeTile(
    mood: TrackMood,
    count: Int,
    selected: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }

    val basePolygon = remember(mood) { moodBasePolygon(mood) }
    val selectedPolygon = remember(mood) { moodSelectedPolygon(mood) }
    val shape = rememberExpressiveMorphShape(
        from = basePolygon,
        to = selectedPolygon,
        morphed = selected,
        reduceMotion = reduceMotion,
        label = "mood-morph-${mood.name}",
    )

    val (restBg, restFg, restBadgeBg, restBadgeFg) = moodTonalPalette(mood, scheme)
    val bg by animateColorAsState(
        targetValue = if (selected) scheme.primary else restBg,
        label = "mood-bg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) scheme.onPrimary else restFg,
        label = "mood-fg",
    )
    val badgeBg by animateColorAsState(
        targetValue = if (selected) scheme.onPrimary.copy(alpha = 0.2f) else restBadgeBg,
        label = "mood-badge-bg",
    )
    val badgeFg by animateColorAsState(
        targetValue = if (selected) scheme.onPrimary else restBadgeFg,
        label = "mood-badge-fg",
    )
    val tilt by animateFloatAsState(
        targetValue = if (selected) 0f else moodRestTilt(mood),
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "mood-tilt",
    )
    val popScale by animateFloatAsState(
        targetValue = if (selected) 1.03f else 1f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "mood-scale",
    )

    Surface(
        onClick = onClick,
        shape = shape,
        color = bg,
        interactionSource = interaction,
        modifier = modifier
            .aspectRatio(1.06f)
            .graphicsLayer {
                rotationZ = tilt
                scaleX = popScale
                scaleY = popScale
            }
            .expressivePress(interaction),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = moodIcon(mood),
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(30.dp),
                )
                Text(
                    text = mood.label,
                    color = fg,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.3).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Surface(
                    shape = CircleShape,
                    color = badgeBg,
                ) {
                    Text(
                        text = if (count == 1) "1 track" else "$count tracks",
                        color = badgeFg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun moodBasePolygon(mood: TrackMood): RoundedPolygon = when (mood) {
    TrackMood.CHILL -> MaterialShapes.Puffy
    TrackMood.ENERGETIC -> MaterialShapes.SoftBurst
    TrackMood.DARK -> MaterialShapes.Cookie9Sided
    TrackMood.HAPPY -> MaterialShapes.Sunny
    TrackMood.FOCUS -> MaterialShapes.Arch
    TrackMood.WORKOUT -> MaterialShapes.Gem
    TrackMood.ACOUSTIC -> MaterialShapes.Clover4Leaf
    TrackMood.ELECTRONIC -> MaterialShapes.Cookie6Sided
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun moodSelectedPolygon(mood: TrackMood): RoundedPolygon = when (mood) {
    TrackMood.CHILL -> MaterialShapes.Circle
    TrackMood.ENERGETIC -> MaterialShapes.Cookie12Sided
    TrackMood.DARK -> MaterialShapes.Circle
    TrackMood.HAPPY -> MaterialShapes.Flower
    TrackMood.FOCUS -> MaterialShapes.Cookie4Sided
    TrackMood.WORKOUT -> MaterialShapes.SoftBurst
    TrackMood.ACOUSTIC -> MaterialShapes.Circle
    TrackMood.ELECTRONIC -> MaterialShapes.Pill
}

private fun moodRestTilt(mood: TrackMood): Float = when (mood) {
    TrackMood.CHILL -> -1.5f
    TrackMood.ENERGETIC -> 2f
    TrackMood.DARK -> 1.5f
    TrackMood.HAPPY -> -2f
    TrackMood.FOCUS -> 0f
    TrackMood.WORKOUT -> 1.5f
    TrackMood.ACOUSTIC -> -1.5f
    TrackMood.ELECTRONIC -> 1f
}

private data class MoodPalette(
    val bg: Color,
    val fg: Color,
    val badgeBg: Color,
    val badgeFg: Color,
)

private fun moodTonalPalette(
    mood: TrackMood,
    scheme: androidx.compose.material3.ColorScheme,
): MoodPalette = when (mood) {
    TrackMood.CHILL -> MoodPalette(
        bg = scheme.secondaryContainer,
        fg = scheme.onSecondaryContainer,
        badgeBg = scheme.onSecondaryContainer.copy(alpha = 0.14f),
        badgeFg = scheme.onSecondaryContainer,
    )
    TrackMood.ENERGETIC -> MoodPalette(
        bg = scheme.tertiaryContainer,
        fg = scheme.onTertiaryContainer,
        badgeBg = scheme.onTertiaryContainer.copy(alpha = 0.14f),
        badgeFg = scheme.onTertiaryContainer,
    )
    TrackMood.DARK -> MoodPalette(
        bg = scheme.surfaceContainerHighest,
        fg = scheme.onSurface,
        badgeBg = scheme.primary.copy(alpha = 0.18f),
        badgeFg = scheme.primary,
    )
    TrackMood.HAPPY -> MoodPalette(
        bg = scheme.primaryContainer,
        fg = scheme.onPrimaryContainer,
        badgeBg = scheme.onPrimaryContainer.copy(alpha = 0.14f),
        badgeFg = scheme.onPrimaryContainer,
    )
    TrackMood.FOCUS -> MoodPalette(
        bg = scheme.tertiaryContainer,
        fg = scheme.onTertiaryContainer,
        badgeBg = scheme.onTertiaryContainer.copy(alpha = 0.14f),
        badgeFg = scheme.onTertiaryContainer,
    )
    TrackMood.WORKOUT -> MoodPalette(
        bg = scheme.primaryContainer,
        fg = scheme.onPrimaryContainer,
        badgeBg = scheme.onPrimaryContainer.copy(alpha = 0.14f),
        badgeFg = scheme.onPrimaryContainer,
    )
    TrackMood.ACOUSTIC -> MoodPalette(
        bg = scheme.secondaryContainer,
        fg = scheme.onSecondaryContainer,
        badgeBg = scheme.onSecondaryContainer.copy(alpha = 0.14f),
        badgeFg = scheme.onSecondaryContainer,
    )
    TrackMood.ELECTRONIC -> MoodPalette(
        bg = scheme.surfaceContainerHighest,
        fg = scheme.onSurface,
        badgeBg = scheme.tertiary.copy(alpha = 0.18f),
        badgeFg = scheme.tertiary,
    )
}

private fun moodIcon(mood: TrackMood): ImageVector = when (mood) {
    TrackMood.CHILL -> Icons.Rounded.SelfImprovement
    TrackMood.ENERGETIC -> Icons.Rounded.Bolt
    TrackMood.DARK -> Icons.Rounded.NightsStay
    TrackMood.HAPPY -> Icons.Rounded.WbSunny
    TrackMood.FOCUS -> Icons.Rounded.CenterFocusStrong
    TrackMood.WORKOUT -> Icons.Rounded.FitnessCenter
    TrackMood.ACOUSTIC -> Icons.Rounded.MusicNote
    TrackMood.ELECTRONIC -> Icons.Rounded.GraphicEq
}

private fun moodTrackToSong(track: TaggedTrack, index: Int): SongsModel = SongsModel(
    id = track.key.hashCode().let { if (it == 0) index + 1 else it },
    title = track.title,
    album = track.moods.joinToString(" · ") { it.label },
    singer = track.artist,
    coverUri = track.coverUri,
    url = if (track.spotifyTrackId.isNotBlank()) "spotify:track:${track.spotifyTrackId}" else track.key,
    spotifyTrackId = track.spotifyTrackId,
)

private suspend fun playMoodTracks(
    context: android.content.Context,
    title: String,
    tracks: List<TaggedTrack>,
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
        val songs = tracks.mapIndexedNotNull { i, t -> t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { moodTrackToSong(t, i) } }
        val start = songs.firstOrNull { it.spotifyTrackId == picked.spotifyTrackId } ?: return false
        val uris = songs.map { it.url }
        withContext(Dispatchers.Main) {
            SongPlayer.registerContext(uris, "distortion:mood:${title.hashCode()}")
            SongPlayer.playSong(start.url, context, order = uris, songs = songs)
        }
        return true
    }
    if (picked.spotifyTrackId.isNotBlank()) {
        val songs = tracks.mapIndexedNotNull { i, t -> t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { moodTrackToSong(t, i) } }
        val start = songs.firstOrNull { it.spotifyTrackId == picked.spotifyTrackId } ?: return false
        return ExtensionAudio.playList(songs, start, title, false)
    }
    if (localPlayable.isNotEmpty()) {
        withContext(Dispatchers.Main) { LocalPlayer.play(localPlayable, 0, context = title) }
        return true
    }
    return false
}
