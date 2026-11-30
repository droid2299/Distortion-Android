package com.music.spotui.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.preferences.LyricsKeepAwakePref
import com.music.spotui.di.Graph
import com.music.spotui.di.OutputLag
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.rememberFrameClock
import com.music.spotui.ui.viewmodel.LyricsViewModel

/** Playback position, re-read on every frame while playing (smooth word highlight). */
@Composable
private fun rememberPosition(running: Boolean): () -> Long {
    val frame = rememberFrameClock(running, fps = 30)
    return remember(frame) {
        // What is heard: Bluetooth plays it a little later than the player is.
        { frame.value; (SongPlayer.getCurrentPosition() - OutputLag.ms()).coerceAtLeast(0L) }
    }
}

private const val LINE_LEAD_MS = 150L

private fun activeIndexFor(lyrics: Lyrics, positionMs: Long): Int {
    if (!lyrics.synced) return -1
    var lo = 0
    var hi = lyrics.lines.size - 1
    var found = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lyrics.lines[mid].timeMs <= positionMs + LINE_LEAD_MS) { found = mid; lo = mid + 1 } else hi = mid - 1
    }
    return found
}

@Composable
internal fun rememberLyricsState(vm: LyricsViewModel, title: String, artist: String, hold: Boolean = false): LyricsViewModel.State {
    // currentTrackId is plain data, not Compose state: the playing item's uri re-runs the load on a skip.
    val playingUri = SongPlayer.nowPlaying.value.uri
    // The lyrics extensions changed (one installed, removed…): the song is read again from the new set.
    val sources by LyricsApi.sourcesTick.collectAsState()
    var seen by remember { mutableStateOf(sources) }
    LaunchedEffect(title, artist, playingUri, SongPlayer.currentTrackId, sources, hold) {
        // The first half of a mix: the words of the song going out stay, the new song's load after it.
        if (hold) return@LaunchedEffect
        val again = seen != sources
        seen = sources
        SongPlayer.currentLyricsTrack()?.let { vm.load(it, force = again) }
    }
    return vm.state.collectAsState().value
}

/**
 * The screen stays on while [active] (the lyrics shown and the song playing), unless turned off in
 * the settings ([LyricsKeepAwakePref]).
 */
@Composable
internal fun KeepScreenOnForLyrics(active: Boolean) {
    val view = LocalView.current
    val on = active && LyricsKeepAwakePref.on
    DisposableEffect(view, on) {
        if (on) view.keepScreenOn = true
        onDispose { if (on) view.keepScreenOn = false }
    }
}

/**
 * The line being sung and the one after it, for the picture-in-picture window ([SongPip]): both
 * null while the song has no synced lyrics (or none were found).
 */
@Composable
internal fun rememberPipLyricLines(title: String, artist: String): Pair<String?, String?> {
    val state = rememberLyricsState(viewModel(), title, artist)
    val l = (state as? LyricsViewModel.State.Loaded)?.lyrics?.takeIf { it.synced } ?: return null to null
    val position = rememberPosition(Graph.currentSongState.playingState.value)
    val active by remember(l) { derivedStateOf { activeIndexFor(l, position()) } }
    val now = l.lines.getOrNull(active)?.text?.takeIf { it.isNotBlank() }
    val next = l.lines.drop(active + 1).firstOrNull { it.text.isNotBlank() }?.text
    return now to next
}
