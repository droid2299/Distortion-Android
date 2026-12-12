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
        if (isGuest) {
            val guestQueue = buildGuestQueue(ordered, localIndex) ?: return false
            withContext(Dispatchers.Main) {
                LocalPlayer.play(guestQueue, safeIndex, shuffle = false, context = mixTitle)
            }
            return true
        }
        val resolvedLocals = ordered.mapNotNull { resolveLocalTrack(it, localIndex) }
        val pickedLocal = resolveLocalTrack(picked, localIndex)

        // 1. If the picked track is a local device file or offline download, LocalPlayer plays it in both modes.
        if (pickedLocal != null && pickedLocal.uri.scheme != ExtensionAudio.SCHEME) {
            val localIdx = resolvedLocals.indexOfFirst { it.id == pickedLocal.id }.coerceAtLeast(0)
            withContext(Dispatchers.Main) {
                LocalPlayer.play(resolvedLocals, localIdx, shuffle = false, context = mixTitle)
            }
            return true
        }

        // 2. Signed-In mode with a Spotify track id: play via SongPlayer with queue context.
        if (!isGuest && picked.spotifyTrackId.isNotBlank()) {
            val spotifySongs = ordered.mapIndexedNotNull { idx, t ->
                t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { toSongsModel(t, idx) }
            }
            val startSong = spotifySongs.firstOrNull { it.spotifyTrackId == picked.spotifyTrackId } ?: return false
            val uris = spotifySongs.map { it.url }
            withContext(Dispatchers.Main) {
                SongPlayer.registerContext(uris, "distortion:mix:${mixTitle.hashCode()}")
                SongPlayer.playSong(startSong.url, context, order = uris, songs = spotifySongs)
            }
            return true
        }

        // 3. Guest mode with a Spotify catalogue track id: play through audio extensions.
        if (picked.spotifyTrackId.isNotBlank()) {
            val extSongs = ordered.mapIndexedNotNull { idx, t ->
                t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { toSongsModel(t, idx) }
            }
            val startSong = extSongs.firstOrNull { it.spotifyTrackId == picked.spotifyTrackId } ?: return false
            return ExtensionAudio.playList(extSongs, startSong, mixTitle, false)
        }

        // 4. Fallback: if any track in the mix is locally playable, start from it.
        if (resolvedLocals.isNotEmpty()) {
            withContext(Dispatchers.Main) {
                LocalPlayer.play(resolvedLocals, 0, shuffle = shuffle, context = mixTitle)
            }
            return true
        }
        return false
    }

    /** Keep device files and extension-backed catalogue items in their displayed order. */
    internal fun buildGuestQueue(
        tracks: List<DailyMixTrack>,
        localIndex: Map<Long, LocalTrack>,
        resolve: (DailyMixTrack, Map<Long, LocalTrack>) -> LocalTrack? = ::resolveLocalTrack,
        catalogueTrack: (DailyMixTrack, Int) -> LocalTrack = { track, index -> ExtensionAudio.localTrack(toSongsModel(track, index)) },
    ): List<LocalTrack>? {
        val result = tracks.mapIndexed { index, track ->
            resolve(track, localIndex) ?: track.spotifyTrackId.takeIf { it.isNotBlank() }?.let {
                catalogueTrack(track, index)
            } ?: return null
        }
        return result.takeIf { it.isNotEmpty() }
    }

    /** Saves [tracks] as a local device playlist (available in both Signed-In and Guest modes). */
    suspend fun saveAsLocalPlaylist(context: Context, name: String, tracks: List<DailyMixTrack>): String? {
        val localIndex = resolveLocalIndex(context)
        val localTracks = tracks.mapIndexedNotNull { idx, t ->
            resolveLocalTrack(t, localIndex) ?: t.spotifyTrackId.takeIf { it.isNotBlank() }?.let {
                ExtensionAudio.localTrack(toSongsModel(t, idx))
            }
        }
        if (localTracks.isEmpty()) return null
        return withContext(Dispatchers.Main) {
            val created = LocalPlaylists.create(name)
            localTracks.forEach { LocalPlaylists.add(created.id, it) }
            created.id
        }
    }

    /** Saves [tracks] as a private Spotify playlist (Signed-In mode only). Returns playlist URI or null. */
    suspend fun saveAsSpotifyPlaylist(name: String, tracks: List<DailyMixTrack>): String? {
        if (GuestSession.active) return null
        val ids = tracks.map { it.spotifyTrackId }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return null
        return runCatching { SpotifyPlaylistDraft().save(name, ids, makePrivate = true) }.getOrNull()
    }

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
