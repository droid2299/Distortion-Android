package com.music.spotui.data.local

import android.content.Context
import com.music.spotui.data.writeTextSafely
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Every listen on this phone, whatever the source (Spotify, downloads, local files), for the
 * in-app recap. Stays on the phone; nothing is reported to Spotify or anyone else.
 * A listen counts after 30 s, like most services.
 *
 * Files are bounded to [MAX_ENTRIES] entries and [MAX_BYTES] bytes via atomic compaction so
 * long-lived installs never suffer unbounded JSONL growth or OOMs on load.
 */
object ListenHistory {
    enum class Source { SPOTIFY, DOWNLOAD, LOCAL }

    data class Listen(
        val atMs: Long,
        val key: String,
        val title: String,
        val artist: String,
        val album: String,
        val cover: String,
        val playedMs: Long,
        val source: Source,
        /** Each credited artist on its own, for the top artists; just the line's first one for older listens. */
        val artists: List<String> = listOf(artist.substringBefore(",").trim()),
        val spotifyTrackId: String = "",
    )

    /**
     * The artists of a song credited as [line] ("A, B") with [ids] artist ids: split only when the
     * names and the ids agree in number, so a name with a comma in it ("Tyler, The Creator", one id)
     * stays whole.
     */
    fun artistsOf(line: String, ids: List<String>): List<String> {
        val names = line.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
        return if (ids.size > 1 && names.size == ids.size) names else listOf(line.trim()).filter { it.isNotEmpty() }
    }

    const val MIN_PLAYED_MS = 30_000L
    const val MAX_ENTRIES = 10_000
    const val MAX_BYTES = 2L * 1024L * 1024L

    private var file: File? = null
    private var guestFile: File? = null
    private val lock = Any()
    private val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val revision: kotlinx.coroutines.flow.StateFlow<Long> = changes
    private fun changed() { changes.value += 1 }

    fun init(context: Context) = synchronized(lock) {
        file = File(context.filesDir, "listen_history.jsonl")
        guestFile = File(context.filesDir, "guest_listen_history.jsonl")
        loaded = null
        loadedGuest = null
    }

    internal fun serialize(listen: Listen): String = JSONObject()
        .put("at", listen.atMs).put("key", listen.key).put("title", listen.title).put("artist", listen.artist)
        .put("album", listen.album).put("cover", listen.cover).put("ms", listen.playedMs).put("src", listen.source.name)
        .put("artists", JSONArray(listen.artists)).put("trackId", listen.spotifyTrackId)
        .toString()

    internal fun parseLine(line: String): Listen? = runCatching {
        val o = JSONObject(line)
        val artist = o.optString("artist")
        val artists = o.optJSONArray("artists")?.let { a -> List(a.length()) { a.getString(it) } }?.filter { it.isNotBlank() }
        Listen(
            o.getLong("at"), o.getString("key"), o.getString("title"), artist, o.optString("album"),
            o.optString("cover"), o.getLong("ms"), Source.valueOf(o.optString("src", "SPOTIFY")),
            artists?.ifEmpty { null } ?: listOf(artist.substringBefore(",").trim()), o.optString("trackId")
        )
    }.getOrNull()

    fun record(listen: Listen, guest: Boolean = false) {
        if (listen.playedMs < MIN_PLAYED_MS || listen.title.isBlank()) return
        val f = (if (guest) guestFile else file) ?: return
        val line = serialize(listen)
        synchronized(lock) {
            val appended = runCatching { f.appendText(line + "\n") }
            if (appended.isFailure) {
                app.myspoti.host.android.Logbook.log("listen history not saved: ${appended.exceptionOrNull()?.message}")
                return
            }
            changed()
            if (guest) loadedGuest?.let { loadedGuest = it + listen }
            else loaded?.let { loaded = it + listen }
            val currentSize = if (guest) loadedGuest?.size ?: 0 else loaded?.size ?: 0
            val needsCompact = f.length() > MAX_BYTES || currentSize > MAX_ENTRIES
            if (needsCompact) {
                val kept = compactFileLocked(f, MAX_ENTRIES, MAX_BYTES)
                if (kept != null) {
                    if (guest) loadedGuest = kept else loaded = kept
                }
            }
        }
    }

    /**
     * Atomically trims [target] to keep the newest valid listens fitting within both [maxEntries]
     * and [maxBytes]. Returns the retained listens if compaction ran, or null if no rewrite was needed.
     */
    internal fun compactIfNeeded(
        target: File,
        maxEntries: Int = MAX_ENTRIES,
        maxBytes: Long = MAX_BYTES,
    ): List<Listen>? = synchronized(lock) {
        compactFileLocked(target, maxEntries, maxBytes)
    }

    private fun compactFileLocked(target: File, maxEntries: Int, maxBytes: Long): List<Listen>? {
        if (!target.isFile) return null
        val rawLines = runCatching { target.readLines() }.getOrNull() ?: return null
        if (rawLines.size <= maxEntries && target.length() <= maxBytes) return null
        val keptPairs = ArrayList<Pair<Listen, String>>(minOf(rawLines.size, maxEntries))
        var bytes = 0L
        for (i in rawLines.lastIndex downTo 0) {
            if (keptPairs.size >= maxEntries) break
            val line = rawLines[i]
            val parsed = parseLine(line) ?: continue
            val lineBytes = line.toByteArray(Charsets.UTF_8).size + 1L
            if (keptPairs.isNotEmpty() && bytes + lineBytes > maxBytes) break
            keptPairs.add(parsed to line)
            bytes += lineBytes
        }
        keptPairs.reverse()
        val payload = if (keptPairs.isEmpty()) "" else keptPairs.joinToString("\n", postfix = "\n") { it.second }
        runCatching { writeTextSafely(target, payload, sync = false) }
        return keptPairs.map { it.first }
    }

    /** The history as last read, kept while the file only grows by [record]: not read again for every screen. */
    private var loaded: List<Listen>? = null
    private var loadedGuest: List<Listen>? = null

    fun all(): List<Listen> = synchronized(lock) {
        loaded?.let { return it }
        val f = file?.takeIf { it.exists() } ?: return emptyList()
        val compacted = compactFileLocked(f, MAX_ENTRIES, MAX_BYTES)
        val list = compacted ?: read(f)
        loaded = list
        list
    }

    /** Guest analytics are separate from account history and are never claimed by Spotify. */
    fun allGuest(): List<Listen> = synchronized(lock) {
        loadedGuest?.let { return it }
        val f = guestFile?.takeIf { it.exists() } ?: return emptyList()
        val compacted = compactFileLocked(f, MAX_ENTRIES, MAX_BYTES)
        val list = compacted ?: read(f)
        loadedGuest = list
        list
    }

    private fun read(f: File): List<Listen> = f.readLines().mapNotNull(::parseLine)

    fun clear() = synchronized(lock) { loaded = null; file?.delete(); owner()?.delete(); changed() }

    /**
     * Imports [incoming] listens into either the account history (`guest = false`) or guest
     * history (`guest = true`). When [replace] is false, merges and deduplicates by `(atMs, key)`
     * while preserving chronological order and bounding file size to [MAX_ENTRIES]/[MAX_BYTES].
     * Returns the number of entries in the resulting store.
     */
    fun importListens(incoming: List<Listen>, guest: Boolean, replace: Boolean): Int = synchronized(lock) {
        val target = (if (guest) guestFile else file) ?: return@synchronized 0
        val valid = incoming.filter { it.playedMs >= MIN_PLAYED_MS && it.title.isNotBlank() }
        val base = if (replace) emptyList() else {
            if (target.isFile) read(target) else emptyList()
        }
        val combined = (base + valid)
            .distinctBy { "${it.atMs}|${it.key}" }
            .sortedBy { it.atMs }
            .takeLast(MAX_ENTRIES)
        val payload = if (combined.isEmpty()) "" else combined.joinToString("\n", postfix = "\n", transform = ::serialize)
        writeTextSafely(target, payload, sync = false)
        val kept = compactFileLocked(target, MAX_ENTRIES, MAX_BYTES) ?: combined
        if (guest) loadedGuest = kept else loaded = kept
        changed()
        kept.size
    }

    /*
     * The history belongs to the account it was heard on, as the downloads do (OfflineAccounts): on an
     * account switch it is put aside under that account's key (`listen-history/<key>.jsonl`) and the
     * next account's comes back. A history from before has no owner and goes to the first account read.
     */
    private fun owner(): File? = file?.let { File(it.parentFile, "listen_history.owner") }
    private fun parked(key: String): File? = file?.let { File(it.parentFile, "listen-history/$key.jsonl") }
    private fun ownerKey(): String? = owner()?.takeIf { it.isFile }?.let { runCatching { it.readText().trim() }.getOrNull() }?.ifBlank { null }

    /** Current signed-in owner key stamped on account history, or null if unclaimed. */
    internal fun currentOwnerKey(): String? = synchronized(lock) { ownerKey() }

    /** [from] is put after what [to] already holds (a copy left by an earlier move that went wrong), then removed. */
    private fun moveInto(from: File, to: File) {
        to.parentFile?.mkdirs()
        if (!to.exists() && from.renameTo(to)) return
        to.appendText(from.readText())
        if (!from.delete() && from.exists()) throw java.io.IOException("Could not remove original history file after copy")
        compactFileLocked(to, MAX_ENTRIES, MAX_BYTES)
    }

    /** Leaving the account [key] (its stamp wins): its history goes aside, the next account starts with none. */
    fun park(key: String?) = synchronized(lock) {
        val f = file ?: return@synchronized
        val owner = ownerKey() ?: key ?: "unclaimed-${System.currentTimeMillis()}"
        val parkedOk = if (!f.exists()) true else runCatching {
            moveInto(f, parked(owner)!!)
            !f.exists()
        }.onFailure {
            app.myspoti.host.android.Logbook.log("listen history park failed: ${it.message}")
        }.getOrDefault(false)
        // Only drop the owner stamp once the file is actually parked; otherwise keep it so the
        // next account cannot claim the remaining file as unowned history.
        if (parkedOk) {
            owner()?.delete()
        } else if (ownerKey() == null && key != null) {
            runCatching { owner()?.writeText(owner) }
        }
        loaded = null
        changed()
    }

    /** The account [key] is signed in: its own history is the one shown; one with no owner yet becomes its own. */
    fun claim(key: String) = synchronized(lock) {
        val f = file ?: return@synchronized
        val owner = ownerKey()
        if (owner == key) return@synchronized
        runCatching {
            if (owner != null && f.exists()) moveInto(f, parked(owner)!!)
            parked(key)?.takeIf { it.exists() }?.let { moveInto(it, f) }
            owner()?.writeText(key)
        }
        loaded = null
        changed()
    }

    /** The account [key] is removed from the phone: its history put aside goes with it. */
    fun forget(key: String) = synchronized(lock) { parked(key)?.delete(); Unit }

    data class Ranked(val name: String, val subtitle: String, val cover: String, val count: Int, val minutes: Long)

    data class Recap(
        val listens: Int,
        val minutes: Long,
        val bySource: Map<Source, Long>,
        val topTracks: List<Ranked>,
        val topArtists: List<Ranked>,
        val topAlbums: List<Ranked>,
    )

    /** One calendar week of listening: its first day (local midnight, epoch ms) and the minutes played in it. */
    data class Week(val startMs: Long, val minutes: Long)

    /** Minutes per week over the last [weeks] calendar weeks, oldest first, the current week last. */
    fun weekly(weeks: Int = 8, nowMs: Long = System.currentTimeMillis()): List<Week> = weekly(all(), weeks, nowMs)

    /**
     * Groups [listens] by calendar week (weeks start on the locale's first day, in [zone]); the
     * current, unfinished week is last. Weeks without listens count 0.
     */
    fun weekly(
        listens: List<Listen>,
        weeks: Int,
        nowMs: Long,
        zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
        firstDayOfWeek: Int = java.util.Calendar.getInstance().firstDayOfWeek,
    ): List<Week> {
        val cal = java.util.Calendar.getInstance(zone).apply {
            this.firstDayOfWeek = firstDayOfWeek
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            while (get(java.util.Calendar.DAY_OF_WEEK) != firstDayOfWeek) add(java.util.Calendar.DAY_OF_MONTH, -1)
        }
        // Week starts, newest first; calendar arithmetic keeps daylight-saving weeks right.
        val starts = (0 until weeks).map { i ->
            if (i > 0) cal.add(java.util.Calendar.WEEK_OF_YEAR, -1)
            cal.timeInMillis
        }.reversed()
        val ends = starts.drop(1) + Long.MAX_VALUE
        return starts.indices.map { i ->
            val ms = listens.filter { it.atMs >= starts[i] && it.atMs < ends[i] && it.atMs <= nowMs }.sumOf { it.playedMs }
            Week(starts[i], ms / 60_000)
        }
    }

    /** Every credited artist of a listen counts it, not only the first one on the line. */
    internal fun rankArtists(list: List<Listen>): List<Ranked> = list
        .flatMap { l -> l.artists.filter { it.isNotBlank() }.map { it to l } }
        .groupBy({ it.first }, { it.second })
        .map { (name, l) -> Ranked(name, "", l.first().cover, l.size, l.sumOf { it.playedMs } / 60_000) }
        .sortedWith(compareByDescending<Ranked> { it.count }.thenByDescending { it.minutes })
        .take(10)

    /** Totals and top lists for listens since [sinceMs]. */
    fun recap(sinceMs: Long): Recap = recap(all().filter { it.atMs >= sinceMs })

    internal fun recap(list: List<Listen>): Recap {
        fun rank(group: (Listen) -> String, subtitle: (Listen) -> String) = list.groupBy(group)
            .filterKeys { it.isNotBlank() }
            .map { (name, l) -> Ranked(name, subtitle(l.first()), l.first().cover, l.size, l.sumOf { it.playedMs } / 60_000) }
            .sortedWith(compareByDescending<Ranked> { it.count }.thenByDescending { it.minutes })
            .take(10)
        return Recap(
            listens = list.size,
            minutes = list.sumOf { it.playedMs } / 60_000,
            bySource = list.groupBy { it.source }.mapValues { (_, l) -> l.sumOf { it.playedMs } / 60_000 },
            topTracks = rank({ it.title + "\u0000" + it.artist }, { it.artist }).map { it.copy(name = it.name.substringBefore('\u0000')) },
            topArtists = rankArtists(list),
            topAlbums = rank({ it.album }, { it.artist }),
        )
    }
}
