package com.music.spotui.data.preferences

/*
 * The app renders exclusively in the Immersive Material You look.
 * Legacy preference values (including "CLASSIC") map to [Look.IMMERSIVE].
 */

import android.content.Context

/** The active UI look. Classic has been retired; only [IMMERSIVE] remains. */
enum class Look {
    IMMERSIVE;

    companion object {
        fun of(@Suppress("UNUSED_PARAMETER") name: String?): Look = IMMERSIVE
    }
}

object LookPref {
    private const val PREF = "settings_prefs"
    private const val KEY = "look"

    /** Always [Look.IMMERSIVE]. */
    val look: Look = Look.IMMERSIVE

    fun set(c: Context, @Suppress("UNUSED_PARAMETER") value: Look) {
        prefs(c).edit().putString(KEY, Look.IMMERSIVE.name).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
}
