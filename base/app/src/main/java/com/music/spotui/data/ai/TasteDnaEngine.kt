package com.music.spotui.data.ai

import android.content.Context
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.TrackIdentity
import com.music.spotui.data.offline.OfflineStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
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
    /** Number of listens that contributed a real measured tempo from cached acoustic analysis (BUG-032). */
    val measuredBpmListens: Int = 0,
)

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

/**
 * Session identity for Taste DNA UI & cache isolation (BUG-028).
 * Any change in guest mode, account owner, or session generation invalidates cached profiles,
 * pending QR renders, and displayed match results.
 */
data class TasteDnaSessionKey(
    val isGuest: Boolean,
    val ownerKey: String,
    val sessionGeneration: Long,
)

/**
 * Revision-scoped cache key for on-device Taste DNA loading (BUG-028).
 * History is loaded once per `(sessionKey, historyRevision)` off the main thread.
 */
data class TasteDnaLoadKey(
    val sessionKey: TasteDnaSessionKey,
    val historyRevision: Long,
    val hasAudioPermission: Boolean = true,
)

object TasteDnaEngine {
    const val CODE_PREFIX = "DSTDNA1:"
    const val MAX_CODE_LENGTH = 1400
    private const val MAX_ARTISTS = 10
    private const val MAX_NICKNAME_CODE_POINTS = 24
    private const val MAX_ARCHETYPE_CODE_POINTS = 32

    private val cacheLock = Any()
    private var cacheEpoch = 0L
    private var cachedLoadKey: TasteDnaLoadKey? = null
    private var cachedBaseProfile: TasteDnaProfile? = null

    fun cachedFor(key: TasteDnaLoadKey): TasteDnaProfile? = synchronized(cacheLock) {
        if (cachedLoadKey == key) cachedBaseProfile else null
    }

    fun clearSessionCache() = synchronized(cacheLock) {
        cacheEpoch++
        cachedLoadKey = null
        cachedBaseProfile = null
    }

    /**
     * Copies only [TasteDnaProfile.nickname] without reloading history or re-aggregating listens (BUG-028).
     */
    fun withNickname(
        profile: TasteDnaProfile,
        nickname: String,
        isGuest: Boolean,
    ): TasteDnaProfile {
        val fallback = if (isGuest) "Guest Listener" else "Distortion Listener"
        val clean = cleanBoundedText(nickname, MAX_NICKNAME_CODE_POINTS, fallback)
        return if (profile.nickname == clean) profile else profile.copy(nickname = clean)
    }

    /**
     * Builds the canonical ID -> accessible [LocalTrack] resolution context ONCE on IO (BUG-032).
     * Respects current audio permission so revoked `content://` tracks never leak cached BPM.
     */
    internal suspend fun buildResolutionContext(
        context: Context,
        isGuest: Boolean,
        hasAudioPermission: Boolean = LocalMusic.hasPermission(context),
    ): TrackIdentity.ResolutionContext {
        runCatching { LocalPlaylists.init(context) }
        val locals = buildList {
            if (hasAudioPermission) {
                runCatching { addAll(LocalMusic.tracks(context)) }
            }
            if (isGuest) addAll(GuestListening.recent.value)
            runCatching { addAll(OfflineStore.list().map(OfflineStore::toLocalTrack)) }
        }
        return TrackIdentity.ResolutionContext(
            localTracks = locals,
            playlistItems = runCatching {
                LocalPlaylists.allItemsSnapshot(includeAdditions = !isGuest)
            }.getOrDefault(emptyList()),
            hasAudioPermission = hasAudioPermission,
        )
    }

    /**
     * Loads listen history and builds the local canonical-ID map once per [key] on [ioDispatcher],
     * then aggregates Taste DNA on [computeDispatcher] so neither disk I/O nor aggregation ever runs
     * on the main thread (BUG-028, BUG-032).
     */
    suspend fun loadForSession(
        key: TasteDnaLoadKey,
        context: Context? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
        historyLoader: suspend (Boolean) -> List<ListenHistory.Listen> = { guest ->
            runCatching { if (guest) ListenHistory.allGuest() else ListenHistory.all() }.getOrDefault(emptyList())
        },
        resolutionContextLoader: (suspend (Boolean, Boolean) -> TrackIdentity.ResolutionContext)? =
            context?.let { ctx ->
                { guest, hasPerm -> buildResolutionContext(ctx, guest, hasPerm) }
            },
        featureLookup: ((String, String) -> AudioProfile?)? = null,
        resolvedFeatureLookup: ((ListenHistory.Listen, LocalTrack?) -> AudioProfile?)? = null,
    ): TasteDnaProfile {
        val startEpoch = synchronized(cacheLock) {
            if (cachedLoadKey == key) cachedBaseProfile?.let { return it }
            cacheEpoch
        }
        currentCoroutineContext().ensureActive()
        val (listens, resolutionCtx) = withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val loadedListens = historyLoader(key.sessionKey.isGuest)
            currentCoroutineContext().ensureActive()
            val ctxMap = resolutionContextLoader?.invoke(key.sessionKey.isGuest, key.hasAudioPermission)
            loadedListens to ctxMap
        }
        currentCoroutineContext().ensureActive()
        val defaultName = if (key.sessionKey.isGuest) "Guest Listener" else "Distortion Listener"
        val profile = withContext(computeDispatcher) {
            currentCoroutineContext().ensureActive()
            computeDna(
                listens = listens,
                nickname = defaultName,
                zoneId = zoneId,
                featureLookup = featureLookup ?: { trackKey, spotifyId ->
                    LocalAudioFeatureIndex.lookup(trackKey = trackKey, spotifyTrackId = spotifyId)
                },
                resolutionContext = resolutionCtx,
                resolvedFeatureLookup = resolvedFeatureLookup,
            )
        }
        currentCoroutineContext().ensureActive()
        synchronized(cacheLock) {
            if (cacheEpoch == startEpoch) {
                cachedLoadKey = key
                cachedBaseProfile = profile
            }
        }
        return profile
    }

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
        resolutionContext: TrackIdentity.ResolutionContext? = null,
        resolvedFeatureLookup: ((ListenHistory.Listen, LocalTrack?) -> AudioProfile?)? = null,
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

        // 4) Real play-weighted average BPM from on-device AutoMix cached analysis (BUG-032).
        // Resolves local URIs through canonical TrackIdentity once per key, excludes ambiguous
        // legacy hashes and unsupported BPM values, and never invents BPM after permission revocation.
        var bpmSum = 0.0
        var bpmCount = 0
        val resolvedTrackCache = if (resolutionContext != null) HashMap<String, LocalTrack?>() else null
        for (listen in listens) {
            val measured: AudioProfile? = if (resolutionContext != null) {
                val norm = TrackIdentity.normalizeListen(listen, resolutionContext)
                if (norm.ambiguousLegacyHash) {
                    null
                } else {
                    val resolvedTrack = resolvedTrackCache!!.getOrPut(
                        "${listen.key}\u0000${listen.mediaUri}\u0000${listen.mediaStoreId ?: ""}\u0000${norm.spotifyTrackId}",
                    ) {
                        TrackIdentity.resolveLocalTrack(
                            key = listen.key,
                            mediaUri = listen.mediaUri,
                            mediaStoreId = listen.mediaStoreId,
                            spotifyTrackId = norm.spotifyTrackId,
                            ctx = resolutionContext,
                        )
                    }
                    if (resolvedTrack == null && norm.spotifyTrackId.isBlank()) {
                        null
                    } else if (resolvedFeatureLookup != null) {
                        runCatching { resolvedFeatureLookup(listen, resolvedTrack) }.getOrNull()
                    } else {
                        runCatching {
                            LocalAudioFeatureIndex.lookup(
                                trackKey = norm.canonicalKey,
                                spotifyTrackId = norm.spotifyTrackId,
                                localTrack = resolvedTrack,
                            )
                        }.getOrNull()
                    }
                }
            } else if (resolvedFeatureLookup != null) {
                runCatching { resolvedFeatureLookup(listen, null) }.getOrNull()
            } else {
                runCatching { featureLookup(listen.key, listen.spotifyTrackId) }.getOrNull()
            }
            val bpm = measured?.measuredBpm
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
            measuredBpmListens = bpmCount,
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

        val clock = if (profile.clockQuadrants.size == 4) {
            profile.clockQuadrants.map { it.coerceIn(0, 100) }
        } else {
            listOf(25, 25, 25, 25)
        }
        val explorer = profile.explorerScore.coerceIn(0, 100)
        val totalListens = profile.totalListens.coerceAtLeast(0)
        val bpm = profile.avgBpm?.coerceIn(40, 240)

        // Never silently truncate artist identities; sanitize lone surrogates and keep up to MAX_ARTISTS.
        val allCandidateArtists = profile.topArtists
            .mapNotNull { artist ->
                val clean = sanitizeUnicode(artist.name).trim()
                if (clean.isEmpty()) null else TasteArtistWeight(clean, artist.weight.coerceIn(1, 100))
            }
            .take(MAX_ARTISTS)
        val overflowArtists = (profile.topArtists.count { sanitizeUnicode(it.name).trim().isNotEmpty() } - allCandidateArtists.size)
            .coerceAtLeast(0)

        fun serialize(nick: String, arch: String, artists: List<TasteArtistWeight>): String {
            val artistsArr = JSONArray()
            artists.forEach { artist ->
                artistsArr.put(JSONArray().put(artist.name).put(artist.weight))
            }
            val clockArr = JSONArray()
            clock.forEach { clockArr.put(it) }
            val jsonObj = JSONObject()
                .put("n", nick)
                .put("a", artistsArr)
                .put("c", clockArr)
                .put("e", explorer)
                .put("t", totalListens)
                .put("k", arch)
            bpm?.let { jsonObj.put("b", it) }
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

    /** Decodes a friend's offline `DSTDNA1:...` code safely, returning null on invalid input. */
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
            val name = cleanBoundedText(o.optString("n"), MAX_NICKNAME_CODE_POINTS, "Friend")
            val aArr = o.optJSONArray("a") ?: JSONArray()
            val artists = buildList {
                for (i in 0 until min(aArr.length(), MAX_ARTISTS)) {
                    val pair = aArr.optJSONArray(i) ?: continue
                    val aName = sanitizeUnicode(pair.optString(0)).trim()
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
            val archetype = cleanBoundedText(o.optString("k"), MAX_ARCHETYPE_CODE_POINTS, "Music Lover")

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
        val cleaned = truncateByCodePoints(sanitizeUnicode(name).trim(), MAX_NICKNAME_CODE_POINTS).trimEnd()
        context.getSharedPreferences("taste_dna_prefs", Context.MODE_PRIVATE)
            .edit().putString("nickname", cleaned).apply()
    }
}
