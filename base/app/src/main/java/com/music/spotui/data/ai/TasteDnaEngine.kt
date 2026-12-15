package com.music.spotui.data.ai

import android.content.Context
import com.music.spotui.data.local.ListenHistory
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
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
)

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
    private const val MAX_CODE_LENGTH = 1400
    private const val MAX_ARTISTS = 10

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
        val cleanName = nickname.trim().take(24).ifBlank { "Listener" }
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

        // 1) Top artists (case-insensitive merge, preserving most common casing)
        val artistCounts = LinkedHashMap<String, Pair<String, Int>>()
        for (listen in listens) {
            val candidates = listen.artists
                .flatMap { it.split(",") }
                .map { it.trim() }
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
            TasteArtistWeight(name = name.take(32), weight = scaledWeight)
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

    /** Encodes a compact, URL-safe, offline share code (`DSTDNA1:...`). */
    fun encode(profile: TasteDnaProfile): String {
        val artistsArr = JSONArray()
        profile.topArtists.take(MAX_ARTISTS).forEach { artist ->
            artistsArr.put(JSONArray().put(artist.name.take(32)).put(artist.weight.coerceIn(1, 100)))
        }
        val clockArr = JSONArray()
        val q = if (profile.clockQuadrants.size == 4) profile.clockQuadrants else listOf(25, 25, 25, 25)
        q.forEach { clockArr.put(it.coerceIn(0, 100)) }

        val jsonObj = JSONObject()
            .put("n", profile.nickname.take(24))
            .put("a", artistsArr)
            .put("c", clockArr)
            .put("e", profile.explorerScore.coerceIn(0, 100))
            .put("t", profile.totalListens.coerceAtLeast(0))
            .put("k", profile.archetype.take(32))
        profile.avgBpm?.let { jsonObj.put("b", it.coerceIn(40, 240)) }
        val json = jsonObj.toString()

        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(json.toByteArray(StandardCharsets.UTF_8))
        return "$CODE_PREFIX$encoded"
    }

    /** Decodes a friend's offline `DSTDNA1:...` code safely, returning null on invalid input. */
    fun decode(raw: String): TasteDnaProfile? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith(CODE_PREFIX) || trimmed.length > MAX_CODE_LENGTH) return null
        val payload = trimmed.removePrefix(CODE_PREFIX).trim()
        if (payload.isEmpty()) return null

        return runCatching {
            val bytes = Base64.getUrlDecoder().decode(payload)
            val o = JSONObject(String(bytes, StandardCharsets.UTF_8))
            val name = o.optString("n").trim().take(24).ifBlank { "Friend" }
            val aArr = o.optJSONArray("a") ?: JSONArray()
            val artists = buildList {
                for (i in 0 until min(aArr.length(), MAX_ARTISTS)) {
                    val pair = aArr.optJSONArray(i) ?: continue
                    val aName = pair.optString(0).trim().take(32)
                    val weight = pair.optInt(1, 50).coerceIn(1, 100)
                    if (aName.isNotEmpty()) add(TasteArtistWeight(aName, weight))
                }
            }
            val cArr = o.optJSONArray("c")
            val clock = if (cArr != null && cArr.length() == 4) {
                List(4) { i -> cArr.optInt(i, 25).coerceIn(0, 100) }
            } else {
                listOf(25, 25, 25, 25)
            }
            val explorer = o.optInt("e", 50).coerceIn(0, 100)
            val bpm = if (o.has("b") && !o.isNull("b")) {
                o.optInt("b", 0).takeIf { it in 40..240 }
            } else {
                null
            }
            val listens = o.optInt("t", 0).coerceAtLeast(0)
            val archetype = o.optString("k").trim().take(32).ifBlank { "Music Lover" }

            TasteDnaProfile(
                nickname = name,
                topArtists = artists,
                clockQuadrants = clock,
                explorerScore = explorer,
                avgBpm = bpm,
                totalListens = listens,
                archetype = archetype,
            )
        }.getOrNull()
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

        // Explorer + measured Tempo alignment (only include tempo when both profiles have real BPM data)
        val explorerSim = 1f - (abs(mine.explorerScore - friend.explorerScore) / 100f).coerceIn(0f, 1f)
        val styleSim = if (mine.avgBpm != null && friend.avgBpm != null) {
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
        context.getSharedPreferences("taste_dna_prefs", Context.MODE_PRIVATE)
            .edit().putString("nickname", name.trim().take(24)).apply()
    }
}
