package com.music.spotui.ui.screens

const val FOLLOW_LIST_ROUTE = "followlist"

/** Route to the followers (or following) list of a user id. */
fun followListRoute(userId: String, followers: Boolean): String =
    "$FOLLOW_LIST_ROUTE/${android.net.Uri.encode(userId)}/${if (followers) "followers" else "following"}"
