package com.music.spotui.data.local

import android.content.Context
import org.json.JSONArray

/** Search terms remain on this device and are separate from Spotify account history. */
class GuestSearchHistory(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("distortion_guest_search", Context.MODE_PRIVATE)

    fun read(): List<String> {
        if (BackupWriteFence.isScopeBlocked(guest = true)) return emptyList()
        return decode(preferences.getString(KEY, "[]").orEmpty())
    }

    fun add(query: String): List<String> = update(merge(read(), query))
    fun remove(query: String): List<String> = update(read().filterNot { it.equals(query, ignoreCase = true) })
    fun clear(): List<String> = update(emptyList())

    /** Captures exact raw preference payload (`null` when absent) for crash-safe restore journaling. */
    internal fun exportRawJson(): String? = preferences.getString(KEY, null)

    internal fun encodeForRestore(terms: List<String>): String {
        val normalized = terms.asSequence()
            .map { it.trim().take(MAX_TERM_LENGTH) }
            .filter { it.length >= MIN_TERM_LENGTH }
            .distinctBy { it.lowercase() }
            .take(LIMIT)
            .toList()
        return JSONArray(normalized).toString()
    }

    /** Atomically replaces all search terms with verified synchronous [SharedPreferences.Editor.commit]. */
    internal fun replaceAllCommitted(terms: List<String>, bypassFence: Boolean = false): Boolean {
        if (!bypassFence) {
            if (!BackupWriteFence.tryEnterEdit()) return false
        }
        return try {
            preferences.edit().putString(KEY, encodeForRestore(terms)).commit()
        } finally {
            if (!bypassFence) BackupWriteFence.exitEdit()
        }
    }

    /** Restores exact raw preference payload (`null` removes key) via verified [commit]. */
    internal fun restoreRawJsonCommitted(raw: String?): Boolean {
        val editor = preferences.edit()
        if (raw == null) editor.remove(KEY) else editor.putString(KEY, raw)
        return editor.commit()
    }

    private fun update(terms: List<String>): List<String> {
        if (!BackupWriteFence.tryEnterEdit()) return read()
        return try {
            val committed = preferences.edit().putString(KEY, JSONArray(terms).toString()).commit()
            if (committed) terms else read()
        } finally {
            BackupWriteFence.exitEdit()
        }
    }

    companion object {
        private const val KEY = "queries"
        internal const val LIMIT = 20
        internal const val MIN_TERM_LENGTH = 2
        internal const val MAX_TERM_LENGTH = 200
        internal fun merge(current: List<String>, query: String): List<String> {
            val value = query.trim().take(200)
            if (value.length < 2) return current
            return (listOf(value) + current.filterNot { it.equals(value, ignoreCase = true) }).take(LIMIT)
        }
        internal fun decode(raw: String): List<String> = runCatching {
            val array = JSONArray(raw)
            (0 until minOf(array.length(), LIMIT)).mapNotNull { i ->
                (array.opt(i) as? String)?.trim()?.takeIf { it.length in 2..200 }
            }.distinctBy { it.lowercase() }
        }.getOrDefault(emptyList())
    }
}
