package com.music.spotui.data.ai

import android.content.Context
import com.music.spotui.data.GuestSession
import com.music.spotui.data.api.SpotifyPlaylistDraft
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Unified playback and playlist-saving helper for on-device mixes & Wrapped playlists.
 * Works across both Signed-In (Spotify / Downloads / Local files) and Guest (Local files / Extensions) modes.
 */
object LocalMixPlayback {

    internal data class SpotifyMixRequest(val songs: List<SongsModel>, val selected: SongsModel) {
        val contextUri: String get() = selected.url
        val order: List<String> get() = songs.map { it.url }
    }

    internal fun spotifyRequest(tracks: List<DailyMixTrack>, selectedIndex: Int): SpotifyMixRequest? {
        val picked = tracks.getOrNull(selectedIndex) ?: return null
        if (picked.spotifyTrackId.isBlank()) return null
        val songs = tracks.mapIndexedNotNull { index, track ->
            track.takeIf { it.spotifyTrackId.isNotBlank() }?.let { toSongsModel(it, index) }
        }
        return SpotifyMixRequest(songs, toSongsModel(picked, selectedIndex))
    }

    fun toSongsModel(track: DailyMixTrack, index: Int): SongsModel = SongsModel(
        id = track.key.hashCode().let { if (it == 0) index + 1 else it },
        title = track.title,
        album = track.album,
        singer = track.artist,
        coverUri = track.coverUri,
        url = if (track.spotifyTrackId.isNotBlank()) "spotify:track:${track.spotifyTrackId}" else track.key,
        spotifyTrackId = track.spotifyTrackId,
    )

    /**
     * Plays [tracks] starting at [startIndex] (or shuffled) using whichever engine can play the
     * selected track in the active mode. Returns `true` if playback started.
     */
    suspend fun play(
        context: Context,
        mixTitle: String,
        tracks: List<DailyMixTrack>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        isGuest: Boolean = GuestSession.active,
    ): Boolean {
        if (tracks.isEmpty()) return false
        val ordered = if (shuffle && tracks.size > 1) tracks.shuffled() else tracks
        val safeIndex = startIndex.coerceIn(ordered.indices)
        val picked = ordered[safeIndex]

        val localIndex = resolveLocalIndex(context)
        val resolved = withContext(Dispatchers.IO) { ordered.map { resolveLocalTrack(it, localIndex) } }
        val resolvedLocals = resolved.filterNotNull()
        val pickedLocal = resolved[safeIndex]

        if (isGuest) {
            val queue = buildGuestQueue(ordered, resolved) ?: return false
            withContext(Dispatchers.Main) {
                LocalPlayer.play(queue, safeIndex, shuffle = false, context = mixTitle)
            }
            return true
        }

        // 1. If the picked track is a local device file or offline download, LocalPlayer plays it in both modes.
        if (pickedLocal != null && pickedLocal.uri.scheme != ExtensionAudio.SCHEME) {
            val localIdx = resolved.take(safeIndex).count { it != null }
            withContext(Dispatchers.Main) {
                LocalPlayer.play(resolvedLocals, localIdx, shuffle = false, context = mixTitle)
            }
            return true
        }

        // 2. Signed-In mode with a Spotify track id: play via SongPlayer with queue context.
        if (!isGuest && picked.spotifyTrackId.isNotBlank()) {
            val request = spotifyRequest(ordered, safeIndex) ?: return false
            withContext(Dispatchers.Main) {
                // A generated mix is not a Spotify playlist. Supply a real track context and
                // the generated order explicitly so the bridge sends its in-memory page.
                SongPlayer.registerContextName(request.contextUri, mixTitle)
                SongPlayer.playSong(request.selected.url, context, contextUri = request.contextUri, order = request.order, songs = request.songs)
            }
            return true
        }

        // Do not silently play a different local track when the selected item is unavailable.
        return false
    }

    internal fun buildGuestQueue(
        tracks: List<DailyMixTrack>,
        resolved: List<LocalTrack?>,
        catalogueTrack: (DailyMixTrack, Int) -> LocalTrack = { track, index -> ExtensionAudio.localTrack(toSongsModel(track, index)) },
    ): List<LocalTrack>? {
        if (tracks.size != resolved.size) return null
        return tracks.mapIndexed { index, track ->
            resolved[index] ?: track.spotifyTrackId.takeIf { it.isNotBlank() }?.let {
                catalogueTrack(track, index)
            } ?: return null
        }.takeIf { it.isNotEmpty() }
    }

    data class SpotifySaveResult(val uri: String, val savedCount: Int, val omittedCount: Int)

    /**
     * Saves [tracks] as a local device playlist in a single durable atomic write off the main thread
     * (available in both Signed-In and Guest modes). Returns the committed playlist ID ONLY after
     * verified disk persistence succeeds, or null on failure (never returning a phantom ID).
     */
    suspend fun saveAsLocalPlaylist(context: Context, name: String, tracks: List<DailyMixTrack>): String? =
        saveAsLocalPlaylistResult(context, name, tracks).getOrNull()

    /**
     * Durable result-returning variant of [saveAsLocalPlaylist] so callers can inspect commit
     * success vs failure directly.
     */
    suspend fun saveAsLocalPlaylistResult(context: Context, name: String, tracks: List<DailyMixTrack>): Result<String> {
        val localIndex = resolveLocalIndex(context)
        val localTracks = tracks.mapIndexedNotNull { idx, t ->
            resolveLocalTrack(t, localIndex) ?: t.spotifyTrackId.takeIf { it.isNotBlank() }?.let {
                ExtensionAudio.localTrack(toSongsModel(t, idx))
            }
        }
        if (localTracks.isEmpty()) {
            return Result.failure(IllegalStateException("No saveable tracks in generated mix"))
        }
        LocalPlaylists.init(context)
        return LocalPlaylists.createWithItems(name, localTracks).map { it.id }
    }

    /** Saves [tracks] as a private Spotify playlist (Signed-In mode only), reporting omitted local/duplicate tracks. */
    suspend fun saveAsSpotifyPlaylistDetailed(name: String, tracks: List<DailyMixTrack>): SpotifySaveResult? {
        if (GuestSession.active) return null
        val ids = spotifyTrackIdsForSave(tracks)
        if (ids.isEmpty()) return null
        val uri = runCatching { SpotifyPlaylistDraft().save(name, ids, makePrivate = true) }.getOrNull() ?: return null
        return SpotifySaveResult(uri = uri, savedCount = ids.size, omittedCount = (tracks.size - ids.size).coerceAtLeast(0))
    }

    internal fun spotifyTrackIdsForSave(tracks: List<DailyMixTrack>): List<String> =
        tracks.map { it.spotifyTrackId }.filter { it.isNotBlank() }.distinct()

    /** Saves [tracks] as a private Spotify playlist (Signed-In mode only). Returns playlist URI or null. */
    suspend fun saveAsSpotifyPlaylist(name: String, tracks: List<DailyMixTrack>): String? =
        saveAsSpotifyPlaylistDetailed(name, tracks)?.uri

    private suspend fun resolveLocalIndex(context: Context): Map<Long, LocalTrack> = withContext(Dispatchers.IO) {
        val map = LinkedHashMap<Long, LocalTrack>()
        GuestListening.recent.value.forEach { map[it.id] = it }
        runCatching { OfflineStore.list().map(OfflineStore::toLocalTrack) }.getOrDefault(emptyList())
            .forEach { map[it.id] = it }
        if (LocalMusic.hasPermission(context)) {
            runCatching { LocalMusic.tracks(context) }.getOrDefault(emptyList())
                .forEach { map[it.id] = it }
        }
        map
    }

    private fun resolveLocalTrack(track: DailyMixTrack, localById: Map<Long, LocalTrack>): LocalTrack? {
        track.localTrack?.let { return it }
        if (track.key.startsWith("local:")) {
            val id = track.key.removePrefix("local:").toLongOrNull()
            if (id != null) localById[id]?.let { return it }
        }
        if (track.spotifyTrackId.isNotBlank()) {
            runCatching {
                OfflineStore.list().firstOrNull { it.trackId == track.spotifyTrackId }
                    ?.let { OfflineStore.toLocalTrack(it) }
            }.getOrNull()?.let { return it }
        }
        return null
    }
}
