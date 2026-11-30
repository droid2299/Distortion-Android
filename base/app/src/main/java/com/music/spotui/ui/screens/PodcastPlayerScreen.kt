package com.music.spotui.ui.screens

/** The show id carried by the played context ("spotify:show:<id>"), "" when there is none. */
internal fun episodeShowId(contextUri: String): String =
    contextUri.takeIf { it.startsWith("spotify:show:") }?.removePrefix("spotify:show:").orEmpty()
