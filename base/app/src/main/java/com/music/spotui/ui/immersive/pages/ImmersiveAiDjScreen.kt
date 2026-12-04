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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.ai.DjCandidate
import com.music.spotui.data.ai.DjPlaylistResult
import com.music.spotui.data.ai.OnDeviceAiCapability
import com.music.spotui.data.ai.OnDeviceAiStatus
import com.music.spotui.data.ai.PromptDjEngine
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalPlaylists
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
internal fun ImmersiveAiDjScreen(
    navController: NavController,
    isGuest: Boolean = GuestSession.active,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val aiStatus = remember(context) { OnDeviceAiCapability.inspect(context) }

    var prompt by rememberSaveable { mutableStateOf("") }
    var activePrompt by rememberSaveable { mutableStateOf("") }
    var remixSeed by rememberSaveable { mutableIntStateOf(0) }

    val candidates by produceState<List<DjCandidate>?>(null, isGuest) {
        value = withContext(Dispatchers.IO) { PromptDjEngine.loadCandidates(context, isGuest) }
    }

    val defaultPrompt = stringResource(R.string.ai_dj_preset_late_night)
    LaunchedEffect(candidates) {
        if (candidates != null && activePrompt.isBlank() && prompt.isBlank()) {
            prompt = defaultPrompt
            activePrompt = defaultPrompt
        }
    }

    val result = remember(candidates, activePrompt, remixSeed) {
        candidates?.let { list ->
            val q = activePrompt.ifBlank { defaultPrompt }
            PromptDjEngine.generateSet(q, list, maxTracks = 20, remixSeed = remixSeed)
        }
    }

    ImmersiveAiDjContent(
        aiStatus = aiStatus,
        prompt = prompt,
        onPromptChange = { prompt = it },
        onSubmitPrompt = { nextPrompt ->
            val cleaned = nextPrompt.trim()
            if (cleaned.isNotEmpty()) {
                prompt = cleaned
                activePrompt = cleaned
                remixSeed = 0
            }
        },
        onRemix = { remixSeed++ },
        result = result,
        libraryEmpty = candidates != null && candidates!!.isEmpty(),
        onBack = { navController.popBackStack() },
        onPlay = { title, tracks, index, shuffle ->
            scope.launch {
                val ordered = if (shuffle) tracks.shuffled() else tracks
                val ok = playDjTracks(context, title, ordered, if (shuffle) 0 else index, isGuest)
                if (!ok) {
                    Toast.makeText(context, R.string.ai_dj_play_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
        onSaveLocal = { title, tracks ->
            val localTracks = tracks.mapNotNull { it.localTrack }
            if (localTracks.isEmpty()) {
                Toast.makeText(context, R.string.ai_dj_save_no_local, Toast.LENGTH_SHORT).show()
            } else {
                val created = LocalPlaylists.create(title)
                localTracks.forEach { LocalPlaylists.add(created.id, it) }
                Toast.makeText(
                    context,
                    context.getString(R.string.ai_dj_saved_local, created.name),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ImmersiveAiDjContent(
    aiStatus: OnDeviceAiStatus,
    prompt: String,
    onPromptChange: (String) -> Unit,
    onSubmitPrompt: (String) -> Unit,
    onRemix: () -> Unit,
    result: DjPlaylistResult?,
    libraryEmpty: Boolean,
    onBack: () -> Unit,
    onPlay: (title: String, tracks: List<DjCandidate>, index: Int, shuffle: Boolean) -> Unit,
    onSaveLocal: (title: String, tracks: List<DjCandidate>) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reduce = rememberReduceMotion()
    val currentUri = runCatching { SongPlayer.nowPlaying.value.uri }.getOrDefault("")
    val playingNow = runCatching { Graph.currentSongState.playingState.value }.getOrDefault(false)
    val presets = listOf(
        stringResource(R.string.ai_dj_preset_late_night),
        stringResource(R.string.ai_dj_preset_workout),
        stringResource(R.string.ai_dj_preset_focus),
        stringResource(R.string.ai_dj_preset_morning),
        stringResource(R.string.ai_dj_preset_throwbacks),
        stringResource(R.string.ai_dj_preset_dark_bass),
    )

    ImmersivePage(
        title = stringResource(R.string.ai_dj_title),
        onBack = onBack,
    ) {
        item(key = "aidj:status") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (aiStatus.geminiNanoAvailable) scheme.tertiaryContainer else scheme.secondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = if (aiStatus.geminiNanoAvailable) scheme.onTertiaryContainer else scheme.onSecondaryContainer,
                        )
                        Text(
                            text = aiStatus.engineLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (aiStatus.geminiNanoAvailable) scheme.onTertiaryContainer else scheme.onSecondaryContainer,
                        )
                    }
                }
            }
        }

        item(key = "aidj:composer") {
            val buildInteraction = remember { MutableInteractionSource() }
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = scheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 10.dp),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.ai_dj_composer_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                    )
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = onPromptChange,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.ai_dj_prompt_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onSubmitPrompt(prompt) }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = scheme.surfaceContainerLowest,
                            unfocusedContainerColor = scheme.surfaceContainerLowest,
                        ),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { onSubmitPrompt(prompt) },
                            enabled = prompt.isNotBlank(),
                            shape = CircleShape,
                            interactionSource = buildInteraction,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .expressivePress(buildInteraction),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.ai_dj_build_button),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        item(key = "aidj:presets") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = Immersive.Gutter, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(presets, key = { it }) { preset ->
                    val selected = prompt.equals(preset, ignoreCase = true)
                    val corner by animateDpAsState(
                        targetValue = if (selected) 14.dp else 22.dp,
                        animationSpec = if (reduce) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "preset-corner",
                    )
                    val bg by animateColorAsState(
                        targetValue = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
                        label = "preset-bg",
                    )
                    val fg by animateColorAsState(
                        targetValue = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                        label = "preset-fg",
                    )
                    val chipInteraction = remember { MutableInteractionSource() }
                    Surface(
                        onClick = { onSubmitPrompt(preset) },
                        shape = RoundedCornerShape(corner),
                        color = bg,
                        interactionSource = chipInteraction,
                        modifier = Modifier.expressivePress(chipInteraction),
                    ) {
                        Text(
                            text = preset,
                            color = fg,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }

        when {
            result == null -> immersiveSongListSkeleton(count = 6, keyPrefix = "aidj:skeleton")
            libraryEmpty || result.tracks.isEmpty() -> {
                item(key = "aidj:empty") {
                    ImmersiveMessageState(
                        message = stringResource(R.string.ai_dj_empty),
                    )
                }
            }
            else -> {
                item(key = "aidj:hero") {
                    val playInteraction = remember { MutableInteractionSource() }
                    val candidateList = remember(result) { result.tracks.map { it.candidate } }
                    val hasLocal = remember(candidateList) { candidateList.any { it.localTrack != null } }
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = scheme.primaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Immersive.Gutter, vertical = 12.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = scheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = stringResource(R.string.ai_dj_set_eyebrow),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = scheme.onPrimaryContainer.copy(alpha = 0.8f),
                                )
                            }
                            Text(
                                text = result.title,
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 28.sp,
                                    lineHeight = 32.sp,
                                ),
                                color = scheme.onPrimaryContainer,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = result.djNote,
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onPrimaryContainer.copy(alpha = 0.88f),
                            )
                            if (result.intent.cueLabels.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    result.intent.cueLabels.forEach { cue ->
                                        Surface(
                                            shape = CircleShape,
                                            color = scheme.onPrimaryContainer.copy(alpha = 0.14f),
                                        ) {
                                            Text(
                                                text = cue,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = scheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(
                                    onClick = { onPlay(result.title, candidateList, 0, false) },
                                    shape = CircleShape,
                                    interactionSource = playInteraction,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .expressivePress(playInteraction),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.ai_dj_play_set), fontWeight = FontWeight.Bold)
                                }
                                FilledTonalIconButton(
                                    onClick = { onPlay(result.title, candidateList, 0, true) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(Icons.Rounded.Shuffle, contentDescription = stringResource(R.string.ai_dj_shuffle_set))
                                }
                                FilledTonalIconButton(
                                    onClick = onRemix,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.ai_dj_remix_set))
                                }
                                if (hasLocal) {
                                    FilledTonalIconButton(
                                        onClick = { onSaveLocal(result.title, candidateList) },
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.BookmarkAdd,
                                            contentDescription = stringResource(R.string.ai_dj_save_local_cd),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "aidj:tracks-header") {
                    SectionHeader(stringResource(R.string.ai_dj_tracks_header, result.tracks.size))
                }

                val candidateList = result.tracks.map { it.candidate }
                itemsIndexed(result.tracks, key = { idx, item -> "dj:${item.candidate.key}:$idx" }) { index, selectedTrack ->
                    val c = selectedTrack.candidate
                    val subtitle = buildString {
                        if (c.artist.isNotBlank()) append(c.artist)
                        if (selectedTrack.matchReason.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(selectedTrack.matchReason)
                        }
                    }
                    val song = djCandidateToSong(c, index).copy(singer = subtitle)
                    val isCurrent = currentUri.isNotBlank() && (currentUri == song.url || currentUri == c.key)
                    ImmersiveSongRow(
                        song = song,
                        playing = isCurrent && playingNow,
                        current = isCurrent,
                        onClick = { onPlay(result.title, candidateList, index, false) },
                        onMore = null,
                    )
                    if (index < result.tracks.lastIndex) {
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

private fun djCandidateToSong(track: DjCandidate, index: Int): SongsModel = SongsModel(
    id = track.key.hashCode().let { if (it == 0) index + 1 else it },
    title = track.title,
    album = track.album,
    singer = track.artist,
    coverUri = track.coverUri,
    url = if (track.spotifyTrackId.isNotBlank()) "spotify:track:${track.spotifyTrackId}" else track.key,
    spotifyTrackId = track.spotifyTrackId,
)

private suspend fun playDjTracks(
    context: android.content.Context,
    title: String,
    tracks: List<DjCandidate>,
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
        val songs = tracks.mapIndexedNotNull { i, t ->
            t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { djCandidateToSong(t, i) }
        }
        val start = songs.firstOrNull { it.spotifyTrackId == picked.spotifyTrackId } ?: return false
        val uris = songs.map { it.url }
        withContext(Dispatchers.Main) {
            SongPlayer.registerContext(uris, "distortion:ai-dj:${title.hashCode()}")
            SongPlayer.playSong(start.url, context, order = uris, songs = songs)
        }
        return true
    }
    if (picked.spotifyTrackId.isNotBlank()) {
        val songs = tracks.mapIndexedNotNull { i, t ->
            t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { djCandidateToSong(t, i) }
        }
        val start = songs.firstOrNull { it.spotifyTrackId == picked.spotifyTrackId } ?: return false
        return ExtensionAudio.playList(songs, start, title, false)
    }
    if (localPlayable.isNotEmpty()) {
        withContext(Dispatchers.Main) { LocalPlayer.play(localPlayable, 0, context = title) }
        return true
    }
    return false
}
