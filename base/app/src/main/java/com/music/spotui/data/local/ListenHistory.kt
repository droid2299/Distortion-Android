package com.music.spotui.data.local

import android.content.Context
import com.music.spotui.data.writeBytesSafely
import com.music.spotui.data.writeTextSafely
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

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

    enum class HistoryReadStatus {
        OK,
        READ_ERROR,
        CORRUPTED_LINES,
        TRUNCATED,
        UNVERIFIED_OWNERSHIP,
        RECOVERY_BLOCKED,
    }

    data class HistoryReadResult(
        val listens: List<Listen>,
        val status: HistoryReadStatus,
        val malformedLineCount: Int = 0,
        val truncated: Boolean = false,
        val compacted: Boolean = false,
        val playbackStarts: Map<String, Long> = emptyMap(),
    )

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
        /** Additive canonical media URI (e.g. content://media/... or file://...) for local/download listens. */
        val mediaUri: String = "",
        /** Additive MediaStore numeric _ID when known for a device audio file (never an occurrence hash). */
        val mediaStoreId: Long? = null,
        /** Additive stable occurrence ID so pause/resume checkpoints replace in-place with cumulative [playedMs]. */
        val occurrenceId: String = "",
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
    private const val MAX_PLAY_STARTS = 5_000
    private const val PLAY_STARTS_VERSION = 1

    private var file: File? = null
    private var guestFile: File? = null
    private val lock = Any()
    private val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val revision: kotlinx.coroutines.flow.StateFlow<Long> = changes
    private fun changed() { changes.value += 1 }

    /** Signed-in account key that last requested [claim], or null if unowned/guest/test. */
    private var expectedOwner: String? = null
    /** Non-null when [claim] failed and reads/writes must stay blocked until retried cleanly. */
    @Volatile private var claimFailedKey: String? = null
    /** Non-null when [park] failed to move the leaving account's history aside. */
    private var parkFailedOwner: String? = null
    /** True after [markSessionUnverified] (session lost) until the next verified [claim], [park], or [clear]. */
    private var sessionUnverified: Boolean = false

    /** Test hooks for deterministic fault injection (always reset on [init]). */
    internal var allowFastRenameForTest: Boolean = true
    internal var deleteFileForTest: (File) -> Boolean = { it.delete() }
    internal var readBytesForTest: ((File) -> ByteArray)? = null

    fun init(context: Context) = synchronized(lock) {
        val nextFile = File(context.filesDir, "listen_history.jsonl")
        val nextGuestFile = File(context.filesDir, "guest_listen_history.jsonl")
        val sameTarget = runCatching {
            file?.canonicalFile == nextFile.canonicalFile && guestFile?.canonicalFile == nextGuestFile.canonicalFile
        }.getOrDefault(false)
        if (sameTarget) return@synchronized
        file = nextFile
        guestFile = nextGuestFile
        loaded = null
        loadedGuest = null
        expectedOwner = null
        claimFailedKey = null
        parkFailedOwner = null
        sessionUnverified = false
        allowFastRenameForTest = true
        deleteFileForTest = { it.delete() }
        readBytesForTest = null
    }

    /**
     * Account history reads and writes are allowed only when no ownership transfer is failed/blocked,
     * the session has not been marked unverified by a session loss, and, if an account owner was
     * claimed, the on-disk owner stamp matches [expectedOwner].
     */
    private fun isAccountAccessAllowedLocked(): Boolean {
        if (claimFailedKey != null) return false
        if (parkFailedOwner != null) return false
        if (sessionUnverified) return false
        val expected = expectedOwner ?: return false
        return ownerKey() == expected
    }

    /** Marks the active account ownership unverified (e.g. on [SessionActions.sessionLost]) until the next [claim]. */
    fun markSessionUnverified() = synchronized(lock) {
        sessionUnverified = true
        loaded = null
        changed()
    }

    /** Returns the on-disk owner key only when account ownership is currently verified; null otherwise. */
    internal fun verifiedOwnerKey(): String? = synchronized(lock) {
        if (!isAccountAccessAllowedLocked()) null else ownerKey()
    }

    /** True when account history ownership is verified and not blocked by a failed transfer. */
    fun isOwnerVerified(): Boolean = synchronized(lock) { isAccountAccessAllowedLocked() }

    /** True when a prior [claim] failed and can be retried via [retryClaim] (lock-free for UI callers). */
    fun hasPendingClaimRetry(): Boolean = claimFailedKey != null

    internal fun serialize(listen: Listen): String = JSONObject()
        .put("at", listen.atMs).put("key", listen.key).put("title", listen.title).put("artist", listen.artist)
        .put("album", listen.album).put("cover", listen.cover).put("ms", listen.playedMs).put("src", listen.source.name)
        .put("artists", JSONArray(listen.artists)).put("trackId", listen.spotifyTrackId)
        .apply {
            if (listen.mediaUri.isNotBlank()) put("mediaUri", listen.mediaUri)
            listen.mediaStoreId?.takeIf { it >= 0L }?.let { put("mediaStoreId", it) }
            if (listen.occurrenceId.isNotBlank()) put("occ", listen.occurrenceId)
        }
        .toString()

    internal fun parseLine(line: String): Listen? = runCatching {
        val o = JSONObject(line)
        val artist = o.optString("artist")
        val artists = o.optJSONArray("artists")?.let { a -> List(a.length()) { a.getString(it) } }?.filter { it.isNotBlank() }
        val mediaUri = if (o.has("mediaUri") && !o.isNull("mediaUri")) o.optString("mediaUri") else ""
        val mediaStoreId = if (o.has("mediaStoreId") && !o.isNull("mediaStoreId")) {
            (o.opt("mediaStoreId") as? Number)?.toLong()?.takeIf { it >= 0L }
        } else {
            null
        }
        val occurrenceId = if (o.has("occ") && !o.isNull("occ")) o.optString("occ") else ""
        Listen(
            o.getLong("at"), o.getString("key"), o.getString("title"), artist, o.optString("album"),
            o.optString("cover"), o.getLong("ms"), Source.valueOf(o.optString("src", "SPOTIFY")),
            artists?.ifEmpty { null } ?: listOf(artist.substringBefore(",").trim()), o.optString("trackId"),
            mediaUri = mediaUri,
            mediaStoreId = mediaStoreId,
            occurrenceId = occurrenceId,
        )
    }.getOrNull()

    /**
     * Strictly parses and validates a single JSONL listen record for backup import.
     * Throws [IllegalArgumentException] on malformed JSON, missing/invalid fields, unknown source enum,
     * or durations below [MIN_PLAYED_MS].
     */
    internal fun parseLineStrict(line: String): Listen {
        val o = try {
            JSONObject(line)
        } catch (e: Exception) {
            throw IllegalArgumentException("malformed JSON listen record", e)
        }
        val atNum = o.opt("at") as? Number ?: throw IllegalArgumentException("missing numeric 'at'")
        val atMs = atNum.toLong()
        if (atMs < 0L) throw IllegalArgumentException("negative 'at' timestamp")
        val key = (o.opt("key") as? String)?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("missing or blank 'key'")
        val title = (o.opt("title") as? String)?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("missing or blank 'title'")
        fun optStringStrict(field: String): String {
            if (!o.has(field) || o.isNull(field)) return ""
            return o.opt(field) as? String ?: throw IllegalArgumentException("non-string '$field'")
        }
        val artist = optStringStrict("artist")
        val album = optStringStrict("album")
        val cover = optStringStrict("cover")
        val trackId = optStringStrict("trackId")
        val mediaUri = optStringStrict("mediaUri")
        val occurrenceId = optStringStrict("occ")
        val mediaStoreId: Long? = if (!o.has("mediaStoreId") || o.isNull("mediaStoreId")) {
            null
        } else {
            val n = o.opt("mediaStoreId") as? Number ?: throw IllegalArgumentException("non-numeric 'mediaStoreId'")
            val v = n.toLong()
            if (v < 0L) throw IllegalArgumentException("negative 'mediaStoreId'")
            v
        }
        val msNum = o.opt("ms") as? Number ?: throw IllegalArgumentException("missing numeric 'ms'")
        val playedMs = msNum.toLong()
        if (playedMs < MIN_PLAYED_MS) throw IllegalArgumentException("'ms' below minimum ($MIN_PLAYED_MS)")
        val srcRaw = o.opt("src") as? String ?: throw IllegalArgumentException("missing string 'src'")
        val source = Source.entries.firstOrNull { it.name == srcRaw }
            ?: throw IllegalArgumentException("unknown listen source '$srcRaw'")
        val parsedArtists: List<String>? = if (o.has("artists") && !o.isNull("artists")) {
            val arr = o.opt("artists") as? JSONArray ?: throw IllegalArgumentException("non-array 'artists'")
            List(arr.length()) { idx ->
                arr.opt(idx) as? String ?: throw IllegalArgumentException("non-string artist at index $idx")
            }.filter { it.isNotBlank() }
        } else {
            null
        }
        return Listen(
            atMs = atMs,
            key = key,
            title = title,
            artist = artist,
            album = album,
            cover = cover,
            playedMs = playedMs,
            source = source,
            artists = parsedArtists?.ifEmpty { null } ?: listOf(artist.substringBefore(",").trim()),
            spotifyTrackId = trackId,
            mediaUri = mediaUri,
            mediaStoreId = mediaStoreId,
            occurrenceId = occurrenceId,
        )
    }

    /** Merges a later checkpoint for the same [Listen.occurrenceId], preserving original [Listen.atMs] and monotonic [Listen.playedMs]. */
    internal fun mergeOccurrenceCheckpoint(existing: Listen, incoming: Listen): Listen = existing.copy(
        playedMs = maxOf(existing.playedMs, incoming.playedMs),
        cover = incoming.cover.ifBlank { existing.cover },
        spotifyTrackId = existing.spotifyTrackId.ifBlank { incoming.spotifyTrackId },
        mediaUri = existing.mediaUri.ifBlank { incoming.mediaUri },
        mediaStoreId = existing.mediaStoreId ?: incoming.mediaStoreId,
    )

    /** Collapses duplicate [Listen.occurrenceId] rows in-place while preserving original order and timestamps. */
    internal fun foldByOccurrence(listens: List<Listen>): List<Listen> {
        if (listens.size <= 1) return listens
        val out = ArrayList<Listen>(listens.size)
        val indexByOcc = HashMap<String, Int>()
        for (item in listens) {
            val occ = item.occurrenceId
            if (occ.isBlank()) {
                out.add(item)
                continue
            }
            val existingIdx = indexByOcc[occ]
            if (existingIdx == null) {
                indexByOcc[occ] = out.size
                out.add(item)
            } else {
                out[existingIdx] = mergeOccurrenceCheckpoint(out[existingIdx], item)
            }
        }
        return out
    }

    fun record(listen: Listen, guest: Boolean = false, expectedOwnerKey: String? = null) {
        if (listen.playedMs < MIN_PLAYED_MS || listen.title.isBlank()) return
        if (!guest && expectedOwnerKey == null) {
            if (!BackupWriteFence.tryEnterEdit()) return
            try {
                appendListen(listen, false, null)
            } finally {
                BackupWriteFence.exitEdit()
            }
        } else {
            // Authorize synchronously while the retiring session is still verified. Session loss
            // blocks new events immediately, but the accepted event may drain against the same stamp.
            if (!guest && verifiedOwnerKey() != expectedOwnerKey) return
            if (!BackupWriteFence.submitListen { appendListen(listen, guest, expectedOwnerKey) }) {
                app.myspoti.host.android.Logbook.log("listen queue saturated")
            }
        }
    }

    private fun appendListen(listen: Listen, guest: Boolean, expectedOwnerKey: String?) {
        if (BackupWriteFence.isScopeBlocked(guest)) return
        val f = (if (guest) guestFile else file) ?: return
        val line = serialize(listen)
        synchronized(lock) {
            if (!guest) {
                if (expectedOwnerKey == null && !isAccountAccessAllowedLocked()) {
                    app.myspoti.host.android.Logbook.log("listen history write blocked: account ownership unverified")
                    return
                }
                if (expectedOwnerKey != null) {
                    val cleanExpected = expectedOwnerKey.trim()
                    val activeOwner = ownerKey()
                    if (cleanExpected.isBlank() || activeOwner != cleanExpected || expectedOwner != cleanExpected ||
                        claimFailedKey != null || parkFailedOwner != null
                    ) {
                        app.myspoti.host.android.Logbook.log("listen history write blocked: account owner mismatch")
                        return
                    }
                }
            }
            fun upsertLoaded(current: List<Listen>?, item: Listen): List<Listen>? = current?.let { list ->
                if (item.occurrenceId.isBlank()) list + item
                else {
                    var firstIdx = -1
                    var merged = item
                    val out = ArrayList<Listen>(list.size + 1)
                    for (entry in list) {
                        if (entry.occurrenceId == item.occurrenceId) {
                            merged = mergeOccurrenceCheckpoint(entry, merged)
                            if (firstIdx < 0) {
                                firstIdx = out.size
                                out.add(merged)
                            } else {
                                out[firstIdx] = merged
                            }
                        } else {
                            out.add(entry)
                        }
                    }
                    if (firstIdx < 0) out.add(merged)
                    out
                }
            }
            val occ = listen.occurrenceId
            if (occ.isNotBlank() && f.isFile) {
                val existingLines = runCatching { f.readLines() }.getOrNull()
                if (existingLines != null) {
                    var firstMatchIdx = -1
                    var matchCount = 0
                    var mergedExisting: Listen? = null
                    val updatedLines = ArrayList<String>(existingLines.size)
                    for (rawLine in existingLines) {
                        if (rawLine.isBlank()) continue
                        val parsed = parseLine(rawLine)
                        if (parsed != null && parsed.occurrenceId == occ) {
                            matchCount++
                            val base = mergedExisting
                            mergedExisting = if (base == null) parsed else mergeOccurrenceCheckpoint(base, parsed)
                            if (firstMatchIdx < 0) {
                                firstMatchIdx = updatedLines.size
                                updatedLines.add(rawLine)
                            }
                        } else {
                            updatedLines.add(rawLine)
                        }
                    }
                    if (firstMatchIdx >= 0 && mergedExisting != null) {
                        val merged = mergeOccurrenceCheckpoint(mergedExisting, listen)
                        if (matchCount == 1 && merged == mergedExisting) return
                        updatedLines[firstMatchIdx] = serialize(merged)
                        val payload = updatedLines.joinToString("\n", postfix = "\n")
                        val replaced = runCatching { writeTextSafely(f, payload, sync = false) }
                        if (replaced.isFailure) {
                            app.myspoti.host.android.Logbook.log("listen history checkpoint not updated: ${replaced.exceptionOrNull()?.message}")
                            return
                        }
                        changed()
                        if (guest) loadedGuest = upsertLoaded(loadedGuest, merged) else loaded = upsertLoaded(loaded, merged)
                        val currentSize = if (guest) loadedGuest?.size ?: 0 else loaded?.size ?: 0
                        val needsCompact = f.length() > MAX_BYTES || currentSize > MAX_ENTRIES
                        if (needsCompact) {
                            val kept = compactFileLocked(f, MAX_ENTRIES, MAX_BYTES)
                            if (kept != null) {
                                if (guest) loadedGuest = kept else loaded = kept
                            }
                        }
                        return
                    }
                }
            }
            val appended = runCatching { f.appendText(line + "\n") }
            if (appended.isFailure) {
                app.myspoti.host.android.Logbook.log("listen history not saved: ${appended.exceptionOrNull()?.message}")
                return
            }
            changed()
            if (guest) loadedGuest = upsertLoaded(loadedGuest, listen)
            else loaded = upsertLoaded(loaded, listen)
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
        val parsedAll = rawLines.mapNotNull(::parseLine)
        val folded = foldByOccurrence(parsedAll)
        val keptPairs = ArrayList<Pair<Listen, String>>(minOf(folded.size, maxEntries))
        var bytes = 0L
        for (i in folded.lastIndex downTo 0) {
            if (keptPairs.size >= maxEntries) break
            val item = folded[i]
            val serialized = serialize(item)
            val lineBytes = serialized.toByteArray(Charsets.UTF_8).size + 1L
            if (keptPairs.isNotEmpty() && bytes + lineBytes > maxBytes) break
            keptPairs.add(item to serialized)
            bytes += lineBytes
        }
        keptPairs.reverse()
        val payload = if (keptPairs.isEmpty()) "" else keptPairs.joinToString("\n", postfix = "\n") { it.second }
        runCatching { writeTextSafely(target, payload, sync = false) }
        if (folded.size > keptPairs.size) {
            runCatching { writeTextSafely(compactedMarker(target), "1", sync = false) }
        }
        return keptPairs.map { it.first }
    }

    private fun compactedMarker(target: File): File = File(target.parentFile, "${target.name}.compacted")

    private fun startsFileLocked(guest: Boolean, accountKey: String? = null): File? =
        if (guest) {
            guestFile?.let { File(it.parentFile, "guest_play_starts.json") }
        } else {
            val owner = accountKey?.trim()?.ifBlank { null } ?: ownerKey() ?: expectedOwner
            if (owner.isNullOrBlank()) null
            else file?.let { File(it.parentFile, "listen-history/$owner.starts.json") }
        }

    private fun readStartsFileLocked(f: File): Map<String, Long>? {
        if (!f.exists()) return emptyMap()
        if (!f.isFile || !f.canRead()) return null
        return runCatching {
            val obj = JSONObject(f.readText())
            if (obj.optInt("version", -1) != PLAY_STARTS_VERSION) return null
            val startsObj = obj.optJSONObject("starts") ?: return null
            val out = LinkedHashMap<String, Long>(startsObj.length())
            val keys = startsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = startsObj.opt(k)
                if (k.isNotBlank() && v is Number) {
                    val ts = v.toLong()
                    if (ts > 0L) out[k] = ts
                }
            }
            out
        }.getOrNull()
    }

    /**
     * Records a playback start for [trackId] separately from 30s recap analytics so short plays
     * (e.g., 5s) still protect downloaded tracks from stale-download cleanup without polluting
     * [ListenHistory.all] or Wrapped/Daily Mix counts.
     */
    fun recordPlaybackStart(
        trackId: String,
        atMs: Long = System.currentTimeMillis(),
        guest: Boolean = false,
        expectedOwnerKey: String? = null,
    ) {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty() || atMs <= 0L) return
        if (!guest && expectedOwnerKey == null) {
            if (!BackupWriteFence.tryEnterEdit()) return
            try {
                persistPlaybackStart(cleanId, atMs, false, null)
            } finally {
                BackupWriteFence.exitEdit()
            }
        } else {
            if (!guest && verifiedOwnerKey() != expectedOwnerKey) return
            if (!BackupWriteFence.submitListen { persistPlaybackStart(cleanId, atMs, guest, expectedOwnerKey) }) {
                app.myspoti.host.android.Logbook.log("playback start queue saturated")
            }
        }
    }

    private fun persistPlaybackStart(cleanId: String, atMs: Long, guest: Boolean, expectedOwnerKey: String?) {
        if (BackupWriteFence.isScopeBlocked(guest)) return
        synchronized(lock) {
            val targetOwner = if (guest) null else {
                if (expectedOwnerKey == null) {
                    if (!isAccountAccessAllowedLocked()) return
                    ownerKey()
                } else {
                    val cleanExpected = expectedOwnerKey.trim()
                    val activeOwner = ownerKey()
                    if (cleanExpected.isBlank() || activeOwner != cleanExpected || expectedOwner != cleanExpected ||
                        claimFailedKey != null || parkFailedOwner != null
                    ) {
                        return
                    }
                    cleanExpected
                }
            }
            val startsFile = startsFileLocked(guest, targetOwner) ?: return
            val existing = readStartsFileLocked(startsFile)?.toMutableMap() ?: LinkedHashMap()
            val prev = existing[cleanId]
            if (prev != null && prev >= atMs) return
            existing[cleanId] = atMs
            val trimmed = if (existing.size > MAX_PLAY_STARTS) {
                existing.entries.sortedByDescending { it.value }.take(MAX_PLAY_STARTS).associate { it.key to it.value }
            } else {
                existing
            }
            val startsObj = JSONObject()
            for ((k, v) in trimmed) startsObj.put(k, v)
            val payload = JSONObject()
                .put("version", PLAY_STARTS_VERSION)
                .put("starts", startsObj)
                .toString()
            startsFile.parentFile?.mkdirs()
            runCatching { writeTextSafely(startsFile, payload, sync = false) }
                .onFailure { app.myspoti.host.android.Logbook.log("playback starts not saved: ${it.message}") }
        }
    }

    /** Snapshot of recorded playback starts (`stableId -> lastStartAtMs`) for the active scope. */
    fun playbackStarts(guest: Boolean = false): Map<String, Long> = synchronized(lock) {
        if (BackupWriteFence.isScopeBlocked(guest)) return@synchronized emptyMap()
        if (!guest && !isAccountAccessAllowedLocked()) return@synchronized emptyMap()
        val f = startsFileLocked(guest) ?: return@synchronized emptyMap()
        readStartsFileLocked(f) ?: emptyMap()
    }

    /** The history as last read, kept while the file only grows by [record]: not read again for every screen. */
    private var loaded: List<Listen>? = null
    private var loadedGuest: List<Listen>? = null

    fun all(): List<Listen> = synchronized(lock) {
        if (BackupWriteFence.isScopeBlocked(guest = false)) return emptyList()
        if (!isAccountAccessAllowedLocked()) return emptyList()
        loaded?.let { return it }
        val f = file?.takeIf { it.isFile } ?: return emptyList()
        val compacted = compactFileLocked(f, MAX_ENTRIES, MAX_BYTES)
        val list = compacted ?: read(f)
        loaded = list
        list
    }

    /** Guest analytics are separate from account history and are never claimed by Spotify. */
    fun allGuest(): List<Listen> = synchronized(lock) {
        if (BackupWriteFence.isScopeBlocked(guest = true)) return emptyList()
        loadedGuest?.let { return it }
        val f = guestFile?.takeIf { it.exists() } ?: return emptyList()
        val compacted = compactFileLocked(f, MAX_ENTRIES, MAX_BYTES)
        val list = compacted ?: read(f)
        loadedGuest = list
        list
    }

    /**
     * Reads listen history together with explicit read health so destructive consumers (such as
     * Library Hygiene stale-download audits) never mistake an unreadable, truncated, malformed,
     * recovery-blocked, or ownership-unverified history file for an empty listen history.
     */
    fun readWithHealth(guest: Boolean = false): HistoryReadResult = synchronized(lock) {
        if (BackupWriteFence.isScopeBlocked(guest)) {
            return@synchronized HistoryReadResult(emptyList(), HistoryReadStatus.RECOVERY_BLOCKED)
        }
        if (!guest && !isAccountAccessAllowedLocked()) {
            return@synchronized HistoryReadResult(emptyList(), HistoryReadStatus.UNVERIFIED_OWNERSHIP)
        }
        val f = (if (guest) guestFile else file)
            ?: return@synchronized HistoryReadResult(emptyList(), HistoryReadStatus.READ_ERROR)
        val startsFile = startsFileLocked(guest)
        val starts = if (startsFile == null) {
            emptyMap()
        } else {
            readStartsFileLocked(startsFile)
                ?: return@synchronized HistoryReadResult(emptyList(), HistoryReadStatus.READ_ERROR)
        }
        val compacted = compactedMarker(f).isFile
        if (!f.exists()) {
            return@synchronized HistoryReadResult(
                listens = emptyList(),
                status = if (compacted) HistoryReadStatus.TRUNCATED else HistoryReadStatus.OK,
                truncated = compacted,
                compacted = compacted,
                playbackStarts = starts,
            )
        }
        if (!f.isFile || !f.canRead()) {
            return@synchronized HistoryReadResult(emptyList(), HistoryReadStatus.READ_ERROR)
        }
        val rawBytes = runCatching {
            val reader = readBytesForTest
            if (reader != null) reader(f) else f.readBytes()
        }.getOrElse {
            return@synchronized HistoryReadResult(emptyList(), HistoryReadStatus.READ_ERROR)
        }
        if (rawBytes.isEmpty()) {
            return@synchronized HistoryReadResult(
                listens = emptyList(),
                status = if (compacted) HistoryReadStatus.TRUNCATED else HistoryReadStatus.OK,
                truncated = compacted,
                compacted = compacted,
                playbackStarts = starts,
            )
        }
        val hasNul = rawBytes.any { it == 0.toByte() }
        val missingTrailingNewline = rawBytes.last() != '\n'.code.toByte()
        val text = String(rawBytes, Charsets.UTF_8)
        val parsed = ArrayList<Listen>()
        var malformedCount = 0
        var lastNonBlankMalformed = false
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            val item = parseLine(line)
            val valid = item != null &&
                item.atMs >= 0L &&
                item.playedMs >= MIN_PLAYED_MS &&
                item.key.isNotBlank() &&
                item.title.isNotBlank()
            if (valid && item != null) {
                parsed += item
                lastNonBlankMalformed = false
            } else {
                malformedCount++
                lastNonBlankMalformed = true
            }
        }
        val folded = foldByOccurrence(parsed)
        val truncatedByIncompleteWrite = hasNul || (missingTrailingNewline && lastNonBlankMalformed)
        val truncatedByCap = folded.size >= MAX_ENTRIES || rawBytes.size.toLong() >= MAX_BYTES
        val truncated = truncatedByIncompleteWrite || truncatedByCap || compacted
        val status = when {
            truncated -> HistoryReadStatus.TRUNCATED
            malformedCount > 0 -> HistoryReadStatus.CORRUPTED_LINES
            else -> HistoryReadStatus.OK
        }
        HistoryReadResult(
            listens = folded,
            status = status,
            malformedLineCount = malformedCount,
            truncated = truncated,
            compacted = compacted,
            playbackStarts = starts,
        )
    }

    internal fun backingFile(guest: Boolean): File? = synchronized(lock) { if (guest) guestFile else file }

    internal fun reloadAfterRecovery() = synchronized(lock) {
        loaded = null
        loadedGuest = null
        changed()
    }

    internal fun clearInMemoryForRecoveryBlock() = synchronized(lock) {
        loaded = null
        loadedGuest = null
        changed()
    }

    private fun read(f: File): List<Listen> = foldByOccurrence(f.readLines().mapNotNull(::parseLine))

    private fun deleteActiveLocked(): Boolean {
        val active = file ?: return false
        if (active.exists() && !deleteFileForTest(active) && active.exists()) {
            markSessionUnverified()
            return false
        }
        compactedMarker(active).delete()
        startsFileLocked(guest = false)?.delete()
        owner()?.delete()
        return true
    }

    fun clear() = BackupWriteFence.withAccountTransitionFence(Unit) {
        synchronized(lock) {
            loaded = null
            expectedOwner = null
            claimFailedKey = null
            parkFailedOwner = null
            sessionUnverified = false
            deleteActiveLocked()
            changed()
        }
    }

    /**
     * Removes only verified history belonging to [key] (active file only when verified as owned
     * by [key], plus any parked copy for [key]). A blank or null [key] is never authorization and
     * never deletes any active file or clears another account's ownership gate.
     */
    fun clearForAccount(key: String?) = BackupWriteFence.withAccountTransitionFence(Unit) {
        synchronized(lock) {
            val cleanKey = key?.trim()?.ifBlank { null } ?: return@synchronized
            val activeOwner = ownerKey()
            val ownsActive = activeOwner == cleanKey
            parked(cleanKey)?.delete()
            parkedCompacted(cleanKey)?.delete()
            startsFileLocked(guest = false, accountKey = cleanKey)?.delete()
            if (ownsActive) {
                if (!deleteActiveLocked()) return@synchronized
                loaded = null
                if (expectedOwner == cleanKey) expectedOwner = null
                if (parkFailedOwner == cleanKey) parkFailedOwner = null
                if (claimFailedKey == cleanKey) claimFailedKey = null
                sessionUnverified = false
                changed()
            } else if (claimFailedKey == cleanKey || expectedOwner == cleanKey) {
                // Leaving an account whose claim failed while another account's active file remains on
                // disk: preserve the access block rather than exposing the other account's history.
                if (activeOwner != null && activeOwner != cleanKey && parkFailedOwner == null) {
                    parkFailedOwner = activeOwner
                }
                if (expectedOwner == cleanKey) expectedOwner = null
                if (claimFailedKey == cleanKey) claimFailedKey = null
                loaded = null
                changed()
            }
        }
    }

    private fun mergedListens(target: File, incoming: List<Listen>, replace: Boolean): List<Listen> {
        val base = if (!replace && target.isFile) read(target) else emptyList()
        return foldByOccurrence(base + incoming).distinctBy { it.atMs to it.key }.sortedBy { it.atMs }
    }

    /** Called under the restore fence so the merge base cannot change before import. */
    internal fun requireRestoreCapacity(target: File, incoming: List<Listen>, replace: Boolean) {
        val rows = mergedListens(target, incoming, replace)
        var bytes = 0L
        for (row in rows) {
            bytes += serialize(row).toByteArray(Charsets.UTF_8).size + 1L // JSONL newline
            if (bytes > MAX_BYTES || rows.size > MAX_ENTRIES) {
                throw BackupException(BackupErrorCode.INVALID_FORMAT, "Restored listening history exceeds storage capacity")
            }
        }
    }

    /**
     * Imports [incoming] listens into either the account history (`guest = false`) or guest
     * history (`guest = true`). When [replace] is false, merges and deduplicates by `(atMs, key)`
     * while preserving chronological order and bounding file size to [MAX_ENTRIES]/[MAX_BYTES].
     * Returns the number of entries in the resulting store.
     */
    fun importListens(
        incoming: List<Listen>,
        guest: Boolean,
        replace: Boolean,
        expectedOwnerKey: String? = null,
        sync: Boolean = false,
        bypassFence: Boolean = false,
    ): Int {
        if (!bypassFence && !BackupWriteFence.tryEnterEdit()) {
            throw IOException("Listen history write refused while backup restore or recovery is active")
        }
        return try {
            synchronized(lock) {
                if (!guest) {
                    if (!isAccountAccessAllowedLocked()) {
                        throw IOException("Account history ownership is not verified")
                    }
                    val activeOwner = ownerKey()
                    if (activeOwner.isNullOrBlank()) {
                        throw IOException("Account history owner stamp is missing")
                    }
                    if (expectedOwnerKey != null) {
                        val cleanExpected = expectedOwnerKey.trim()
                        if (cleanExpected.isBlank() || activeOwner != cleanExpected || (expectedOwner != null && expectedOwner != cleanExpected)) {
                            throw IOException("Account history owner changed before commit")
                        }
                    }
                }
                val target = (if (guest) guestFile else file) ?: return@synchronized 0
                if (target.exists() && !target.isFile) {
                    throw IOException("Listen history target is not a regular file")
                }
                val valid = incoming.filter { it.playedMs >= MIN_PLAYED_MS && it.title.isNotBlank() }
                val combined = mergedListens(target, valid, replace).takeLast(MAX_ENTRIES)
                val payload = if (combined.isEmpty()) "" else combined.joinToString("\n", postfix = "\n", transform = ::serialize)
                writeTextSafely(target, payload, sync = sync)
                val kept = compactFileLocked(target, MAX_ENTRIES, MAX_BYTES) ?: combined
                if (guest) loadedGuest = kept else loaded = kept
                changed()
                kept.size
            }
        } finally {
            if (!bypassFence) BackupWriteFence.exitEdit()
        }
    }

    /*
     * The history belongs to the account it was heard on, as the downloads do (OfflineAccounts): on an
     * account switch it is put aside under that account's key (`listen-history/<key>.jsonl`) and the
     * next account's comes back. Unstamped files have no provable owner and are isolated.
     */
    private fun owner(): File? = file?.let { File(it.parentFile, "listen_history.owner") }
    private fun parked(key: String): File? = file?.let { File(it.parentFile, "listen-history/$key.jsonl") }
    private fun parkedCompacted(key: String): File? = file?.let { File(it.parentFile, "listen-history/$key.jsonl.compacted") }
    private fun ownerKey(): String? = owner()?.takeIf { it.isFile }?.let { runCatching { it.readText().trim() }.getOrNull() }?.ifBlank { null }

    /** Current signed-in owner key stamped on account history, or null if unclaimed. */
    internal fun currentOwnerKey(): String? = synchronized(lock) { ownerKey() }

    /**
     * Atomically stages and verifies [from] into [to] without duplicating events across retries,
     * and removes [from] only after [to] is verified on disk.
     */
    private fun moveInto(from: File, to: File) {
        if (!from.isFile) throw IOException("Source history file is not a regular file: ${from.name}")
        if (to.exists() && !to.isFile) throw IOException("Target history path is not a regular file: ${to.name}")
        to.parentFile?.mkdirs()
        if (allowFastRenameForTest && !to.exists() && from.renameTo(to)) return

        val fromBytes = from.readBytes()
        val toBytes = if (to.isFile) to.readBytes() else ByteArray(0)
        val mergedBytes = when {
            toBytes.isEmpty() -> fromBytes
            toBytes.contentEquals(fromBytes) -> toBytes
            else -> mergeHistoryBytes(toBytes, fromBytes)
        }
        writeBytesSafely(to, mergedBytes, sync = true)
        if (!to.isFile || !to.readBytes().contentEquals(mergedBytes)) {
            throw IOException("Verified copy check failed for ${to.name}")
        }
        if (!deleteFileForTest(from) && from.exists()) {
            throw IOException("Could not remove original history file after copy")
        }
        if (to.length() > MAX_BYTES) {
            compactFileLocked(to, MAX_ENTRIES, MAX_BYTES)
        }
    }

    /** Deduplicates JSONL lines by exact line, `occurrenceId` checkpoint, and parsed `(atMs, key)` while preserving order. */
    private fun mergeHistoryBytes(existing: ByteArray, incoming: ByteArray): ByteArray {
        val existingLines = String(existing, Charsets.UTF_8).lines().filter { it.isNotBlank() }
        val incomingLines = String(incoming, Charsets.UTF_8).lines().filter { it.isNotBlank() }
        val seenRaw = HashSet<String>(existingLines.size + incomingLines.size)
        val seenEventKeys = HashSet<String>(existingLines.size + incomingLines.size)
        val occIndex = HashMap<String, Int>()
        val occParsed = HashMap<String, Listen>()
        val merged = ArrayList<String>(existingLines.size + incomingLines.size)

        fun appendUnique(lines: List<String>) {
            for (line in lines) {
                if (!seenRaw.add(line)) continue
                val parsed = parseLine(line)
                if (parsed != null) {
                    val occ = parsed.occurrenceId
                    if (occ.isNotBlank()) {
                        val existingIdx = occIndex[occ]
                        if (existingIdx != null) {
                            val prev = occParsed[occ]!!
                            val updated = mergeOccurrenceCheckpoint(prev, parsed)
                            occParsed[occ] = updated
                            merged[existingIdx] = serialize(updated)
                            continue
                        }
                    }
                    val eventKey = "${parsed.atMs}|${parsed.key}"
                    if (!seenEventKeys.add(eventKey)) continue
                    val newIdx = merged.size
                    merged += line
                    if (occ.isNotBlank()) {
                        occIndex[occ] = newIdx
                        occParsed[occ] = parsed
                    }
                } else {
                    merged += line
                }
            }
        }
        appendUnique(existingLines)
        appendUnique(incomingLines)
        if (merged.isEmpty()) return ByteArray(0)
        return (merged.joinToString("\n", postfix = "\n")).toByteArray(Charsets.UTF_8)
    }

    private fun failClaimLocked(key: String): Boolean {
        claimFailedKey = key
        loaded = null
        changed()
        return false
    }

    /** Leaving the account [key] (its stamp wins): its history goes aside, the next account starts with none. */
    private fun quarantine(active: File) {
        val dir = File(active.parentFile, "unclaimed-history")
        moveInto(active, File(dir, "${java.util.UUID.randomUUID()}.jsonl"))
    }

    fun park(key: String?) = BackupWriteFence.withAccountTransitionFence(Unit) {
        synchronized(lock) {
            val f = file ?: return@synchronized
            val owner = ownerKey()
            val parkedOk = if (!f.exists()) true else runCatching {
                if (owner == null) quarantine(f) else moveInto(f, parked(owner)!!)
                !f.exists()
            }.onFailure {
                app.myspoti.host.android.Logbook.log("listen history park failed: ${it.message}")
            }.getOrDefault(false)
            // Only drop the owner stamp once the file is actually parked; otherwise keep it and gate
            // account access until the owner is verified on the next successful claim.
            if (parkedOk) {
                val activeCompacted = compactedMarker(f)
                if (activeCompacted.isFile) {
                    if (owner != null) {
                        parkedCompacted(owner)?.let { dest ->
                            dest.parentFile?.mkdirs()
                            runCatching { writeTextSafely(dest, "1", sync = false) }
                        }
                    }
                    activeCompacted.delete()
                }
                owner()?.let { if (it.exists()) deleteFileForTest(it) }
                parkFailedOwner = null
            } else {
                parkFailedOwner = owner ?: key ?: "unknown"
            }
            expectedOwner = null
            claimFailedKey = null
            sessionUnverified = false
            loaded = null
            changed()
        }
    }

    /**
     * The account [key] is signed in: stages and verifies any ownership transfer before committing
     * the owner stamp. Returns `true` only when ownership is verified; on failure, preserves prior
     * bytes, blocks reads/writes for the failed session, and exposes [retryClaim].
     */
    fun claim(key: String): Boolean = BackupWriteFence.withAccountTransitionFence(false) {
        synchronized(lock) { claimLocked(key) }
    }

    private fun claimLocked(key: String): Boolean {
        val f = file ?: return false
        val cleanKey = key.trim()
        if (cleanKey.isBlank()) return false
        expectedOwner = cleanKey
        val currentOwner = ownerKey()
        val incomingParked = parked(cleanKey)

        if (currentOwner == cleanKey && claimFailedKey == null && parkFailedOwner == null &&
            (incomingParked == null || !incomingParked.exists())
        ) {
            if (sessionUnverified) {
                sessionUnverified = false
                loaded = null
                changed()
            }
            return true
        }

        // 1. Park active file belonging to a different owner before exposing anything to cleanKey.
        if (currentOwner != null && currentOwner != cleanKey && f.exists()) {
            val prevDest = parked(currentOwner) ?: return failClaimLocked(cleanKey)
            val parkedPrev = runCatching {
                moveInto(f, prevDest)
                !f.exists()
            }.onFailure {
                app.myspoti.host.android.Logbook.log("listen history claim park failed: ${it.message}")
            }.getOrDefault(false)
            if (!parkedPrev) {
                return failClaimLocked(cleanKey)
            }
            val activeCompacted = compactedMarker(f)
            if (activeCompacted.isFile) {
                parkedCompacted(currentOwner)?.let { dest ->
                    dest.parentFile?.mkdirs()
                    runCatching { writeTextSafely(dest, "1", sync = false) }
                }
                activeCompacted.delete()
            }
            val stampFile = owner()
            if (stampFile != null && stampFile.exists() && !deleteFileForTest(stampFile) && stampFile.exists()) {
                return failClaimLocked(cleanKey)
            }
        } else if (currentOwner != null && currentOwner != cleanKey && !f.exists()) {
            // Active file is already absent; clear stale owner stamp before claiming for cleanKey.
            val stampFile = owner()
            if (stampFile != null && stampFile.exists() && !deleteFileForTest(stampFile) && stampFile.exists()) {
                return failClaimLocked(cleanKey)
            }
        }

        if (currentOwner == null && f.exists()) {
            if (owner()?.exists() == true || runCatching { quarantine(f) }.isFailure) {
                return failClaimLocked(cleanKey)
            }
        }

        // Reserve the destination before moving bytes. A restart can safely retry either step.
        val stamped = runCatching {
            val stampFile = owner() ?: throw IOException("Missing owner stamp file")
            if (stampFile.exists() && !stampFile.isFile) {
                throw IOException("Owner stamp path is not a regular file")
            }
            writeTextSafely(stampFile, cleanKey, sync = true)
            ownerKey() == cleanKey
        }.onFailure {
            app.myspoti.host.android.Logbook.log("listen history owner stamp failed: ${it.message}")
        }.getOrDefault(false)
        if (!stamped) return failClaimLocked(cleanKey)

        // Restore incoming owner's parked history (if any) via staged verified copy.
        if (incomingParked != null && incomingParked.exists()) {
            val hadExistingActive = f.isFile
            val restored = runCatching {
                moveInto(incomingParked, f)
                !incomingParked.exists()
            }.onFailure {
                app.myspoti.host.android.Logbook.log("listen history claim restore failed: ${it.message}")
            }.getOrDefault(false)
            if (!restored) {
                // Discard only a new duplicate when the source was retained.
                if (!hadExistingActive && incomingParked.isFile && f.isFile) {
                    runCatching { f.delete() }
                }
                return failClaimLocked(cleanKey)
            }
        }

        // Restore incoming owner's parked compacted marker if present.
        val incomingCompacted = parkedCompacted(cleanKey)
        if (incomingCompacted != null && incomingCompacted.isFile) {
            runCatching { writeTextSafely(compactedMarker(f), "1", sync = false) }
            incomingCompacted.delete()
        }

        claimFailedKey = null
        parkFailedOwner = null
        sessionUnverified = false
        loaded = null
        changed()
        return true
    }

    /** Retries a previously failed [claim] for the pending account key. */
    fun retryClaim(): Boolean = BackupWriteFence.withAccountTransitionFence(false) {
        synchronized(lock) {
            val pending = claimFailedKey ?: expectedOwner ?: return@synchronized false
            claimLocked(pending)
        }
    }

    /** The account [key] is removed from the phone: its history put aside goes with it. */
    fun forget(key: String) = BackupWriteFence.withAccountTransitionFence(Unit) {
        synchronized(lock) {
            parked(key)?.delete()
            parkedCompacted(key)?.delete()
            startsFileLocked(guest = false, accountKey = key)?.delete()
            Unit
        }
    }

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
