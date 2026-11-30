package com.music.spotui.ui.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect

/**
 * The full player, shown over the pages instead of being one of them: pulled down, it uncovers
 * the page it was opened from, with the mini player and the tabs already in place.
 */
object PlayerSheet {
    val open = mutableStateOf(false)

    fun show() { open.value = true }
    fun close() {
        miniPullActive.value = false
        open.value = false
    }

    internal val miniPullActive = mutableStateOf(false)
    internal var miniPullDistance by mutableFloatStateOf(0f)

    internal fun pullFromMini(distance: Float) {
        miniPullDistance = distance.coerceAtLeast(0f)
        miniPullActive.value = true
    }

    internal fun releaseMiniPull(expand: Boolean) {
        if (expand) show()
        miniPullActive.value = false
    }

    /** The mini player's top edge in the window (px), where the player rises from and goes back to. */
    var miniTop by mutableFloatStateOf(0f)
    internal var miniBounds by mutableStateOf<Rect?>(null)
    var miniArtworkBounds by mutableStateOf<Rect?>(null)
}

/**
 * How far the player's content has come in while it opens (0 .. 1), read in draw lambdas: the
 * cover, the titles and the controls fade in once the sheet is under way, after its background.
 */
val LocalPlayerReveal = staticCompositionLocalOf<() -> Float> { { 1f } }
