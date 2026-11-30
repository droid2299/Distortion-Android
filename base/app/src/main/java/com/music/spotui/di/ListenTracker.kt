package com.music.spotui.di

import android.os.SystemClock
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory

/**
 * Tracks continuous listening time for the current item and flushes a [ListenHistory.Listen]
 * whenever the active item or guest/account mode changes.
 */
internal class ListenTracker(
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
    private val onRecord: (ListenHistory.Listen, Boolean) -> Unit = { listen, guest ->
        ListenHistory.record(listen, guest = guest)
    },
) {
    private var key = ""
    private var song: SongsModel? = null
    private var source = ListenHistory.Source.SPOTIFY
    private var playedMs = 0L
    private var tickAt = 0L
    private var wasPlaying = false
    private var wasGuest = false

    /** Adds the time played since the last call; a new [nextKey] or [isGuest] closes the previous listen. */
    fun update(
        nextKey: String,
        nextSong: SongsModel?,
        nextSource: ListenHistory.Source,
        isPlaying: Boolean,
        isGuest: Boolean,
    ) {
        val now = elapsedRealtime()
        if (wasPlaying && tickAt > 0) playedMs += (now - tickAt).coerceAtLeast(0L)
        if (nextKey != key || isGuest != wasGuest) {
            song?.let { s ->
                onRecord(
                    ListenHistory.Listen(
                        atMs = currentTimeMillis(),
                        key = key,
                        title = s.title,
                        artist = s.singer,
                        album = s.album,
                        cover = s.coverUri,
                        playedMs = playedMs,
                        source = source,
                        artists = ListenHistory.artistsOf(s.singer, s.artistIds),
                        spotifyTrackId = s.spotifyTrackId,
                    ),
                    wasGuest,
                )
            }
            key = nextKey
            song = nextSong
            source = nextSource
            playedMs = 0L
            wasGuest = isGuest
        }
        tickAt = now
        wasPlaying = isPlaying
    }
}
