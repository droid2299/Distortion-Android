package com.music.spotui.ui.screens

import androidx.annotation.StringRes
import app.myspoti.engine.R

enum class SearchFilter(@StringRes val label: Int) {
    Top(R.string.assisted_curation_search_filter_top),
    Songs(R.string.assisted_curation_search_filter_songs),
    Artists(R.string.assisted_curation_search_filter_artists),
    Albums(R.string.assisted_curation_search_filter_albums),
    Playlists(R.string.assisted_curation_search_filter_playlists),
    Podcasts(R.string.assisted_curation_search_filter_podcasts),
    Profiles(R.string.search_filter_profiles),
}
