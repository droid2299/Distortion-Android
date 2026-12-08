package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
                // Status summary pill.
                item(key = "moods:meta") {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Immersive.Accent, modifier = Modifier.size(20.dp))
                            Text(
                                stringResource(R.string.moods_summary_badge, all.size, acousticCount),
                                style = Immersive.Subhead,
                            )
                        }
                    }
                }

                // Material 3 Expressive 2-column morphing mood grid.
                itemsIndexed(TrackMood.entries.chunked(2), key = { idx, _ -> "mood-row:$idx" }) { _, pair ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Immersive.Gutter, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pair.forEach { mood ->
                            ExpressiveMoodCard(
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

                if (shown.isNotEmpty()) {
                    val moodLabel = selectedMood?.label ?: "All Moods"
                    item(key = "moods:play-bar") {
                        val playInteraction = remember { MutableInteractionSource() }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Immersive.Gutter, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = { onPlay(moodLabel, shown, 0, false) },
                                shape = CircleShape,
                                interactionSource = playInteraction,
                                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                                modifier = Modifier.weight(1f).expressivePress(playInteraction),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.moods_play_label, moodLabel), fontWeight = FontWeight.SemiBold)
                            }
                            FilledTonalIconButton(
                                onClick = { onPlay(moodLabel, shown, 0, true) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.Shuffle, contentDescription = stringResource(R.string.immersive_shell_shuffle))
                            }
                        }
                    }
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
private fun ExpressiveMoodCard(
    mood: TrackMood,
    count: Int,
    selected: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val corner by animateDpAsState(
        targetValue = if (selected) 28.dp else 18.dp,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "moodCorner",
    )
    val bg by animateColorAsState(
        targetValue = when {
            selected -> scheme.primaryContainer
            mood.ordinal % 3 == 0 -> scheme.surfaceContainerHigh
            else -> scheme.surfaceContainer
        },
        label = "moodBg",
    )
    val fg = if (selected) scheme.onPrimaryContainer else scheme.onSurface
    val icon: ImageVector = when (mood) {
        TrackMood.CHILL -> Icons.Rounded.SelfImprovement
        TrackMood.ENERGETIC -> Icons.Rounded.Bolt
        TrackMood.DARK -> Icons.Rounded.NightsStay
        TrackMood.HAPPY -> Icons.Rounded.WbSunny
        TrackMood.FOCUS -> Icons.Rounded.CenterFocusStrong
        TrackMood.WORKOUT -> Icons.Rounded.FitnessCenter
        TrackMood.ACOUSTIC -> Icons.Rounded.MusicNote
        TrackMood.ELECTRONIC -> Icons.Rounded.GraphicEq
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(corner),
        color = bg,
        interactionSource = interaction,
        modifier = modifier.expressivePress(interaction),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = if (selected) fg else scheme.primary, modifier = Modifier.size(22.dp))
                Surface(shape = CircleShape, color = if (selected) scheme.primary else scheme.surfaceContainerHighest) {
                    Text(
                        "$count",
                        color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(mood.label, color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(mood.tagline, color = fg.copy(alpha = 0.75f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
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
