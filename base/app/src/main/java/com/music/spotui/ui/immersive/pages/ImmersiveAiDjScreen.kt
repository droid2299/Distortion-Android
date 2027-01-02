package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.RoundedPolygon
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.ai.DjCandidate
import com.music.spotui.data.ai.DjPlaylistResult
import com.music.spotui.data.ai.GeneratedPlaybackEngine
import com.music.spotui.data.ai.GeneratedPlaybackPlan
import com.music.spotui.data.ai.OnDeviceAiCapability
import com.music.spotui.data.ai.OnDeviceAiStatus
import com.music.spotui.data.ai.PlaybackStartResult
import com.music.spotui.data.ai.PromptDjEngine
import com.music.spotui.data.ai.toGeneratedItem
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveCover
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
                val result = playDjTracks(context, title, ordered, if (shuffle) 0 else index, isGuest)
                when (result) {
                    is PlaybackStartResult.Started, PlaybackStartResult.Cancelled -> Unit
                    PlaybackStartResult.BlockedDataSaver ->
                        Toast.makeText(context, R.string.data_saver_blocked, Toast.LENGTH_SHORT).show()
                    is PlaybackStartResult.Unavailable, is PlaybackStartResult.TimedOut, is PlaybackStartResult.Failed ->
                        Toast.makeText(context, R.string.ai_dj_play_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
        onSaveLocal = { title, tracks ->
            scope.launch {
                val saved = GeneratedPlaybackEngine.saveAsLocalPlaylistResult(
                    context = context,
                    name = title,
                    tracks = tracks.map { it.toGeneratedItem() },
                )
                if (saved.isSuccess) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.ai_dj_saved_local, title),
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    val hasSaveable = tracks.any { it.localTrack != null || it.spotifyTrackId.isNotBlank() }
                    val errorRes = if (hasSaveable) R.string.ai_mix_save_failed else R.string.ai_dj_save_no_local
                    Toast.makeText(context, errorRes, Toast.LENGTH_SHORT).show()
                }
            }
        },
    )
}

private data class DjPresetSpec(
    val label: String,
    val icon: ImageVector,
    val polygon: RoundedPolygon,
    val selectedPolygon: RoundedPolygon,
)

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
        DjPresetSpec(stringResource(R.string.ai_dj_preset_late_night), Icons.Rounded.NightsStay, MaterialShapes.Cookie9Sided, MaterialShapes.Circle),
        DjPresetSpec(stringResource(R.string.ai_dj_preset_workout), Icons.Rounded.Bolt, MaterialShapes.SoftBurst, MaterialShapes.Cookie12Sided),
        DjPresetSpec(stringResource(R.string.ai_dj_preset_focus), Icons.Rounded.CenterFocusStrong, MaterialShapes.Arch, MaterialShapes.Cookie4Sided),
        DjPresetSpec(stringResource(R.string.ai_dj_preset_morning), Icons.Rounded.WbSunny, MaterialShapes.Sunny, MaterialShapes.Flower),
        DjPresetSpec(stringResource(R.string.ai_dj_preset_throwbacks), Icons.Rounded.History, MaterialShapes.Clover4Leaf, MaterialShapes.Circle),
        DjPresetSpec(stringResource(R.string.ai_dj_preset_dark_bass), Icons.Rounded.GraphicEq, MaterialShapes.Gem, MaterialShapes.SoftBurst),
    )

    val burstWatermark = MaterialShapes.SoftBurst.toShape()

    ImmersivePage(
        title = stringResource(R.string.ai_dj_title),
        onBack = onBack,
    ) {
        // 1. PixelPlayer-inspired Sculptural Prompt Studio with docked pill search/prompt bar.
        item(key = "aidj:composer") {
            val goInteraction = remember { MutableInteractionSource() }
            Surface(
                shape = RoundedCornerShape(34.dp),
                color = scheme.tertiaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
            ) {
                Box(Modifier.fillMaxWidth()) {
                    // Playful MaterialShapes ambient emblem tucked into the corner
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 26.dp, y = (-24).dp)
                            .size(124.dp)
                            .rotate(18f)
                            .clip(burstWatermark)
                            .background(scheme.onTertiaryContainer.copy(alpha = 0.08f)),
                    )
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = scheme.onTertiaryContainer.copy(alpha = 0.14f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.AutoAwesome,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = scheme.onTertiaryContainer,
                                    )
                                    Text(
                                        text = aiStatus.engineLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = scheme.onTertiaryContainer,
                                    )
                                }
                            }
                        }

                        Text(
                            text = stringResource(R.string.ai_dj_composer_title),
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Black,
                                letterSpacing = (-0.4).sp,
                            ),
                            color = scheme.onTertiaryContainer,
                        )

                        // Sleek PixelPlayer docked pill prompt bar with integrated Go button
                        Surface(
                            shape = CircleShape,
                            color = scheme.surfaceContainerLowest,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 20.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                    if (prompt.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.ai_dj_prompt_hint),
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    BasicTextField(
                                        value = prompt,
                                        onValueChange = onPromptChange,
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                                            color = scheme.onSurface,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        cursorBrush = SolidColor(scheme.primary),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = { onSubmitPrompt(prompt) }),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                FilledIconButton(
                                    onClick = { onSubmitPrompt(prompt) },
                                    enabled = prompt.isNotBlank(),
                                    shape = CircleShape,
                                    interactionSource = goInteraction,
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = scheme.primary,
                                        contentColor = scheme.onPrimary,
                                    ),
                                    modifier = Modifier
                                        .size(46.dp)
                                        .expressivePress(goInteraction),
                                ) {
                                    Icon(
                                        Icons.Rounded.AutoAwesome,
                                        contentDescription = stringResource(R.string.ai_dj_build_button),
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Fun Sculptural Material 3 Expressive Vibe Preset Blocks (replaces plain text chips).
        item(key = "aidj:presets") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = Immersive.Gutter, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(presets, key = { _, item -> item.label }) { index, spec ->
                    val selected = prompt.equals(spec.label, ignoreCase = true)
                    val chipInteraction = remember { MutableInteractionSource() }
                    val blockCorner by animateDpAsState(
                        targetValue = if (selected) 20.dp else 28.dp,
                        animationSpec = if (reduce) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "dj-preset-corner",
                    )
                    val iconBadgeShape = rememberExpressiveMorphShape(
                        from = spec.polygon,
                        to = spec.selectedPolygon,
                        morphed = selected,
                        reduceMotion = reduce,
                        label = "dj-preset-badge-$index",
                    )
                    val restBg = when (index % 3) {
                        0 -> scheme.secondaryContainer
                        1 -> scheme.surfaceContainerHighest
                        else -> scheme.primaryContainer
                    }
                    val restFg = when (index % 3) {
                        0 -> scheme.onSecondaryContainer
                        1 -> scheme.onSurface
                        else -> scheme.onPrimaryContainer
                    }
                    val bg by animateColorAsState(
                        targetValue = if (selected) scheme.primary else restBg,
                        label = "dj-preset-bg",
                    )
                    val fg by animateColorAsState(
                        targetValue = if (selected) scheme.onPrimary else restFg,
                        label = "dj-preset-fg",
                    )

                    Surface(
                        onClick = { onSubmitPrompt(spec.label) },
                        shape = RoundedCornerShape(blockCorner),
                        color = bg,
                        interactionSource = chipInteraction,
                        modifier = Modifier
                            .width(146.dp)
                            .height(114.dp)
                            .expressivePress(chipInteraction),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(iconBadgeShape)
                                    .background(fg.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    spec.icon,
                                    contentDescription = null,
                                    tint = fg,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Text(
                                text = spec.label,
                                color = fg,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = 16.sp,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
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
                // 3. Playful Expressive DJ Set Hero Deck with sculpted overlapping artwork fan.
                item(key = "aidj:hero") {
                    val playInteraction = remember { MutableInteractionSource() }
                    val shuffleInteraction = remember { MutableInteractionSource() }
                    val remixInteraction = remember { MutableInteractionSource() }
                    val saveInteraction = remember { MutableInteractionSource() }
                    val candidateList = remember(result) { result.tracks.map { it.candidate } }
                    val canSaveLocal = remember(candidateList) {
                        candidateList.any { it.localTrack != null || it.spotifyTrackId.isNotBlank() }
                    }
                    val artCovers = remember(candidateList) {
                        candidateList.map { it.coverUri }.filter { it.isNotBlank() }.distinct().take(3)
                    }

                    Surface(
                        shape = RoundedCornerShape(36.dp),
                        color = scheme.primaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Immersive.Gutter, vertical = 10.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = result.title,
                                        style = MaterialTheme.typography.headlineMedium.copy(
                                            fontWeight = FontWeight.Black,
                                            fontSize = 27.sp,
                                            lineHeight = 31.sp,
                                            letterSpacing = (-0.5).sp,
                                        ),
                                        color = scheme.onPrimaryContainer,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = result.djNote,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = scheme.onPrimaryContainer.copy(alpha = 0.85f),
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (artCovers.isNotEmpty()) {
                                    ExpressiveMiniArtCluster(
                                        covers = artCovers,
                                        cutoutColor = scheme.primaryContainer,
                                    )
                                }
                            }

                            if (result.intent.cueLabels.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    result.intent.cueLabels.forEachIndexed { idx, cue ->
                                        val cueBg = if (idx % 2 == 0) {
                                            scheme.surfaceContainerLowest.copy(alpha = 0.72f)
                                        } else {
                                            scheme.tertiaryContainer
                                        }
                                        val cueFg = if (idx % 2 == 0) {
                                            scheme.onSurface
                                        } else {
                                            scheme.onTertiaryContainer
                                        }
                                        Surface(
                                            shape = if (idx % 2 == 0) CircleShape else RoundedCornerShape(12.dp),
                                            color = cueBg,
                                        ) {
                                            Text(
                                                text = cue,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = cueFg,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            if (result.intent.conflicts.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = scheme.surfaceContainerLowest.copy(alpha = 0.85f),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.ai_dj_clarify_title),
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = scheme.onSurface,
                                        )
                                        result.intent.conflicts.forEach { conflict ->
                                            Text(
                                                text = conflict.summary,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                conflict.options.forEach { option ->
                                                    Surface(
                                                        onClick = { onSubmitPrompt(option.suggestedPrompt) },
                                                        shape = CircleShape,
                                                        color = scheme.secondaryContainer,
                                                    ) {
                                                        Text(
                                                            text = option.label,
                                                            style = MaterialTheme.typography.labelMedium,
                                                            fontWeight = FontWeight.Bold,
                                                            color = scheme.onSecondaryContainer,
                                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (result.constraintNotices.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = scheme.onPrimaryContainer.copy(alpha = 0.08f),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.ai_dj_constraint_title),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = scheme.onPrimaryContainer,
                                        )
                                        result.constraintNotices.forEach { notice ->
                                            Text(
                                                text = notice,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = scheme.onPrimaryContainer.copy(alpha = 0.9f),
                                            )
                                        }
                                    }
                                }
                            }

                            // PixelPlayer-inspired Expressive transport bar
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
                                        .height(54.dp)
                                        .expressivePress(playInteraction),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        stringResource(R.string.ai_dj_play_set),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                    )
                                }
                                FilledTonalIconButton(
                                    onClick = { onPlay(result.title, candidateList, 0, true) },
                                    shape = RoundedCornerShape(18.dp),
                                    interactionSource = shuffleInteraction,
                                    modifier = Modifier.size(54.dp).expressivePress(shuffleInteraction),
                                ) {
                                    Icon(Icons.Rounded.Shuffle, contentDescription = stringResource(R.string.ai_dj_shuffle_set))
                                }
                                FilledTonalIconButton(
                                    onClick = onRemix,
                                    shape = RoundedCornerShape(18.dp),
                                    interactionSource = remixInteraction,
                                    modifier = Modifier.size(54.dp).expressivePress(remixInteraction),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.ai_dj_remix_set))
                                }
                                if (canSaveLocal) {
                                    FilledTonalIconButton(
                                        onClick = { onSaveLocal(result.title, candidateList) },
                                        shape = RoundedCornerShape(18.dp),
                                        interactionSource = saveInteraction,
                                        modifier = Modifier.size(54.dp).expressivePress(saveInteraction),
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
                    val isCurrent = currentUri.isNotBlank() && (currentUri == song.url || currentUri == c.key ||
                        c.mediaStoreId?.let { currentUri == "local:$it" } == true ||
                        c.localTrack?.let { currentUri == "local:${it.id}" } == true)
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExpressiveMiniArtCluster(
    covers: List<String>,
    cutoutColor: androidx.compose.ui.graphics.Color,
) {
    val cookie = MaterialShapes.Cookie6Sided.toShape()
    val clover = MaterialShapes.Clover4Leaf.toShape()
    Box(
        modifier = Modifier.size(92.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (covers.size >= 2) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(48.dp)
                    .rotate(10f)
                    .clip(clover)
                    .border(2.5.dp, cutoutColor, clover),
            ) {
                ImmersiveCover(covers[1], Modifier.fillMaxSize(), shape = clover, border = false, placeholderIcon = Icons.Rounded.QueueMusic)
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .size(64.dp)
                .rotate(-5f)
                .clip(cookie)
                .border(3.dp, cutoutColor, cookie),
        ) {
            ImmersiveCover(covers[0], Modifier.fillMaxSize(), shape = cookie, border = false, placeholderIcon = Icons.Rounded.QueueMusic)
        }
        if (covers.size >= 3) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 2.dp, y = 2.dp)
                    .size(38.dp)
                    .clip(CircleShape)
                    .border(2.5.dp, cutoutColor, CircleShape),
            ) {
                ImmersiveCover(covers[2], Modifier.fillMaxSize(), shape = CircleShape, border = false, placeholderIcon = Icons.Rounded.QueueMusic)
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

internal fun djPlaybackPlan(
    title: String,
    tracks: List<DjCandidate>,
    index: Int,
    resolvedLocals: List<LocalTrack?> = tracks.map { it.localTrack },
    isGuest: Boolean = false,
): GeneratedPlaybackPlan = GeneratedPlaybackEngine.plan(
    mixTitle = title,
    tracks = tracks.map { it.toGeneratedItem() },
    selectedIndex = index,
    resolvedLocals = resolvedLocals,
    isGuest = isGuest,
)

private suspend fun playDjTracks(
    context: android.content.Context,
    title: String,
    tracks: List<DjCandidate>,
    index: Int,
    isGuest: Boolean,
): PlaybackStartResult = GeneratedPlaybackEngine.play(
    context = context,
    mixTitle = title,
    tracks = tracks.map { it.toGeneratedItem() },
    startIndex = index,
    shuffle = false,
    isGuest = isGuest,
)
