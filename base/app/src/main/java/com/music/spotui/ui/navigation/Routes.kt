package com.music.spotui.ui.navigation

import androidx.annotation.DrawableRes
import app.myspoti.engine.R

sealed class Routes(
    @DrawableRes val icon : Int = 0,
    val label : String,
    val route : String,
    /** Official label (per system language) for the bottom navigation, 0 = none. */
    @androidx.annotation.StringRes val labelRes: Int = 0,
) {
    object Home : Routes(icon = R.drawable.ic_tab_home, label = "Accueil", route = "home", labelRes = R.string.navigationbar_musicappitems_home_title)
    object Search : Routes(icon = R.drawable.ic_tab_search, label = "Rechercher", route = "search", labelRes = R.string.navigationbar_musicappitems_search_title)
    object Library : Routes(icon = R.drawable.ic_tab_library, label = "Bibliothèque", route = "library", labelRes = R.string.immersive_library_title)
    object Album : Routes(0, "Album", "album")
    object Player : Routes(0, "Player", "player")
    object Artist : Routes(0, "Artist", "artist")
    object ArtistReleases : Routes(0, "ArtistReleases", "artistreleases")
    object Playlist : Routes(0, "Playlist", "playlist")
    object Show : Routes(0, "Show", "show")
    object Episode : Routes(0, "Episode", "episode")
    object Queue : Routes(0, "Queue", "queue")
    object Liked : Routes(0, "Liked", "liked")
    object LocalFiles : Routes(0, "LocalFiles", "localfiles")
    /** Live Radio (radio/ module): search radio-browser.info, favorites, playback. */
    object LiveRadio : Routes(R.drawable.ic_tab_radio, "Radio", "liveradio", R.string.bottom_tab_radio)
    object Downloads : Routes(0, "Downloads", "downloads")
    object HiddenSongs : Routes(0, "HiddenSongs", "hiddensongs")
    object Equalizer : Routes(0, "Equalizer", "equalizer")
    object Folder : Routes(0, "Folder", "folder")
    object LocalPlaylist : Routes(0, "LocalPlaylist", "localplaylist")
    object Category : Routes(0, "Category", "category")
    object NewReleases : Routes(R.drawable.ic_tab_new, "New", "newreleases", R.string.bottom_tab_new)
    object Episodes : Routes(0, "Episodes", "episodes")
    object NewEpisodes : Routes(0, "NewEpisodes", "newepisodes")
    object MixBuilder : Routes(0, "Build a Mix", "mix-builder")
    object DailyMix : Routes(0, "Daily Mix", "daily-mix")
    object VibeFlow : Routes(0, "Vibe Flow", "vibe-flow")
    object Moods : Routes(0, "Moods", "moods")
    object AiDj : Routes(0, "AI DJ", "ai-dj")
    object OfflineFavorites : Routes(0, "Offline Favorites", "offline-favorites")
    object MonthlyRecap : Routes(0, "Monthly Recap", "monthly-recap")
    object Wrapped : Routes(0, "Wrapped", "wrapped")
    object TasteDna : Routes(0, "Taste DNA", "taste-dna")
    object Recap : Routes(0, "Recap", "recap")
    object Recent : Routes(0, "Recent", "recent")
    /** The "What's New" feed behind the bell on Home. */
    object WhatsNew : Routes(0, "WhatsNew", "whatsnew")
    object Friends : Routes(icon = R.drawable.ic_friends_big, label = "Amis", route = "friends", labelRes = R.string.friends_tab)
    object Settings : Routes(0, "Settings", "settings")
    object ListeningBackup : Routes(0, "Encrypted Backup", "listening-backup")
    object LibraryHygiene : Routes(0, "Library Hygiene", "library-hygiene")
    object AnonymousCounter : Routes(0, "Anonymous User Count", "anonymous-counter")
    object Extensions : Routes(0, "Extensions", "extensions")
    object Extension : Routes(0, "Extension", "extension")
    /** A repository's extension, before it is installed (by id). */
    object ExtensionEntry : Routes(0, "ExtensionEntry", "extension-store")
    object Profile : Routes(0, "Profile", "profile")
}

/** A Spotify user's profile, by user id (the part after spotify:user:). */
fun profileRoute(userId: String, name: String = ""): String =
    "${Routes.Profile.route}/${android.net.Uri.encode(userId)}?name=${android.net.Uri.encode(name)}"

/** Builds a Browse-category route carrying the search genre and a display title. */
fun categoryRoute(genre: String, title: String): String =
    "${Routes.Category.route}/${android.net.Uri.encode(genre)}?title=${android.net.Uri.encode(title)}"

/** An artist's liked songs, their own page (see Api.getLikedByArtistPage). */
const val LIKED_BY_ARTIST_ROUTE = "liked_by_artist"
fun likedByArtistRoute(artistId: String, artistName: String): String =
    "$LIKED_BY_ARTIST_ROUTE/${android.net.Uri.encode("$artistId|$artistName")}"

/** Builds a playlist route carrying the Spotify playlist id (and a display name). */
fun playlistRoute(id: String, name: String = ""): String =
    "${Routes.Playlist.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/** A Spotify library folder, by its full uri (and name for the header). */
fun folderRoute(uri: String, name: String): String =
    "${Routes.Folder.route}/${android.net.Uri.encode(uri)}?name=${android.net.Uri.encode(name)}"

/** A playlist kept on this phone (LocalPlaylists id). */
fun localPlaylistRoute(id: String): String = "${Routes.LocalPlaylist.route}/${android.net.Uri.encode(id)}"

/** An on-device generated Daylist or Daily Mix (DailyMixStore id). */
fun dailyMixRoute(id: String): String = "${Routes.DailyMix.route}/${android.net.Uri.encode(id)}"

/** Builds a podcast-show route carrying the Spotify show id (and a display name). */
fun showRoute(id: String, name: String = ""): String =
    "${Routes.Show.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/** A podcast episode (or a book chapter), by raw Spotify id. */
fun episodeRoute(id: String, name: String = ""): String =
    "${Routes.Episode.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/**
 * Builds an artist route. When the exact Spotify artist id is known it is
 * carried along so the artist page opens the exact artist instead of
 * re-resolving the name via a fuzzy search ("RAM" must not open "Rammstein").
 */
fun artistRoute(name: String, id: String = ""): String {
    val base = "${Routes.Artist.route}/${android.net.Uri.encode(name)}"
    return if (id.isBlank()) base
    else "$base?id=${android.net.Uri.encode(id)}"
}

/**
 * Builds an album route, optionally carrying the artist so same-named albums by
 * different artists resolve to the right one. The artist value is URL-encoded.
 */
fun albumRoute(name: String, artist: String = "", id: String = ""): String =
    "${Routes.Album.route}/${android.net.Uri.encode(name.ifBlank { "album" })}" +
        "?artist=${android.net.Uri.encode(artist)}&id=${android.net.Uri.encode(id)}"

/**
 * Opens a page from outside the page's own UI (a shared link): a second link to the page already
 * on top reuses it instead of stacking a duplicate.
 */
fun androidx.navigation.NavController.navigateSingleTop(route: String) =
    navigate(route) { launchSingleTop = true }
