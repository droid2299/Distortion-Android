package com.music.spotui.data.ai

import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.TrackIdentity
import com.music.spotui.data.local.spotifyId
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** Four daily time windows driving the shifting on-device Daylist. */
enum class DaySlot(val displayName: String) {
    MORNING("Morning"),
    AFTERNOON("Afternoon"),
    EVENING("Evening"),
    LATE_NIGHT("Late Night");

    companion object {
        fun ofHour(hour: Int): DaySlot = when (hour) {
            in 5..10 -> MORNING
            in 11..16 -> AFTERNOON
            in 17..21 -> EVENING
            else -> LATE_NIGHT
        }
    }
}

/** One track inside a generated Daily Mix or Daylist. */
data class DailyMixTrack(
    val key: String,
    val title: String,
    val artist: String,
    val artists: List<String>,
    val album: String,
    val coverUri: String,
    val spotifyTrackId: String,
    val source: ListenHistory.Source,
    val playCount: Int,
    val score: Double,
    val audio: AudioProfile? = null,
    val localTrack: LocalTrack? = null,
    val mediaUri: String = "",
    val mediaStoreId: Long? = null,
)

/** One generated on-device mix (either the shifting Daylist or Daily Mix 1..6). */
data class GeneratedMix(
    val id: String,
    val title: String,
    val subtitle: String,
    val reason: String,
    val isDaylist: Boolean,
    val tone: Int,
    val coverUri: String,
    val coverCollage: List<String>,
    val tracks: List<DailyMixTrack>,
    val avgBpm: Int?,
    val moodLabel: String?,
)

/** Complete set of on-device mixes built for the current day and time window. */
data class DailyMixSnapshot(
    val date: LocalDate,
    val slot: DaySlot,
    val isGuest: Boolean,
    val totalListens: Int,
    val daylist: GeneratedMix?,
    val dailyMixes: List<GeneratedMix>,
) {
    val allMixes: List<GeneratedMix>
        get() = listOfNotNull(daylist) + dailyMixes

    fun find(id: String): GeneratedMix? = allMixes.firstOrNull { it.id == id }
}

/**
 * Pure-Kotlin on-device ML taste clustering and time-of-day Daylist generator.
 *
 * Pipeline:
 * 1. Segments listening history into sessions (gap > 30 min) to learn artist co-occurrence edges.
 * 2. Scores tracks via log-scaled plays, completion strength, 21-day recency decay, and 3-hour anti-fatigue.
 * 3. Clusters artists into 2..6 distinct taste neighborhoods using co-occurrence + AutoMix [AudioProfile] cosine similarity.
 * 4. Builds a shifting Daylist using Bayesian time-of-day lift (`P(track | slot) / P(track)`) + weekday/weekend priors.
 * 5. Sequences tracks to avoid back-to-back same-artist runs and favor smooth BPM/harmonic transitions.
 */
object DailyMixEngine {
    private const val SESSION_GAP_MS = 30 * 60_000L
    private const val RECENCY_HALF_LIFE_DAYS = 21.0
    private const val FATIGUE_WINDOW_MS = 3 * 3_600_000L
    private const val DAY_MS = 86_400_000.0
    private const val MAX_TRACKS_PER_MIX = 25
    private const val MIN_TRACKS_FOR_DAYLIST = 3
    private const val MIN_TRACKS_FOR_CLUSTERS = 6
    private const val MAX_DAILY_MIXES = 6

    fun generate(
        listens: List<ListenHistory.Listen>,
        isGuest: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        featureLookup: (trackKey: String, spotifyTrackId: String, localTrack: LocalTrack?) -> AudioProfile? = { _, _, _ -> null },
        guestSupplement: List<LocalTrack> = emptyList(),
        copyEngine: OnDeviceCopyEngine = LocalInsightCopyEngine,
        identityContext: TrackIdentity.ResolutionContext = TrackIdentity.ResolutionContext(localTracks = guestSupplement),
    ): DailyMixSnapshot {
        val zonedNow = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = zonedNow.toLocalDate()
        val currentSlot = DaySlot.ofHour(zonedNow.hour)
        val isWeekend = zonedNow.dayOfWeek == DayOfWeek.SATURDAY || zonedNow.dayOfWeek == DayOfWeek.SUNDAY

        // Group listens by canonical recording identity so playlist occurrences, MediaStore plays,
        // and Spotify/download listens of the same recording unify cleanly without inferring by title.
        val grouped = LinkedHashMap<String, MutableList<ListenHistory.Listen>>()
        val normalizedByCanonical = LinkedHashMap<String, TrackIdentity.NormalizedListenIdentity>()
        for (listen in listens) {
            if (listen.title.isBlank()) continue
            val norm = TrackIdentity.normalizeListen(listen, identityContext)
            grouped.getOrPut(norm.canonicalKey) { mutableListOf() }.add(listen)
            val prev = normalizedByCanonical[norm.canonicalKey]
            if (prev == null || (prev.mediaUri.isBlank() && norm.mediaUri.isNotBlank()) || (prev.mediaStoreId == null && norm.mediaStoreId != null)) {
                normalizedByCanonical[norm.canonicalKey] = norm
            }
        }

        // In Guest mode, if ListenHistory is still sparse (< 6 distinct tracks), fold in recent LocalTracks
        // so signed-out users immediately see playable on-device mixes from their recent sessions.
        if (isGuest && grouped.size < MIN_TRACKS_FOR_CLUSTERS && guestSupplement.isNotEmpty()) {
            guestSupplement.forEachIndexed { idx, track ->
                val rawUri = runCatching { track.uri.toString() }.getOrDefault("")
                if (!identityContext.hasAudioPermission && TrackIdentity.requiresAudioPermission(rawUri)) return@forEachIndexed
                val spId = TrackIdentity.spotifyIdFromUri(rawUri)
                val synthetic = ListenHistory.Listen(
                    atMs = nowMs - (idx + 1) * 4 * 3_600_000L,
                    key = "local:${track.id}",
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    cover = track.artUri.toString(),
                    playedMs = track.durationMs.coerceAtLeast(120_000L),
                    source = if (track.uri.scheme == "file") ListenHistory.Source.DOWNLOAD else ListenHistory.Source.LOCAL,
                    artists = listOf(track.artist.substringBefore(",").trim()).filter { it.isNotBlank() },
                    spotifyTrackId = spId,
                    mediaUri = TrackIdentity.mediaUriOf(track),
                    mediaStoreId = TrackIdentity.mediaStoreIdOf(track),
                )
                val norm = TrackIdentity.normalizeListen(synthetic, identityContext)
                if (!grouped.containsKey(norm.canonicalKey)) {
                    grouped[norm.canonicalKey] = mutableListOf(synthetic)
                    normalizedByCanonical[norm.canonicalKey] = norm
                }
            }
        }

        if (grouped.size < MIN_TRACKS_FOR_DAYLIST) {
            return DailyMixSnapshot(
                date = today,
                slot = currentSlot,
                isGuest = isGuest,
                totalListens = listens.size,
                daylist = null,
                dailyMixes = emptyList(),
            )
        }

        // Build per-track profiles & affinity scores.
        val trackProfiles = grouped.entries.map { (canonical, events) ->
            val latest = events.maxBy { it.atMs }
            val norm = normalizedByCanonical[canonical] ?: TrackIdentity.normalizeListen(latest, identityContext)
            val spId = events.firstNotNullOfOrNull { it.spotifyId().takeIf(String::isNotBlank) }
                ?: norm.spotifyTrackId
            val resolvedUri = events.lastOrNull { it.mediaUri.isNotBlank() }?.mediaUri?.let(TrackIdentity::normalizeMediaUri)
                ?.takeIf { it.isNotBlank() } ?: norm.mediaUri
            val resolvedMsId = events.lastOrNull { it.mediaStoreId != null }?.mediaStoreId ?: norm.mediaStoreId
            val local = TrackIdentity.resolveLocalTrack(
                key = if (norm.ambiguousLegacyHash) latest.key else canonical,
                mediaUri = resolvedUri,
                mediaStoreId = resolvedMsId,
                spotifyTrackId = spId,
                ctx = identityContext,
            )
            val audio = featureLookup(canonical, spId, local)
            val cover = events.lastOrNull { it.cover.isNotBlank() }?.cover ?: local?.artUri?.toString().orEmpty()
            val primaryArtists = latest.artists.filter { it.isNotBlank() }.ifEmpty {
                listOf(latest.artist.substringBefore(",").trim()).filter { it.isNotBlank() }
            }
            val score = scoreTrack(events, nowMs)
            TrackCandidate(
                track = DailyMixTrack(
                    key = canonical,
                    title = latest.title,
                    artist = latest.artist,
                    artists = primaryArtists,
                    album = latest.album,
                    coverUri = cover,
                    spotifyTrackId = spId,
                    source = latest.source,
                    playCount = events.size,
                    score = score,
                    audio = audio,
                    localTrack = local,
                    mediaUri = resolvedUri.ifBlank { local?.let(TrackIdentity::mediaUriOf).orEmpty() },
                    mediaStoreId = resolvedMsId ?: local?.let(TrackIdentity::mediaStoreIdOf),
                ),
                events = events,
                primaryArtist = primaryArtists.firstOrNull()?.lowercase().orEmpty(),
            )
        }

        val daySeed = today.toEpochDay() * 31L + currentSlot.ordinal + if (isGuest) 997L else 0L

        // 1. Build Time-of-Day Daylist using Bayesian slot lift + weekday/weekend weighting.
        val daylist = buildDaylist(
            candidates = trackProfiles,
            slot = currentSlot,
            isWeekend = isWeekend,
            zone = zone,
            seed = daySeed,
            copyEngine = copyEngine,
        )

        // 2. Build Daily Mix 1..6 via session co-occurrence + audio feature clustering.
        val dailyMixes = if (trackProfiles.size >= MIN_TRACKS_FOR_CLUSTERS) {
            buildDailyMixes(
                listens = listens,
                candidates = trackProfiles,
                slot = currentSlot,
                daySeed = today.toEpochDay() + if (isGuest) 131L else 0L,
                copyEngine = copyEngine,
            )
        } else {
            emptyList()
        }

        return DailyMixSnapshot(
            date = today,
            slot = currentSlot,
            isGuest = isGuest,
            totalListens = listens.size,
            daylist = daylist,
            dailyMixes = dailyMixes,
        )
    }

    private data class TrackCandidate(
        val track: DailyMixTrack,
        val events: List<ListenHistory.Listen>,
        val primaryArtist: String,
    )

    internal fun canonicalTrackKey(
        listen: ListenHistory.Listen,
        identityContext: TrackIdentity.ResolutionContext = TrackIdentity.ResolutionContext.EMPTY,
    ): String = TrackIdentity.canonicalRecordingKey(listen, identityContext)

    private fun scoreTrack(events: List<ListenHistory.Listen>, nowMs: Long): Double {
        var recencyWeighted = 0.0
        var recentlyPlayedPenalty = 1.0
        val decayLambda = ln(2.0) / RECENCY_HALF_LIFE_DAYS
        for (event in events) {
            val ageDays = ((nowMs - event.atMs).coerceAtLeast(0L)) / DAY_MS
            val completion = (event.playedMs.toDouble() / 180_000.0).coerceIn(0.35, 1.35)
            recencyWeighted += completion * exp(-decayLambda * ageDays)
            if (nowMs - event.atMs in 0..FATIGUE_WINDOW_MS) {
                recentlyPlayedPenalty = 0.65
            }
        }
        val familiarity = ln(1.0 + events.size)
        return (recencyWeighted + 0.5 * familiarity) * recentlyPlayedPenalty
    }

    private fun buildDaylist(
        candidates: List<TrackCandidate>,
        slot: DaySlot,
        isWeekend: Boolean,
        zone: ZoneId,
        seed: Long,
        copyEngine: OnDeviceCopyEngine,
    ): GeneratedMix {
        val rng = Random(seed)
        val totalSlotListens = candidates.sumOf { c ->
            c.events.count { DaySlot.ofHour(Instant.ofEpochMilli(it.atMs).atZone(zone).hour) == slot }
        }.coerceAtLeast(1)
        val totalListens = candidates.sumOf { it.events.size }.coerceAtLeast(1)
        val slotPrior = totalSlotListens.toDouble() / totalListens.toDouble()

        val scored = candidates.map { c ->
            var slotCount = 0
            var weekendMatch = 0
            for (ev in c.events) {
                val z = Instant.ofEpochMilli(ev.atMs).atZone(zone)
                if (DaySlot.ofHour(z.hour) == slot) slotCount++
                val evWeekend = z.dayOfWeek == DayOfWeek.SATURDAY || z.dayOfWeek == DayOfWeek.SUNDAY
                if (evWeekend == isWeekend) weekendMatch++
            }
            // Laplace-smoothed Bayesian lift for this time slot.
            val trackSlotProb = (slotCount + 0.5) / (c.events.size + 2.0)
            val lift = (trackSlotProb / slotPrior.coerceAtLeast(0.1)).coerceIn(0.4, 3.0)
            val weekendBoost = 1.0 + 0.2 * (weekendMatch.toDouble() / c.events.size.coerceAtLeast(1))
            val jitter = 0.92 + rng.nextDouble() * 0.16
            c.track.copy(score = c.track.score * lift * weekendBoost * jitter)
        }.sortedByDescending { it.score }

        val sequenced = sequenceTracks(scored.take(MAX_TRACKS_PER_MIX * 2), MAX_TRACKS_PER_MIX)
        val (avgBpm, moodLabel) = summarizeAudioMood(sequenced)
        val topArtists = topArtistsOf(sequenced)
        val covers = sequenced.map { it.coverUri }.filter { it.isNotBlank() }.distinct().take(4)
        val slotPlays = candidates.sumOf { c ->
            c.events.count { DaySlot.ofHour(Instant.ofEpochMilli(it.atMs).atZone(zone).hour) == slot }
        }
        val title = copyEngine.daylistTitle(slot, isWeekend, moodLabel, topArtists.firstOrNull())
        val subtitle = copyEngine.daylistSubtitle(slot, topArtists, avgBpm)
        val reason = copyEngine.mixReasonSummary(
            isDaylist = true,
            slot = slot,
            listenCount = if (slotPlays > 0) slotPlays else candidates.sumOf { it.events.size },
            avgBpm = avgBpm,
            moodLabel = moodLabel,
        )
        return GeneratedMix(
            id = "daylist",
            title = title,
            subtitle = subtitle,
            reason = reason,
            isDaylist = true,
            tone = abs((slot.ordinal * 31) + (if (isWeekend) 5 else 0)),
            coverUri = covers.firstOrNull().orEmpty(),
            coverCollage = covers,
            tracks = sequenced,
            avgBpm = avgBpm,
            moodLabel = moodLabel,
        )
    }

    private fun buildDailyMixes(
        listens: List<ListenHistory.Listen>,
        candidates: List<TrackCandidate>,
        slot: DaySlot,
        daySeed: Long,
        copyEngine: OnDeviceCopyEngine,
    ): List<GeneratedMix> {
        // 1. Build bounded artist co-occurrence weights from listening sessions (gap <= 30 min).
        // Uses a fixed sliding neighbor window so marathon diverse sessions stay O(N * W) instead
        // of growing quadratically with distinct artist count.
        val sortedListens = listens.filter { it.title.isNotBlank() }.sortedBy { it.atMs }
        val coOccurrence = HashMap<Pair<String, String>, Double>()
        val recentSessionArtists = ArrayDeque<String>()
        val windowSize = 8
        var lastAt = Long.MIN_VALUE

        for (ev in sortedListens) {
            if (lastAt != Long.MIN_VALUE && ev.atMs - lastAt > SESSION_GAP_MS) {
                recentSessionArtists.clear()
            }
            val artist = (ev.artists.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: ev.artist.substringBefore(",").trim()).lowercase()
            if (artist.isNotBlank()) {
                val pairWeight = 1.0 / ln(2.0 + recentSessionArtists.size)
                for (other in recentSessionArtists) {
                    if (other == artist) continue
                    val a = minOf(artist, other)
                    val b = maxOf(artist, other)
                    coOccurrence[a to b] = (coOccurrence[a to b] ?: 0.0) + pairWeight
                }
                recentSessionArtists.remove(artist)
                recentSessionArtists.addLast(artist)
                if (recentSessionArtists.size > windowSize) recentSessionArtists.removeFirst()
            }
            lastAt = ev.atMs
        }

        // 2. Group track candidates by primary artist & compute each artist's mean audio profile.
        val byArtist = candidates
            .groupBy { it.primaryArtist.ifBlank { "unknown:${it.track.key}" } }
            .entries
            .sortedByDescending { (_, items) -> items.sumOf { it.track.score } }

        val artistAudio = byArtist.associate { (artist, items) ->
            artist to averageAudioProfile(items.mapNotNull { it.track.audio })
        }

        // Determine number of clusters k in [2..6] based on artist diversity & track count.
        val targetK = when {
            byArtist.size >= 14 && candidates.size >= 24 -> 6
            byArtist.size >= 10 && candidates.size >= 18 -> 5
            byArtist.size >= 7 && candidates.size >= 14 -> 4
            byArtist.size >= 4 && candidates.size >= 9 -> 3
            else -> 2
        }.coerceAtMost(min(MAX_DAILY_MIXES, byArtist.size.coerceAtLeast(1)))

        if (targetK < 2) return emptyList()

        // 3. Pick well-separated seed artists (greedy farthest-first over similarity graph).
        fun artistSimilarity(a: String, b: String): Double {
            if (a == b) return 1.0
            val pair = if (a < b) a to b else b to a
            val co = coOccurrence[pair] ?: 0.0
            val coNorm = (1.0 - exp(-co / 2.5)).coerceIn(0.0, 1.0)
            val aa = artistAudio[a]
            val ab = artistAudio[b]
            val audioSim = if (aa != null && ab != null) AudioProfile.cosineSimilarity(aa, ab) else 0.0
            return when {
                aa != null && ab != null -> 0.65 * coNorm + 0.35 * audioSim
                else -> coNorm
            }
        }

        val allArtistKeys = byArtist.map { it.key }
        val seeds = mutableListOf(allArtistKeys.first())
        val topPool = allArtistKeys.take((targetK * 4).coerceAtMost(allArtistKeys.size))
        while (seeds.size < targetK) {
            val next = topPool
                .filterNot { it in seeds }
                .minByOrNull { candidate -> seeds.maxOf { s -> artistSimilarity(candidate, s) } }
                ?: break
            seeds += next
        }

        // 4. Assign every artist to its highest-affinity cluster (balancing ties deterministically).
        val clusters = Array(seeds.size) { mutableListOf<TrackCandidate>() }
        val clusterArtists = Array(seeds.size) { mutableListOf<String>() }
        seeds.forEachIndexed { idx, seedArtist ->
            clusterArtists[idx] += seedArtist
        }

        val artistMap = byArtist.associate { it.key to it.value }
        for ((artistKey, items) in byArtist) {
            val seedIdx = seeds.indexOf(artistKey)
            val targetIdx = if (seedIdx >= 0) {
                seedIdx
            } else {
                var bestIdx = 0
                var bestScore = -1.0
                for (cIdx in seeds.indices) {
                    val sim = clusterArtists[cIdx].maxOf { member -> artistSimilarity(artistKey, member) }
                    // Mild balance penalty so one giant cluster doesn't swallow every unrelated artist.
                    val sizePenalty = clusters[cIdx].size * 0.015
                    val adjusted = sim - sizePenalty
                    if (adjusted > bestScore) {
                        bestScore = adjusted
                        bestIdx = cIdx
                    }
                }
                clusterArtists[bestIdx] += artistKey
                bestIdx
            }
            clusters[targetIdx].addAll(items)
        }

        // 4b. Fold undersized clusters (< 3 tracks) into their highest-affinity sibling so no top artist is dropped.
        val activeIndices = clusters.indices.toMutableList()
        while (activeIndices.size > 1) {
            val tiny = activeIndices.firstOrNull { clusters[it].size < 3 } ?: break
            activeIndices.remove(tiny)
            val tinyArtists = clusterArtists[tiny]
            val target = activeIndices.maxByOrNull { sib ->
                tinyArtists.maxOfOrNull { a -> clusterArtists[sib].maxOfOrNull { b -> artistSimilarity(a, b) } ?: 0.0 } ?: 0.0
            } ?: activeIndices.first()
            clusters[target].addAll(clusters[tiny])
            clusterArtists[target].addAll(tinyArtists)
            clusters[tiny].clear()
        }

        // 5. Turn non-empty clusters with >= 3 tracks into sequenced Daily Mixes.
        val rng = Random(daySeed)
        val mixes = mutableListOf<GeneratedMix>()
        var mixNumber = 1
        for (cIdx in activeIndices) {
            val pool = clusters[cIdx]
            if (pool.size < 3) continue
            val jittered = pool.map { c ->
                c.track.copy(score = c.track.score * (0.93 + rng.nextDouble() * 0.14))
            }.sortedByDescending { it.score }
            val tracks = sequenceTracks(jittered, MAX_TRACKS_PER_MIX)
            val (avgBpm, moodLabel) = summarizeAudioMood(tracks)
            val topArtists = topArtistsOf(tracks)
            val covers = tracks.map { it.coverUri }.filter { it.isNotBlank() }.distinct().take(4)
            val listenSum = pool.sumOf { it.events.size }
            mixes += GeneratedMix(
                id = "daily-mix-$mixNumber",
                title = "Daily Mix $mixNumber",
                subtitle = copyEngine.dailyMixSubtitle(topArtists),
                reason = copyEngine.mixReasonSummary(
                    isDaylist = false,
                    slot = slot,
                    listenCount = listenSum,
                    avgBpm = avgBpm,
                    moodLabel = moodLabel,
                ),
                isDaylist = false,
                tone = mixNumber * 17 + abs(topArtists.firstOrNull().orEmpty().hashCode() % 11),
                coverUri = covers.firstOrNull().orEmpty(),
                coverCollage = covers,
                tracks = tracks,
                avgBpm = avgBpm,
                moodLabel = moodLabel,
            )
            mixNumber++
        }
        return mixes
    }

    /**
     * Sequences tracks greedily to prevent back-to-back same-artist repeats while preserving
     * affinity ranking and preferring smooth BPM/harmonic transitions when [AudioProfile] exists.
     */
    internal fun sequenceTracks(ranked: List<DailyMixTrack>, limit: Int): List<DailyMixTrack> {
        if (ranked.size <= 1) return ranked.take(limit)
        val remaining = ranked.toMutableList()
        val ordered = ArrayList<DailyMixTrack>(min(limit, ranked.size))
        ordered += remaining.removeAt(0)

        while (ordered.size < limit && remaining.isNotEmpty()) {
            val prev = ordered.last()
            val prevArtist = prev.artists.firstOrNull()?.lowercase() ?: prev.artist.lowercase()
            val windowSize = min(remaining.size, 8)
            var bestIdx = 0
            var bestValue = Double.NEGATIVE_INFINITY
            for (i in 0 until windowSize) {
                val cand = remaining[i]
                val candArtist = cand.artists.firstOrNull()?.lowercase() ?: cand.artist.lowercase()
                val sameArtistPenalty = if (candArtist.isNotBlank() && candArtist == prevArtist) -10.0 else 0.0
                val flowBonus = if (prev.audio != null && cand.audio != null) {
                    val bpmDiff = abs(prev.audio.bpm - cand.audio.bpm)
                    val bpmCompat = (1.0 - (bpmDiff / 45.0).coerceIn(0.0, 1.0)) * 0.45
                    val sim = AudioProfile.cosineSimilarity(prev.audio, cand.audio) * 0.35
                    bpmCompat + sim
                } else 0.0
                val rankKeep = (windowSize - i) * 0.08
                val total = sameArtistPenalty + flowBonus + rankKeep
                if (total > bestValue) {
                    bestValue = total
                    bestIdx = i
                }
            }
            ordered += remaining.removeAt(bestIdx)
        }
        return ordered
    }

    private fun topArtistsOf(tracks: List<DailyMixTrack>): List<String> {
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        for (track in tracks) {
            val raw = track.artists.ifEmpty { listOf(track.artist) }
            val names = raw.flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
            for (name in names) {
                val key = name.lowercase()
                val prev = counts[key]
                counts[key] = (prev?.first ?: name) to ((prev?.second ?: 0) + 1)
            }
        }
        return counts.values
            .sortedByDescending { it.second }
            .map { it.first }
            .take(3)
    }

    private fun averageAudioProfile(profiles: List<AudioProfile>): AudioProfile? {
        if (profiles.isEmpty()) return null
        val n = profiles.size.toDouble()
        val avgBpm = profiles.sumOf { it.bpm } / n
        val avgLoud = profiles.sumOf { it.loudnessDb } / n
        val avgBass = (profiles.sumOf { it.bassEnergy.toDouble() } / n).toFloat()
        val avgBright = (profiles.sumOf { it.brightness.toDouble() } / n).toFloat()
        val avgVocal = (profiles.sumOf { it.vocalDensity.toDouble() } / n).toFloat()
        val majorCount = profiles.count { it.isMajor }
        val minorCount = profiles.count { it.isMinor }
        val key = when {
            majorCount > minorCount -> 0
            minorCount > majorCount -> 21
            else -> -1
        }
        return AudioProfile(
            bpm = avgBpm,
            key = key,
            loudnessDb = avgLoud,
            bassEnergy = avgBass,
            brightness = avgBright,
            vocalDensity = avgVocal,
            steady = profiles.count { it.steady } * 2 >= profiles.size,
        )
    }

    internal fun summarizeAudioMood(tracks: List<DailyMixTrack>): Pair<Int?, String?> {
        val analyzed = tracks.mapNotNull { it.audio }
        if (analyzed.size < 2) return null to null
        val avg = averageAudioProfile(analyzed) ?: return null to null
        val bpm = avg.bpm.roundToInt()
        val label = when {
            avg.energy >= 0.68f && avg.bpm >= 118.0 -> "High-Energy"
            avg.energy >= 0.60f && avg.isMajor -> "Upbeat"
            avg.energy <= 0.40f && avg.vocalDensity < 0.35f -> "Ambient"
            avg.energy <= 0.46f && avg.isMinor -> "Melancholy"
            avg.energy <= 0.48f -> "Chill"
            avg.isMinor -> "Moody"
            avg.brightness >= 0.62f -> "Bright"
            else -> "Groovy"
        }
        return bpm to label
    }
}
