package com.music.spotui.ui.screens

import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.episodeRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.showRoute

/** Where a card of a browse category opens, by the kind its uri says. */
internal fun categoryEntryRoute(entry: LibraryEntry): String = when (entry.uri.substringBeforeLast(':')) {
    "spotify:show", "spotify:audiobook" -> showRoute(entry.spotifyId, entry.name)
    "spotify:episode", "spotify:chapter" -> episodeRoute(entry.spotifyId, entry.name)
    else -> if (entry.isPlaylist) playlistRoute(entry.spotifyId, entry.name) else albumRoute(entry.name, entry.subtitle, entry.spotifyId)
}
