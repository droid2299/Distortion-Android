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
    private var recordedCurrent = false

    private fun flushCurrent() {
        val s = song ?: return
        if (recordedCurrent) return
        if (playedMs < ListenHistory.MIN_PLAYED_MS && key.isBlank()) return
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
        if (playedMs >= ListenHistory.MIN_PLAYED_MS) {
            recordedCurrent = true
            playedMs = 0L
        }
    }

    /** Adds the time played since the last call; a new [nextKey], [isGuest], or an eligible pause flushes the listen. */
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
            if (!recordedCurrent) flushCurrent()
            key = nextKey
            song = nextSong
            source = nextSource
            playedMs = 0L
            wasGuest = isGuest
            recordedCurrent = false
        } else if (wasPlaying && !isPlaying && !recordedCurrent && playedMs >= ListenHistory.MIN_PLAYED_MS) {
            // Flush eligible listens on pause so the last song of a session is not lost if
            // Android terminates the process while paused; [recordedCurrent] prevents double-counting.
            flushCurrent()
        }
        tickAt = now
        wasPlaying = isPlaying
    }
}
