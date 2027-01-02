package com.music.spotui.data.ai

import android.content.Context
import com.music.spotui.data.local.ListenHistory
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class TasteArtistWeight(
    val name: String,
    val weight: Int,
)

/**
 * Privacy-safe, 100% on-device summary of a listener's musical fingerprint.
 * Contains zero device IDs, zero account identifiers, and zero track URIs.
 */
data class TasteDnaProfile(
    val nickname: String,
    val topArtists: List<TasteArtistWeight>,
    /** Percentage shares across 4 local time-of-day quadrants: [Morning, Afternoon, Evening, Late Night]. */
    val clockQuadrants: List<Int>,
    /** 0 = pure loyalist (replays favorites), 100 = pure explorer (always new tracks). */
    val explorerScore: Int,
    /** Mean measured tempo (BPM) from on-device audio analysis, or null when no tracks are analyzed. */
    val avgBpm: Int?,
    val totalListens: Int,
    val archetype: String,
    /** True only when [avgBpm] is backed by proven acoustic measurements (false for legacy unproven BPM). */
    val bpmMeasured: Boolean = avgBpm != null,
)

sealed interface TasteMatchOutcome {
    data class Matched(val result: TasteMatchResult) : TasteMatchOutcome
    data class InsufficientHistory(val mineEmpty: Boolean, val friendEmpty: Boolean) : TasteMatchOutcome
}

/**
 * Result of encoding a [TasteDnaProfile] into a bounded `DSTDNA1:` offline share payload (BUG-027).
 * [exportedProfile] always matches what [TasteDnaEngine.decode] reconstructs from [code].
 */
data class TasteDnaExport(
    val code: String,
    val exportedProfile: TasteDnaProfile,
    val trimmedNickname: Boolean = false,
    val trimmedArchetype: Boolean = false,
    val omittedArtistCount: Int = 0,
) {
    val wasReduced: Boolean
        get() = trimmedNickname || trimmedArchetype || omittedArtistCount > 0
}

data class TasteMatchResult(
    val scorePercent: Int,
    val artistOverlapPercent: Int,
    val clockSimilarityPercent: Int,
    val sharedArtists: List<String>,
    val discoveriesFromFriend: List<String>,
    val friendName: String,
    val headlineKey: MatchHeadline,
)

enum class MatchHeadline {
    SOULMATES,
    HIGH_SYNC,
    SHARED_GROOVE,
    FRESH_DISCOVERY,
}

object TasteDnaEngine {
    const val CODE_PREFIX = "DSTDNA1:"
    const val MAX_CODE_LENGTH = 1400
    private const val MAX_ARTISTS = 10
    private const val MAX_NICKNAME_CODE_POINTS = 24
    private const val MAX_ARCHETYPE_CODE_POINTS = 32

    /**
     * Strips unpaired UTF-16 surrogates and caps [text] to at most [maxCodePoints] whole Unicode
     * scalar values so emoji and supplementary characters are never split mid-surrogate.
     */
    fun truncateByCodePoints(text: String, maxCodePoints: Int): String {
        if (maxCodePoints <= 0 || text.isEmpty()) return ""
        val sb = StringBuilder(text.length)
        var i = 0
        var count = 0
        while (i < text.length && count < maxCodePoints) {
            val ch = text[i]
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
                    sb.append(ch).append(text[i + 1])
                    i += 2
                    count++
                } else {
                    // Drop unpaired high surrogate
                    i++
                }
            } else if (Character.isLowSurrogate(ch)) {
                // Drop unpaired low surrogate
                i++
            } else {
                sb.append(ch)
                i++
                count++
            }
        }
        return sb.toString()
    }

    /** Strips unpaired UTF-16 surrogates without truncating identity text. */
    internal fun sanitizeUnicode(text: String): String {
        if (text.isEmpty()) return ""
        var needsClean = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
                    i += 2
                } else {
                    needsClean = true
                    break
                }
            } else if (Character.isLowSurrogate(ch)) {
                needsClean = true
                break
            } else {
                i++
            }
        }
        if (!needsClean) return text
        val sb = StringBuilder(text.length)
        i = 0
        while (i < text.length) {
            val ch = text[i]
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
                    sb.append(ch).append(text[i + 1])
                    i += 2
                } else {
                    i++
                }
            } else if (Character.isLowSurrogate(ch)) {
                i++
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    internal fun codePointLength(text: String): Int = text.codePointCount(0, text.length)

    /** Safe whole-codepoint cap for nickname text input. */
    fun limitNickname(raw: String): String = truncateByCodePoints(raw, MAX_NICKNAME_CODE_POINTS)

    /**
     * Strips lone surrogates, trims leading/trailing whitespace, caps to [maxCodePoints] whole
     * Unicode scalar values, and trims any trailing whitespace exposed at the truncation boundary
     * so `encodeDetailed().exportedProfile` and `decode()` agree identically (BUG-027).
     */
    private fun cleanBoundedText(raw: String, maxCodePoints: Int, fallback: String): String =
        truncateByCodePoints(sanitizeUnicode(raw).trim(), maxCodePoints).trimEnd().ifBlank { fallback }

    fun computeForSession(
        isGuest: Boolean,
        nickname: String = "",
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): TasteDnaProfile {
        val listens = runCatching {
            if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
        }.getOrDefault(emptyList())
        return computeDna(
            listens = listens,
            nickname = nickname.ifBlank { if (isGuest) "Guest Listener" else "Distortion Listener" },
            zoneId = zoneId,
        )
    }

    fun computeDna(
        listens: List<ListenHistory.Listen>,
        nickname: String = "Listener",
        zoneId: ZoneId = ZoneId.systemDefault(),
        featureLookup: (String, String) -> AudioProfile? = { key, spotifyId ->
            LocalAudioFeatureIndex.lookup(trackKey = key, spotifyTrackId = spotifyId)
        },
    ): TasteDnaProfile {
        val cleanName = cleanBoundedText(nickname, MAX_NICKNAME_CODE_POINTS, "Listener")
        if (listens.isEmpty()) {
            return TasteDnaProfile(
                nickname = cleanName,
                topArtists = emptyList(),
                clockQuadrants = listOf(25, 25, 25, 25),
                explorerScore = 50,
                avgBpm = null,
                totalListens = 0,
                archetype = "Fresh Ears",
            )
        }

        // 1) Top artists (case-insensitive merge, preserving most common casing; never silently truncate identity)
        val artistCounts = LinkedHashMap<String, Pair<String, Int>>()
        for (listen in listens) {
            val candidates = listen.artists
                .flatMap { it.split(",") }
                .map { sanitizeUnicode(it).trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
            for (artist in candidates) {
                val key = artist.lowercase()
                val prev = artistCounts[key]
                artistCounts[key] = if (prev == null) artist to 1 else prev.first to (prev.second + 1)
            }
        }
        val rankedArtists = artistCounts.values
            .sortedByDescending { it.second }
            .take(MAX_ARTISTS)
        val topMax = (rankedArtists.firstOrNull()?.second ?: 1).coerceAtLeast(1)
        val topArtists = rankedArtists.map { (name, count) ->
            val scaledWeight = ((count.toFloat() / topMax) * 100f).roundToInt().coerceIn(5, 100)
            TasteArtistWeight(name = name, weight = scaledWeight)
        }

        // 2) 4-quadrant local listening clock: Morning (5..11), Afternoon (12..17), Evening (18..22), Late Night (23..4)
        val quadCounts = IntArray(4)
        for (listen in listens) {
            val hour = Instant.ofEpochMilli(listen.atMs).atZone(zoneId).hour
            val q = when (hour) {
                in 5..11 -> 0
                in 12..17 -> 1
                in 18..22 -> 2
                else -> 3
            }
            quadCounts[q]++
        }
        val total = listens.size.coerceAtLeast(1)
        val rawShares = quadCounts.map { ((it.toFloat() / total) * 100f).roundToInt() }.toMutableList()
        val sumShares = rawShares.sum()
        if (sumShares != 100 && rawShares.isNotEmpty()) {
            val maxIdx = rawShares.indices.maxByOrNull { rawShares[it] } ?: 0
            rawShares[maxIdx] = (rawShares[maxIdx] + (100 - sumShares)).coerceAtLeast(0)
        }

        // 3) Explorer vs. Loyalist score (unique tracks ratio adjusted smoothly)
        val uniqueTracks = listens.map { "${it.artist.lowercase()}::${it.title.lowercase()}" }.toSet().size
        val explorerScore = ((uniqueTracks.toFloat() / total) * 100f).roundToInt().coerceIn(5, 100)

        // 4) Real average BPM from on-device AutoMix acoustic analysis (null if none analyzed).
        var bpmSum = 0.0
        var bpmCount = 0
        for (listen in listens) {
            val measured = runCatching { featureLookup(listen.key, listen.spotifyTrackId) }.getOrNull()
            val bpm = measured?.bpm
            if (bpm != null && bpm.isFinite() && bpm in 40.0..240.0) {
                bpmSum += bpm
                bpmCount++
            }
        }
        val avgBpm = if (bpmCount > 0) (bpmSum / bpmCount).roundToInt().coerceIn(40, 240) else null

        val peakQuad = quadCounts.indices.maxByOrNull { quadCounts[it] } ?: 2
        val archetype = pickArchetype(peakQuad, explorerScore)

        return TasteDnaProfile(
            nickname = cleanName,
            topArtists = topArtists,
            clockQuadrants = rawShares,
            explorerScore = explorerScore,
            avgBpm = avgBpm,
            totalListens = listens.size,
            archetype = archetype,
        )
    }

    private fun pickArchetype(peakQuad: Int, explorerScore: Int): String = when {
        peakQuad == 3 && explorerScore >= 55 -> "Midnight Explorer"
        peakQuad == 3 -> "Nocturnal Loyalist"
        peakQuad == 0 && explorerScore >= 55 -> "Dawn Curator"
        peakQuad == 0 -> "Sunrise Regular"
        peakQuad == 1 && explorerScore >= 55 -> "Daylight Nomad"
        peakQuad == 1 -> "Afternoon Anchor"
        explorerScore >= 60 -> "Golden Hour Voyager"
        else -> "Evening Devotee"
    }

    /**
     * Encodes a compact, URL-safe, offline share code (`DSTDNA1:...`) guaranteed to fit within
     * [MAX_CODE_LENGTH] (1400) characters and round-trip cleanly through [decode].
     */
    fun encode(profile: TasteDnaProfile): String = encodeDetailed(profile).code

    /**
     * Encodes [profile] while measuring the final URL-safe unpadded `DSTDNA1:` code length against
     * [MAX_CODE_LENGTH] (1400). Reduces optional text (`archetype`, then `nickname`) by whole
     * Unicode code points first, then omits lowest-ranked artists without ever truncating an
     * included artist's identity. Returns the exact [TasteDnaExport.exportedProfile] matching the
     * encoded payload alongside reduction disclosure flags (BUG-027).
     */
    fun encodeDetailed(profile: TasteDnaProfile): TasteDnaExport {
        val rawNickname = sanitizeUnicode(profile.nickname).trim()
        val initialNickname = cleanBoundedText(rawNickname, MAX_NICKNAME_CODE_POINTS, "Friend")
        val initialNickTrimmed = rawNickname.isNotEmpty() && initialNickname != rawNickname

        val rawArchetype = sanitizeUnicode(profile.archetype).trim()
        val initialArchetype = cleanBoundedText(rawArchetype, MAX_ARCHETYPE_CODE_POINTS, "Music Lover")
        val initialArchTrimmed = rawArchetype.isNotEmpty() && initialArchetype != rawArchetype

        val rawClock = if (profile.clockQuadrants.size == 4) {
            profile.clockQuadrants.map { it.coerceIn(0, 100) }.toMutableList()
        } else {
            mutableListOf(25, 25, 25, 25)
        }
        val clockSum = rawClock.sum()
        if (clockSum != 100) {
            if (clockSum <= 0) {
                rawClock[0] = 25; rawClock[1] = 25; rawClock[2] = 25; rawClock[3] = 25
            } else {
                val maxIdx = rawClock.indices.maxByOrNull { rawClock[it] } ?: 0
                rawClock[maxIdx] = (rawClock[maxIdx] + (100 - clockSum)).coerceIn(0, 100)
                val diff = 100 - rawClock.sum()
                if (diff != 0) {
                    for (i in rawClock.indices) {
                        val rem = 100 - rawClock.sum()
                        if (rem == 0) break
                        rawClock[i] = (rawClock[i] + rem).coerceIn(0, 100)
                    }
                }
            }
        }
        val clock = rawClock.toList()
        val explorer = profile.explorerScore.coerceIn(0, 100)
        val totalListens = profile.totalListens.coerceAtLeast(0)
        val bpm = if (profile.bpmMeasured) profile.avgBpm?.coerceIn(40, 240) else null
        val bpmMeasured = bpm != null

        // Never silently truncate artist identities; sanitize lone surrogates, keep unique artists up to MAX_ARTISTS.
        val distinctArtists = profile.topArtists
            .mapNotNull { artist ->
                val clean = sanitizeUnicode(artist.name).trim()
                if (clean.isEmpty()) null else TasteArtistWeight(clean, artist.weight.coerceIn(1, 100))
            }
            .distinctBy { it.name.lowercase(Locale.ROOT) }
        val allCandidateArtists = distinctArtists.take(MAX_ARTISTS)
        val overflowArtists = (distinctArtists.size - allCandidateArtists.size).coerceAtLeast(0)

        fun serialize(nick: String, arch: String, artists: List<TasteArtistWeight>): String {
            val artistsArr = JSONArray()
            artists.forEach { artist ->
                artistsArr.put(JSONArray().put(artist.name).put(artist.weight))
            }
            val clockArr = JSONArray()
            clock.forEach { clockArr.put(it) }
            val jsonObj = JSONObject()
                .put("v", 1)
                .put("n", nick)
                .put("a", artistsArr)
                .put("c", clockArr)
                .put("e", explorer)
                .put("t", totalListens)
                .put("k", arch)
            if (bpm != null && bpmMeasured) {
                jsonObj.put("b", bpm)
                jsonObj.put("bm", true)
            }
            val encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(jsonObj.toString().toByteArray(StandardCharsets.UTF_8))
            return "$CODE_PREFIX$encoded"
        }

        // Try keeping the maximum number of intact artists; for a given artist count k, first check
        // full optional text, then reduce optional text (archetype then nickname) by whole code
        // points. If even minimal optional text cannot fit k artists, omit the lowest-ranked artist
        // and re-attempt with full optional text so optional metadata is not needlessly mangled.
        for (artistCount in allCandidateArtists.size downTo 0) {
            val keptArtists = allCandidateArtists.take(artistCount)
            val omitted = overflowArtists + (allCandidateArtists.size - artistCount)

            var nick = initialNickname
            var arch = initialArchetype
            var code = serialize(nick, arch, keptArtists)
            if (code.length <= MAX_CODE_LENGTH) {
                return TasteDnaExport(
                    code = code,
                    exportedProfile = TasteDnaProfile(
                        nickname = nick,
                        topArtists = keptArtists,
                        clockQuadrants = clock,
                        explorerScore = explorer,
                        avgBpm = bpm,
                        totalListens = totalListens,
                        archetype = arch,
                    ),
                    trimmedNickname = initialNickTrimmed,
                    trimmedArchetype = initialArchTrimmed,
                    omittedArtistCount = omitted,
                )
            }

            // Can reducing optional text (archetype, then nickname) by whole code points make k artists fit?
            val minNick = if (codePointLength(nick) > 1) truncateByCodePoints(nick, 1) else nick
            val minArch = if (codePointLength(arch) > 1) truncateByCodePoints(arch, 1) else arch
            val minimalCode = serialize(minNick, minArch, keptArtists)
            if (minimalCode.length > MAX_CODE_LENGTH && artistCount > 0) {
                // Reducing optional text alone cannot fit k artists — omit the lowest-ranked artist next.
                continue
            }

            // Shrink archetype by whole code points first
            var archCp = codePointLength(arch)
            while (code.length > MAX_CODE_LENGTH && archCp > 1) {
                archCp--
                arch = truncateByCodePoints(initialArchetype, archCp).trimEnd()
                if (arch.isEmpty()) arch = truncateByCodePoints(initialArchetype, 1)
                code = serialize(nick, arch, keptArtists)
            }
            // Then shrink nickname by whole code points if still needed
            var nickCp = codePointLength(nick)
            while (code.length > MAX_CODE_LENGTH && nickCp > 1) {
                nickCp--
                nick = truncateByCodePoints(initialNickname, nickCp).trimEnd()
                if (nick.isEmpty()) nick = truncateByCodePoints(initialNickname, 1)
                code = serialize(nick, arch, keptArtists)
            }

            if (code.length <= MAX_CODE_LENGTH) {
                return TasteDnaExport(
                    code = code,
                    exportedProfile = TasteDnaProfile(
                        nickname = nick,
                        topArtists = keptArtists,
                        clockQuadrants = clock,
                        explorerScore = explorer,
                        avgBpm = bpm,
                        totalListens = totalListens,
                        archetype = arch,
                    ),
                    trimmedNickname = initialNickTrimmed || nick != initialNickname,
                    trimmedArchetype = initialArchTrimmed || arch != initialArchetype,
                    omittedArtistCount = omitted,
                )
            }
        }

        // Fallback for pathological 0-artist input with multi-byte 1-codepoint edge case
        val fallbackNick = "Friend"
        val fallbackArch = "Music Lover"
        val fallbackCode = serialize(fallbackNick, fallbackArch, emptyList())
        return TasteDnaExport(
            code = fallbackCode,
            exportedProfile = TasteDnaProfile(
                nickname = fallbackNick,
                topArtists = emptyList(),
                clockQuadrants = clock,
                explorerScore = explorer,
                avgBpm = bpm,
                totalListens = totalListens,
                archetype = fallbackArch,
            ),
            trimmedNickname = fallbackNick != rawNickname,
            trimmedArchetype = fallbackArch != rawArchetype,
            omittedArtistCount = overflowArtists + allCandidateArtists.size,
        )
    }

    private fun strictIntOrNull(raw: Any?): Int? = when (raw) {
        is Int -> raw
        is Long -> raw.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
        else -> null
    }

    private fun strictIntInRange(raw: Any?, range: IntRange): Int? =
        strictIntOrNull(raw)?.takeIf { it in range }

    /**
     * Decodes and strictly validates a friend's offline `DSTDNA1:...` code (BUG-030).
     * Rejects empty objects (`DSTDNA1:e30`), missing required fields, wrong JSON types,
     * unsupported versions, non-100 clock sums, duplicate/blank artists, out-of-range numbers,
     * and oversized payloads (`> 1400` chars).
     */
    fun decode(raw: String): TasteDnaProfile? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith(CODE_PREFIX) || trimmed.length > MAX_CODE_LENGTH) return null
        val payload = trimmed.removePrefix(CODE_PREFIX).trim()
        if (payload.isEmpty()) return null

        return runCatching {
            val bytes = Base64.getUrlDecoder().decode(payload)
            val utf8Decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val jsonText = utf8Decoder.decode(ByteBuffer.wrap(bytes)).toString()
            val o = JSONObject(jsonText)

            // Optional explicit version field: when present, must be supported integer 1.
            if (o.has("v") && !o.isNull("v")) {
                val version = strictIntOrNull(o.opt("v")) ?: return@runCatching null
                if (version != 1) return@runCatching null
            }

            // Required non-blank string fields: n (nickname), k (archetype).
            if (!o.has("n") || o.isNull("n")) return@runCatching null
            val rawNick = o.opt("n") as? String ?: return@runCatching null
            val name = truncateByCodePoints(sanitizeUnicode(rawNick).trim(), MAX_NICKNAME_CODE_POINTS).trimEnd()
            if (name.isEmpty()) return@runCatching null

            if (!o.has("k") || o.isNull("k")) return@runCatching null
            val rawArch = o.opt("k") as? String ?: return@runCatching null
            val archetype = truncateByCodePoints(sanitizeUnicode(rawArch).trim(), MAX_ARCHETYPE_CODE_POINTS).trimEnd()
            if (archetype.isEmpty()) return@runCatching null

            // Required artists array: up to MAX_ARTISTS unique [String name, Int weight in 1..100] pairs.
            if (!o.has("a") || o.isNull("a")) return@runCatching null
            val aArr = o.opt("a") as? JSONArray ?: return@runCatching null
            if (aArr.length() > MAX_ARTISTS) return@runCatching null
            val seenArtists = HashSet<String>(aArr.length())
            val artists = buildList {
                for (i in 0 until aArr.length()) {
                    val pair = aArr.opt(i) as? JSONArray ?: return@runCatching null
                    if (pair.length() != 2) return@runCatching null
                    val rawArtist = pair.opt(0) as? String ?: return@runCatching null
                    val aName = sanitizeUnicode(rawArtist).trim()
                    if (aName.isEmpty()) return@runCatching null
                    val artistKey = aName.lowercase(Locale.ROOT)
                    if (!seenArtists.add(artistKey)) return@runCatching null
                    val weight = strictIntInRange(pair.opt(1), 1..100) ?: return@runCatching null
                    add(TasteArtistWeight(aName, weight))
                }
            }

            // Required 4-quadrant clock array: 4 integers in 0..100 summing to exactly 100.
            if (!o.has("c") || o.isNull("c")) return@runCatching null
            val cArr = o.opt("c") as? JSONArray ?: return@runCatching null
            if (cArr.length() != 4) return@runCatching null
            val clock = List(4) { i ->
                strictIntInRange(cArr.opt(i), 0..100) ?: return@runCatching null
            }
            if (clock.sum() != 100) return@runCatching null

            // Required explorer score (0..100) and total listens (>= 0).
            if (!o.has("e") || o.isNull("e")) return@runCatching null
            val explorer = strictIntInRange(o.opt("e"), 0..100) ?: return@runCatching null

            if (!o.has("t") || o.isNull("t")) return@runCatching null
            val listens = strictIntInRange(o.opt("t"), 0..Int.MAX_VALUE) ?: return@runCatching null

            // Optional BPM (40..240) and optional measured provenance flag ("bm").
            val bpm = if (o.has("b") && !o.isNull("b")) {
                strictIntInRange(o.opt("b"), 40..240) ?: return@runCatching null
            } else {
                null
            }
            val bpmMeasuredFlag = if (o.has("bm") && !o.isNull("bm")) {
                o.opt("bm") as? Boolean ?: return@runCatching null
            } else {
                false
            }
            val bpmMeasured = bpm != null && bpmMeasuredFlag

            TasteDnaProfile(
                nickname = name,
                topArtists = artists,
                clockQuadrants = clock,
                explorerScore = explorer,
                avgBpm = bpm,
                totalListens = listens,
                archetype = archetype,
                bpmMeasured = bpmMeasured,
            )
        }.getOrNull()
    }

    /**
     * Evaluates compatibility between [mine] and [friend], requiring positive listening history on
     * both profiles before returning a score (BUG-030).
     */
    fun compareDnaOrReason(mine: TasteDnaProfile, friend: TasteDnaProfile): TasteMatchOutcome {
        val mineEmpty = mine.totalListens <= 0
        val friendEmpty = friend.totalListens <= 0
        if (mineEmpty || friendEmpty) {
            return TasteMatchOutcome.InsufficientHistory(mineEmpty = mineEmpty, friendEmpty = friendEmpty)
        }
        return TasteMatchOutcome.Matched(compareDna(mine, friend))
    }

    /** Computes an offline compatibility score (`0..100%`) between two Taste DNA profiles. */
    fun compareDna(mine: TasteDnaProfile, friend: TasteDnaProfile): TasteMatchResult {
        val myMap = mine.topArtists.associate { it.name.lowercase() to it }
        val friendMap = friend.topArtists.associate { it.name.lowercase() to it }
        val allKeys = myMap.keys + friendMap.keys

        var overlapWeight = 0f
        var unionWeight = 0f
        val shared = mutableListOf<String>()
        val discoveries = mutableListOf<String>()

        for (key in allKeys) {
            val w1 = myMap[key]?.weight?.toFloat() ?: 0f
            val w2 = friendMap[key]?.weight?.toFloat() ?: 0f
            overlapWeight += min(w1, w2)
            unionWeight += kotlin.math.max(w1, w2)
            if (w1 > 0f && w2 > 0f) {
                shared += myMap[key]?.name ?: friendMap[key]?.name.orEmpty()
            } else if (w2 > 0f) {
                discoveries += friendMap[key]?.name.orEmpty()
            }
        }

        val artistSim = if (unionWeight > 0f) (overlapWeight / unionWeight) else 0.5f

        // Cosine similarity of the 4-quadrant listening clock
        val c1 = mine.clockQuadrants
        val c2 = friend.clockQuadrants
        var dot = 0.0
        var n1 = 0.0
        var n2 = 0.0
        for (i in 0 until min(c1.size, c2.size)) {
            dot += c1[i] * c2[i]
            n1 += c1[i] * c1[i]
            n2 += c2[i] * c2[i]
        }
        val clockSim = if (n1 > 0 && n2 > 0) (dot / (sqrt(n1) * sqrt(n2))).toFloat().coerceIn(0f, 1f) else 0.5f

        // Explorer + measured Tempo alignment (exclude missing or legacy unproven BPM from comparison)
        val explorerSim = 1f - (abs(mine.explorerScore - friend.explorerScore) / 100f).coerceIn(0f, 1f)
        val styleSim = if (mine.avgBpm != null && mine.bpmMeasured && friend.avgBpm != null && friend.bpmMeasured) {
            val bpmSim = 1f - (abs(mine.avgBpm - friend.avgBpm) / 60f).coerceIn(0f, 1f)
            explorerSim * 0.6f + bpmSim * 0.4f
        } else {
            explorerSim
        }

        val totalScore = ((artistSim * 0.55f + clockSim * 0.25f + styleSim * 0.20f) * 100f)
            .roundToInt()
            .coerceIn(0, 100)

        val headline = when {
            totalScore >= 82 -> MatchHeadline.SOULMATES
            totalScore >= 62 -> MatchHeadline.HIGH_SYNC
            totalScore >= 40 -> MatchHeadline.SHARED_GROOVE
            else -> MatchHeadline.FRESH_DISCOVERY
        }

        return TasteMatchResult(
            scorePercent = totalScore,
            artistOverlapPercent = (artistSim * 100f).roundToInt().coerceIn(0, 100),
            clockSimilarityPercent = (clockSim * 100f).roundToInt().coerceIn(0, 100),
            sharedArtists = shared.take(6),
            discoveriesFromFriend = discoveries.take(6),
            friendName = friend.nickname,
            headlineKey = headline,
        )
    }

    /** Persisted display nickname for Taste DNA cards. */
    fun savedNickname(context: Context): String =
        context.getSharedPreferences("taste_dna_prefs", Context.MODE_PRIVATE)
            .getString("nickname", "").orEmpty()

    fun saveNickname(context: Context, name: String) {
        val cleaned = truncateByCodePoints(sanitizeUnicode(name).trim(), MAX_NICKNAME_CODE_POINTS).trimEnd()
        context.getSharedPreferences("taste_dna_prefs", Context.MODE_PRIVATE)
            .edit().putString("nickname", cleaned).apply()
    }
}
