package com.music.spotui.ui.immersive.sheets

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.ai.SleepTimerPref
import com.music.spotui.data.ai.SleepWindDownEngine
import com.music.spotui.data.ai.WindDownTrack
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SleepTimerController
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.ui.immersive.components.expressivePress
import com.music.spotui.ui.look.rememberReduceMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Material 3 Expressive Smart Sleep Timer & Acoustic Wind-Down sheet.
 * Works identically in Signed-In and Guest modes.
 */
@Composable
fun ImmersiveSleepTimerSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val endsAt = SongPlayer.sleepEndsAt.value
    var nowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var startingWindDown by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { SleepTimerPref.init(context) }
    LaunchedEffect(endsAt) {
        while (endsAt != null && endsAt > 0L) {
            nowMs = SystemClock.elapsedRealtime()
            delay(1_000L)
        }
    }

    val remainingMs = endsAt?.takeIf { it > 0L }?.let { (it - nowMs).coerceAtLeast(0L) }
    val endOfTrack = endsAt == SleepTimerController.END_OF_TRACK

    ImmersiveSheet(onDismiss = onDismiss) {
        ImmersiveSleepTimerContent(
            remainingMs = remainingMs,
            endOfTrack = endOfTrack,
            shakeToExtend = SleepTimerPref.shakeToExtend,
            startingWindDown = startingWindDown,
            onSelectMinutes = { minutes ->
                SongPlayer.setSleepTimer(minutes)
                onDismiss()
            },
            onExtend = { extra -> SongPlayer.extendSleepTimer(extra) },
            onTurnOff = {
                SongPlayer.setSleepTimer(null)
                onDismiss()
            },
            onToggleShake = { enabled -> SleepTimerPref.setShakeToExtend(context, enabled) },
            onStartWindDown = { minutes ->
                startingWindDown = true
                scope.launch {
                    val isGuest = GuestSession.active
                    val candidates = withContext(Dispatchers.IO) {
                        SleepWindDownEngine.loadCandidates(context, isGuest)
                    }
                    val queue = SleepWindDownEngine.buildWindDownQueue(candidates, targetMinutes = minutes)
                    val started = playWindDownQueue(
                        context = context,
                        title = context.getString(R.string.sleep_winddown_mix_title),
                        tracks = queue,
                        isGuest = isGuest,
                    )
                    startingWindDown = false
                    if (started) {
                        SongPlayer.setSleepTimer(minutes)
                        onDismiss()
                    } else {
                        Toast.makeText(context, R.string.sleep_winddown_empty, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ImmersiveSleepTimerContent(
    remainingMs: Long?,
    endOfTrack: Boolean,
    shakeToExtend: Boolean,
    startingWindDown: Boolean,
    onSelectMinutes: (Int) -> Unit,
    onExtend: (Int) -> Unit,
    onTurnOff: () -> Unit,
    onToggleShake: (Boolean) -> Unit,
    onStartWindDown: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reduce = rememberReduceMotion()
    var pickedMinutes by remember { mutableStateOf(30) }
    val active = remainingMs != null || endOfTrack

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = scheme.primary)
            Text(
                text = stringResource(R.string.context_menu_sleep_timer),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                color = scheme.onSurface,
            )
        }

        if (active) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = scheme.primaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (endOfTrack) {
                            stringResource(R.string.context_menu_sleep_timer_end_of_track)
                        } else {
                            formatCountdown(remainingMs ?: 0L)
                        },
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 30.sp,
                        ),
                        color = scheme.onPrimaryContainer,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!endOfTrack) {
                            FilledTonalButton(onClick = { onExtend(5) }, shape = CircleShape) {
                                Text(stringResource(R.string.sleep_extend_5m), fontWeight = FontWeight.Bold)
                            }
                            FilledTonalButton(onClick = { onExtend(10) }, shape = CircleShape) {
                                Text(stringResource(R.string.sleep_extend_10m), fontWeight = FontWeight.Bold)
                            }
                        }
                        FilledTonalButton(onClick = onTurnOff, shape = CircleShape) {
                            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.context_menu_sleep_timer_turn_off))
                        }
                    }
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val presets = listOf(10, 15, 30, 45, 60)
            presets.forEach { mins ->
                val selected = pickedMinutes == mins
                val corner by animateDpAsState(
                    targetValue = if (selected) 14.dp else 22.dp,
                    animationSpec = if (reduce) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                    label = "sleep-pill-corner",
                )
                val bg by animateColorAsState(
                    targetValue = if (selected) scheme.primaryContainer else scheme.surfaceContainerHigh,
                    label = "sleep-pill-bg",
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                    label = "sleep-pill-fg",
                )
                val interaction = remember { MutableInteractionSource() }
                Surface(
                    onClick = {
                        pickedMinutes = mins
                        onSelectMinutes(mins)
                    },
                    shape = RoundedCornerShape(corner),
                    color = bg,
                    interactionSource = interaction,
                    modifier = Modifier.expressivePress(interaction),
                ) {
                    Text(
                        text = if (mins == 60) {
                            stringResource(R.string.mute_chat_duration_one_hour)
                        } else {
                            stringResource(R.string.sleep_minutes, mins)
                        },
                        color = fg,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                    )
                }
            }
            val eotInteraction = remember { MutableInteractionSource() }
            Surface(
                onClick = { onSelectMinutes(0) },
                shape = CircleShape,
                color = scheme.surfaceContainerHigh,
                interactionSource = eotInteraction,
                modifier = Modifier.expressivePress(eotInteraction),
            ) {
                Text(
                    text = stringResource(R.string.context_menu_sleep_timer_end_of_track),
                    color = scheme.onSurface,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                )
            }
        }

        val windDownInteraction = remember { MutableInteractionSource() }
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = scheme.secondaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Rounded.NightsStay,
                        contentDescription = null,
                        tint = scheme.onSecondaryContainer,
                    )
                    Text(
                        text = stringResource(R.string.sleep_winddown_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSecondaryContainer,
                    )
                }
                Text(
                    text = stringResource(R.string.sleep_winddown_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSecondaryContainer.copy(alpha = 0.85f),
                )
                Button(
                    onClick = { onStartWindDown(pickedMinutes) },
                    enabled = !startingWindDown,
                    shape = CircleShape,
                    interactionSource = windDownInteraction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .expressivePress(windDownInteraction),
                ) {
                    Text(
                        text = stringResource(R.string.sleep_winddown_cta, pickedMinutes),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = scheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.Vibration, contentDescription = null, tint = scheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sleep_shake_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.sleep_shake_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Switch(checked = shakeToExtend, onCheckedChange = onToggleShake)
            }
        }

        Spacer(Modifier.height(10.dp))
    }
}

internal fun formatCountdown(remainingMs: Long): String {
    val totalSec = (remainingMs / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}

private fun windDownTrackToSong(track: WindDownTrack, index: Int): SongsModel = SongsModel(
    id = track.key.hashCode().let { if (it == 0) index + 1 else it },
    title = track.title,
    album = track.album,
    singer = track.artist,
    coverUri = track.coverUri,
    url = if (track.spotifyTrackId.isNotBlank()) "spotify:track:${track.spotifyTrackId}" else track.key,
    spotifyTrackId = track.spotifyTrackId,
)

private suspend fun playWindDownQueue(
    context: android.content.Context,
    title: String,
    tracks: List<WindDownTrack>,
    isGuest: Boolean,
): Boolean {
    if (tracks.isEmpty()) return false
    val first = tracks.first()
    val localPlayable = tracks.mapNotNull { it.localTrack }.filter { it.uri.scheme != ExtensionAudio.SCHEME }
    if (first.localTrack != null && first.localTrack.uri.scheme != ExtensionAudio.SCHEME) {
        val idx = localPlayable.indexOfFirst { it.id == first.localTrack.id }.coerceAtLeast(0)
        withContext(Dispatchers.Main) { LocalPlayer.play(localPlayable, idx, context = title) }
        return true
    }
    if (!isGuest && first.spotifyTrackId.isNotBlank()) {
        val songs = tracks.mapIndexedNotNull { i, t ->
            t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { windDownTrackToSong(t, i) }
        }
        val start = songs.firstOrNull() ?: return false
        val uris = songs.map { it.url }
        withContext(Dispatchers.Main) {
            SongPlayer.registerContext(uris, "distortion:sleep-winddown")
            SongPlayer.playSong(start.url, context, order = uris, songs = songs)
        }
        return true
    }
    if (first.spotifyTrackId.isNotBlank()) {
        val songs = tracks.mapIndexedNotNull { i, t ->
            t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { windDownTrackToSong(t, i) }
        }
        val start = songs.firstOrNull() ?: return false
        return ExtensionAudio.playList(songs, start, title, false)
    }
    if (localPlayable.isNotEmpty()) {
        withContext(Dispatchers.Main) { LocalPlayer.play(localPlayable, 0, context = title) }
        return true
    }
    return false
}
