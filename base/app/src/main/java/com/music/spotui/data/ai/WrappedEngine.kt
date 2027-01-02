package com.music.spotui.data.ai

import android.content.Context
import android.net.Uri
import app.myspoti.automix.TrackAnalysis
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.TrackIdentity
import com.music.spotui.data.local.spotifyId
import com.music.spotui.data.offline.OfflineStore
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

enum class WrappedPeriod(val days: Long?, val shortLabel: String, val displayLabel: String) {
    WEEK(7L, "7D", "Last 7 Days"),
    MONTH(30L, "30D", "This Month"),
    YEAR(365L, "1Y", "This Year"),
    ALL_TIME(null, "All", "All Time"),
}

enum class ListeningPersona(val title: String, val tagline: String) {
    NIGHT_OWL("The Night Owl", "Your best music happens after everyone else goes quiet."),
    EARLY_BIRD("The Early Bird", "You set the tone of the day before noon even hits."),
    LOYAL_DEVOTEE("The Loyal Devotee", "When you find an artist you love, you go all in."),
    EXPLORER("The Explorer", "Always chasing the next sound, rarely playing the same lane twice."),
    MARATHONER("The Marathoner", "Once you hit play, you settle in for the long haul."),
    RHYTHM_ARCHITECT("The Rhythm Architect", "Balanced, intentional listening built around your own flow."),
}

data class WrappedRankItem(
    val key: String,
    val name: String,
    val subtitle: String,
    val coverUri: String,
    val count: Int,
    val minutes: Long,
    val spotifyTrackId: String = "",
    val source: ListenHistory.Source = ListenHistory.Source.SPOTIFY,
    val mediaUri: String = "",
    val mediaStoreId: Long? = null,
)

data class WrappedAudioAura(
    val analyzedCount: Int,
    val medianBpm: Int?,
    val majorSharePercent: Int?,
    val avgEnergyPercent: Int?,
    val avgVocalPercent: Int?,
    val label: String,
    val description: String,
    /** Four ARGB colors driving the animated MeshGradient & share card. */
    val colors: List<Long>,
)

data class WrappedTrackAudio(
    val bpm: Double,
    val key: Int,
    val loudnessDb: Double,
    val bassEnergy: Float,
    val vocalDensity: Float,
) {
    val isMajor: Boolean get() = key in 0..11
    val isMinor: Boolean get() = key in 12..23
    val energy: Float
        get() {
            val loudNorm = ((loudnessDb + 24.0) / 20.0).toFloat().coerceIn(0f, 1f)
            val bpmNorm = ((bpm - 65.0) / 95.0).toFloat().coerceIn(0f, 1f)
            return (0.45f * loudNorm + 0.35f * bpmNorm + 0.20f * bassEnergy).coerceIn(0f, 1f)
        }

    companion object {
        fun fromAnalysis(a: TrackAnalysis): WrappedTrackAudio {
            val lowMean = a.barLowDb.asSequence().filter { it.isFinite() }.average().takeIf { !it.isNaN() }?.toFloat() ?: -20f
            val vocalMean = a.barVocalRisk.asSequence().filter { it.isFinite() }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0.5f
            return WrappedTrackAudio(
                bpm = a.bpm.takeIf { it.isFinite() && it in 40.0..240.0 } ?: 110.0,
                key = a.key,
                loudnessDb = a.loudnessDb.takeIf { it.isFinite() } ?: -12.0,
                bassEnergy = ((lowMean + 36f) / 30f).coerceIn(0f, 1f),
                vocalDensity = vocalMean.coerceIn(0f, 1f),
            )
        }
    }
}

data class WrappedReport(
    val period: WrappedPeriod,
    val isGuest: Boolean,
    val totalListens: Int,
    val totalMinutes: Long,
    val uniqueTracks: Int,
    val uniqueArtists: Int,
    val activeDays: Int,
    val longestDayStreak: Int,
    val avgSessionMinutes: Int,
    val peakHour: Int,
    val peakDayOfWeek: DayOfWeek,
    /** 24 buckets (0..23) of total minutes per hour of day. */
    val hourlyMinutes: List<Long>,
    /** 7 buckets (Monday=0..Sunday=6) of total minutes per day of week. */
    val weekdayMinutes: List<Long>,
    val topArtists: List<WrappedRankItem>,
    val topTracks: List<WrappedRankItem>,
    val topAlbums: List<WrappedRankItem>,
    val topArtistSharePercent: Int,
    val topArtistBestTrack: String?,
    val mostReplayedTrack: WrappedRankItem?,
    val longestArtistStreakName: String?,
    val longestArtistStreakCount: Int,
    val persona: ListeningPersona,
    val personaSummary: String,
    val aura: WrappedAudioAura,
    val bySource: Map<ListenHistory.Source, Long>,
)

/**
 * Pure-Kotlin on-device analytics engine for Distortion Wrapped.
 * Computes personas, 24×7 listening clock, obsession streaks, and AutoMix Sound Aura with zero network calls.
 */
object WrappedEngine {
    private const val SESSION_GAP_MS = 30 * 60_000L
    private const val DAY_MS = 86_400_000L

    suspend fun computeForContext(
        context: Context,
        period: WrappedPeriod,
        isGuest: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): WrappedReport {
        val rawListens = if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
        val hasAudioPermission = LocalMusic.hasPermission(context)
        LocalPlaylists.init(context)
        val localTracks = buildList {
            if (hasAudioPermission) {
                runCatching { addAll(LocalMusic.tracks(context)) }
            }
            if (isGuest) addAll(GuestListening.recent.value)
        }.distinctBy { TrackIdentity.canonicalKeyOf(it) }
        val playlistItems = LocalPlaylists.allItemsSnapshot(includeAdditions = !isGuest)
        val identityContext = TrackIdentity.ResolutionContext(
            localTracks = localTracks,
            playlistItems = playlistItems,
            hasAudioPermission = hasAudioPermission,
        )
        val downloadsBySpotifyId = runCatching {
            OfflineStore.list().associate { it.trackId to OfflineStore.toLocalTrack(it).uri }
        }.getOrDefault(emptyMap())

        // If Guest ListenHistory hasn't accumulated 30s plays yet, synthesize from GuestListening.recent
        // so signed-out users immediately get a real Wrapped preview of their device plays.
        val listens = if (isGuest && rawListens.isEmpty() && GuestListening.recent.value.isNotEmpty()) {
            GuestListening.recent.value.mapIndexed { idx, t ->
                val rawUri = runCatching { t.uri.toString() }.getOrDefault("")
                val spId = TrackIdentity.spotifyIdFromUri(rawUri)
                ListenHistory.Listen(
                    atMs = nowMs - (idx + 1) * 900_000L,
                    key = "local:${t.id}",
                    title = t.title,
                    artist = t.artist,
                    album = t.album,
                    cover = t.artUri.toString(),
                    playedMs = t.durationMs.coerceAtLeast(150_000L),
                    source = if (t.uri.scheme == "file") ListenHistory.Source.DOWNLOAD else ListenHistory.Source.LOCAL,
                    artists = listOf(t.artist.substringBefore(",").trim()).filter { it.isNotBlank() },
                    spotifyTrackId = spId,
                    mediaUri = TrackIdentity.mediaUriOf(t),
                    mediaStoreId = TrackIdentity.mediaStoreIdOf(t),
                )
            }
        } else {
            rawListens
        }

        val audioCache = HashMap<String, WrappedTrackAudio?>()
        return compute(
            allListens = listens,
            period = period,
            isGuest = isGuest,
            nowMs = nowMs,
            identityContext = identityContext,
            audioLookup = { listen ->
                val norm = TrackIdentity.normalizeListen(listen, identityContext)
                audioCache.getOrPut(norm.canonicalKey) {
                    val uris = buildList<Uri> {
                        val resolved = TrackIdentity.resolveLocalTrack(
                            key = if (norm.ambiguousLegacyHash) listen.key else norm.canonicalKey,
                            mediaUri = norm.mediaUri,
                            mediaStoreId = norm.mediaStoreId,
                            spotifyTrackId = norm.spotifyTrackId,
                            ctx = identityContext,
                        )
                        if (resolved != null) add(resolved.uri)
                        val sp = norm.spotifyTrackId
                        if (sp.isNotBlank()) downloadsBySpotifyId[sp]?.let(::add)
                    }
                    uris.firstNotNullOfOrNull { uri ->
                        runCatching { AutoMix.cachedFileAnalysis(uri) }.getOrNull()?.let(WrappedTrackAudio::fromAnalysis)
                    }
                }
            },
        )
    }

    fun compute(
        allListens: List<ListenHistory.Listen>,
        period: WrappedPeriod,
        isGuest: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        identityContext: TrackIdentity.ResolutionContext = TrackIdentity.ResolutionContext.EMPTY,
        audioLookup: (ListenHistory.Listen) -> WrappedTrackAudio? = { null },
    ): WrappedReport {
        val cutoff = period.days?.let { nowMs - it * DAY_MS } ?: Long.MIN_VALUE
        val filtered = allListens
            .filter { it.atMs >= cutoff && it.atMs <= nowMs + 60_000L && it.title.isNotBlank() }
            .sortedBy { it.atMs }

        if (filtered.isEmpty()) {
            return WrappedReport(
                period = period,
                isGuest = isGuest,
                totalListens = 0,
                totalMinutes = 0,
                uniqueTracks = 0,
                uniqueArtists = 0,
                activeDays = 0,
                longestDayStreak = 0,
                avgSessionMinutes = 0,
                peakHour = 20,
                peakDayOfWeek = DayOfWeek.FRIDAY,
                hourlyMinutes = List(24) { 0L },
                weekdayMinutes = List(7) { 0L },
                topArtists = emptyList(),
                topTracks = emptyList(),
                topAlbums = emptyList(),
                topArtistSharePercent = 0,
                topArtistBestTrack = null,
                mostReplayedTrack = null,
                longestArtistStreakName = null,
                longestArtistStreakCount = 0,
                persona = ListeningPersona.RHYTHM_ARCHITECT,
                personaSummary = "Play a few songs to unlock your on-device Distortion Wrapped story.",
                aura = WrappedAudioAura(
                    analyzedCount = 0,
                    medianBpm = null,
                    majorSharePercent = null,
                    avgEnergyPercent = null,
                    avgVocalPercent = null,
                    label = "Awaiting Your Sound",
                    description = "Listen to music on this phone to paint your personal Sound Aura.",
                    colors = listOf(0xFF3A1C71L, 0xFFD76D77L, 0xFF2B5876L, 0xFFFFAF7BL),
                ),
                bySource = emptyMap(),
            )
        }

        val totalMs = filtered.sumOf { it.playedMs }
        val totalMinutes = (totalMs / 60_000L).coerceAtLeast(1L)

        // 24-hour and 7-day listening clock buckets.
        val hourlyMs = LongArray(24)
        val weekdayMs = LongArray(7)
        val dates = HashSet<LocalDate>()
        var nightListens = 0
        var morningListens = 0

        for (listen in filtered) {
            val z = Instant.ofEpochMilli(listen.atMs).atZone(zone)
            hourlyMs[z.hour] += listen.playedMs
            weekdayMs[z.dayOfWeek.value - 1] += listen.playedMs
            dates += z.toLocalDate()
            if (z.hour >= 22 || z.hour < 4) nightListens++
            if (z.hour in 5..10) morningListens++
        }

        val hourlyMinutes = hourlyMs.map { it / 60_000L }
        val weekdayMinutes = weekdayMs.map { it / 60_000L }
        val peakHour = hourlyMs.indices.maxByOrNull { hourlyMs[it] } ?: 20
        val peakDayIdx = weekdayMs.indices.maxByOrNull { weekdayMs[it] } ?: 4
        val peakDay = DayOfWeek.of(peakDayIdx + 1)

        val longestDayStreak = computeLongestDayStreak(dates)
        val avgSessionMinutes = computeAvgSessionMinutes(filtered)

        // Rankings: Top Tracks, Top Artists, Top Albums.
        val topTracks = filtered
            .groupBy { TrackIdentity.canonicalRecordingKey(it, identityContext) }
            .entries
            .map { (canonicalKey, group) ->
                val latest = group.last()
                val normalized = group.map { TrackIdentity.normalizeListen(it, identityContext) }
                val spId = group.firstNotNullOfOrNull { it.spotifyId().takeIf(String::isNotBlank) }
                    ?: normalized.firstNotNullOfOrNull { it.spotifyTrackId.takeIf(String::isNotBlank) }.orEmpty()
                val mediaUri = normalized.lastOrNull { it.mediaUri.isNotBlank() }?.mediaUri.orEmpty()
                val mediaStoreId = normalized.lastOrNull { it.mediaStoreId != null }?.mediaStoreId
                WrappedRankItem(
                    key = canonicalKey,
                    name = latest.title,
                    subtitle = latest.artist,
                    coverUri = group.lastOrNull { it.cover.isNotBlank() }?.cover.orEmpty(),
                    count = group.size,
                    minutes = group.sumOf { it.playedMs } / 60_000L,
                    spotifyTrackId = spId,
                    source = latest.source,
                    mediaUri = mediaUri,
                    mediaStoreId = mediaStoreId,
                )
            }
            .sortedWith(compareByDescending<WrappedRankItem> { it.count }.thenByDescending { it.minutes })

        val topArtists = filtered
            .flatMap { l ->
                val names = l.artists.filter { it.isNotBlank() }.ifEmpty {
                    listOf(l.artist.substringBefore(",").trim()).filter { it.isNotBlank() }
                }
                names.map { it to l }
            }
            .groupBy({ it.first }, { it.second })
            .map { (name, group) ->
                WrappedRankItem(
                    key = "artist:$name",
                    name = name,
                    subtitle = "${group.size} plays",
                    coverUri = group.lastOrNull { it.cover.isNotBlank() }?.cover.orEmpty(),
                    count = group.size,
                    minutes = group.sumOf { it.playedMs } / 60_000L,
                )
            }
            .sortedWith(compareByDescending<WrappedRankItem> { it.count }.thenByDescending { it.minutes })

        val topAlbums = filtered
            .filter { it.album.isNotBlank() }
            .groupBy { it.album }
            .map { (album, group) ->
                val latest = group.last()
                WrappedRankItem(
                    key = "album:$album",
                    name = album,
                    subtitle = latest.artist,
                    coverUri = group.lastOrNull { it.cover.isNotBlank() }?.cover.orEmpty(),
                    count = group.size,
                    minutes = group.sumOf { it.playedMs } / 60_000L,
                )
            }
            .sortedWith(compareByDescending<WrappedRankItem> { it.count }.thenByDescending { it.minutes })

        val topArtist = topArtists.firstOrNull()
        val topArtistSharePercent = if (topArtist != null && filtered.isNotEmpty()) {
            ((topArtist.count * 100.0) / filtered.size).roundToInt().coerceIn(1, 100)
        } else 0
        val topArtistBestTrack = topArtist?.let { artist ->
            topTracks.firstOrNull { t ->
                t.subtitle.contains(artist.name, ignoreCase = true)
            }?.name
        }

        val (streakArtist, streakCount) = computeLongestArtistStreak(filtered)
        val bySource = filtered.groupBy { it.source }.mapValues { (_, list) -> list.sumOf { it.playedMs } / 60_000L }

        val persona = classifyPersona(
            totalListens = filtered.size,
            uniqueArtists = topArtists.size,
            nightShare = nightListens.toDouble() / filtered.size,
            morningShare = morningListens.toDouble() / filtered.size,
            topArtistShare = topArtistSharePercent / 100.0,
            avgSessionMinutes = avgSessionMinutes,
        )
        val personaSummary = buildPersonaSummary(
            persona = persona,
            topArtist = topArtist?.name,
            topArtistShare = topArtistSharePercent,
            uniqueArtists = topArtists.size,
            peakHour = peakHour,
            avgSessionMinutes = avgSessionMinutes,
        )

        val audioSamples = filtered.mapNotNull(audioLookup)
        val aura = buildAudioAura(
            samples = audioSamples,
            uniqueArtists = topArtists.size,
            totalListens = filtered.size,
            peakHour = peakHour,
        )

        return WrappedReport(
            period = period,
            isGuest = isGuest,
            totalListens = filtered.size,
            totalMinutes = totalMinutes,
            uniqueTracks = topTracks.size,
            uniqueArtists = topArtists.size,
            activeDays = dates.size,
            longestDayStreak = longestDayStreak,
            avgSessionMinutes = avgSessionMinutes,
            peakHour = peakHour,
            peakDayOfWeek = peakDay,
            hourlyMinutes = hourlyMinutes,
            weekdayMinutes = weekdayMinutes,
            topArtists = topArtists.take(5),
            topTracks = topTracks.take(5),
            topAlbums = topAlbums.take(5),
            topArtistSharePercent = topArtistSharePercent,
            topArtistBestTrack = topArtistBestTrack,
            mostReplayedTrack = topTracks.firstOrNull(),
            longestArtistStreakName = streakArtist,
            longestArtistStreakCount = streakCount,
            persona = persona,
            personaSummary = personaSummary,
            aura = aura,
            bySource = bySource,
        )
    }

    private fun canonicalTrackId(
        listen: ListenHistory.Listen,
        identityContext: TrackIdentity.ResolutionContext = TrackIdentity.ResolutionContext.EMPTY,
    ): String = TrackIdentity.canonicalRecordingKey(listen, identityContext)

    internal fun computeLongestDayStreak(dates: Set<LocalDate>): Int {
        if (dates.isEmpty()) return 0
        val sorted = dates.sorted()
        var best = 1
        var current = 1
        for (i in 1 until sorted.size) {
            if (sorted[i] == sorted[i - 1].plusDays(1)) {
                current++
                if (current > best) best = current
            } else {
                current = 1
            }
        }
        return best
    }

    internal fun computeAvgSessionMinutes(sortedListens: List<ListenHistory.Listen>): Int {
        if (sortedListens.isEmpty()) return 0
        var sessions = 1
        var totalPlayedMs = 0L
        var lastAt = sortedListens.first().atMs
        for (l in sortedListens) {
            if (l.atMs - lastAt > SESSION_GAP_MS) sessions++
            totalPlayedMs += l.playedMs
            lastAt = l.atMs
        }
        return ((totalPlayedMs / 60_000.0) / sessions).roundToInt().coerceAtLeast(1)
    }

    internal fun computeLongestArtistStreak(sortedListens: List<ListenHistory.Listen>): Pair<String?, Int> {
        var bestName: String? = null
        var bestCount = 0
        var curName: String? = null
        var curCount = 0
        for (l in sortedListens) {
            val artist = l.artists.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: l.artist.substringBefore(",").trim().takeIf { it.isNotBlank() }
                ?: continue
            if (artist.equals(curName, ignoreCase = true)) {
                curCount++
            } else {
                curName = artist
                curCount = 1
            }
            if (curCount > bestCount) {
                bestCount = curCount
                bestName = artist
            }
        }
        return bestName to bestCount
    }

    internal fun classifyPersona(
        totalListens: Int,
        uniqueArtists: Int,
        nightShare: Double,
        morningShare: Double,
        topArtistShare: Double,
        avgSessionMinutes: Int,
    ): ListeningPersona {
        val diversity = if (totalListens > 0) uniqueArtists.toDouble() / totalListens else 0.0
        return when {
            nightShare >= 0.35 -> ListeningPersona.NIGHT_OWL
            morningShare >= 0.35 -> ListeningPersona.EARLY_BIRD
            topArtistShare >= 0.28 && totalListens >= 5 -> ListeningPersona.LOYAL_DEVOTEE
            avgSessionMinutes >= 40 -> ListeningPersona.MARATHONER
            diversity >= 0.55 && uniqueArtists >= 5 -> ListeningPersona.EXPLORER
            else -> ListeningPersona.RHYTHM_ARCHITECT
        }
    }

    private fun buildPersonaSummary(
        persona: ListeningPersona,
        topArtist: String?,
        topArtistShare: Int,
        uniqueArtists: Int,
        peakHour: Int,
        avgSessionMinutes: Int,
    ): String {
        val hourText = formatHour(peakHour)
        return when (persona) {
            ListeningPersona.NIGHT_OWL ->
                "Your listening peaks around $hourText — late-night headphones and deep focus are your signature."
            ListeningPersona.EARLY_BIRD ->
                "You kick off your soundtrack around $hourText, spinning tracks before the rest of the day catches up."
            ListeningPersona.LOYAL_DEVOTEE ->
                "${topArtist ?: "Your #1 artist"} accounted for $topArtistShare% of your plays. True loyalty never goes out of style."
            ListeningPersona.EXPLORER ->
                "You explored $uniqueArtists distinct artists in this stretch, always jumping into fresh territory."
            ListeningPersona.MARATHONER ->
                "Averaging $avgSessionMinutes minutes per session, you treat playlists like full-length journeys."
            ListeningPersona.RHYTHM_ARCHITECT ->
                "With $uniqueArtists artists and peak listening at $hourText, you keep a balanced, intentional rotation."
        }
    }

    private fun buildAudioAura(
        samples: List<WrappedTrackAudio>,
        uniqueArtists: Int,
        totalListens: Int,
        peakHour: Int,
    ): WrappedAudioAura {
        if (samples.size >= 3) {
            val sortedBpm = samples.map { it.bpm }.sorted()
            val medianBpm = sortedBpm[sortedBpm.size / 2].roundToInt()
            val keyed = samples.filter { it.isMajor || it.isMinor }
            val majorPct = if (keyed.isNotEmpty()) ((keyed.count { it.isMajor } * 100.0) / keyed.size).roundToInt() else null
            val avgEnergy = (samples.map { it.energy }.average() * 100.0).roundToInt().coerceIn(0, 100)
            val avgVocal = (samples.map { it.vocalDensity }.average() * 100.0).roundToInt().coerceIn(0, 100)

            val (label, desc, colors) = when {
                avgEnergy >= 65 && medianBpm >= 118 -> Triple(
                    "Electric & Kinetic",
                    "High-tempo, punchy tracks around $medianBpm BPM keep your momentum running high.",
                    listOf(0xFFFF4E50L, 0xFFFC913AL, 0xFF6A0572L, 0xFF1A1A2EL),
                )
                (majorPct ?: 50) >= 60 -> Triple(
                    "Sunlit & Uplifting",
                    "Warm major harmonies ($majorPct% major keys) give your rotation a bright, feel-good glow.",
                    listOf(0xFFF7971EL, 0xFFFFD200L, 0xFF2193B0L, 0xFF1D4350L),
                )
                avgEnergy <= 45 -> Triple(
                    "Velvet & Atmospheric",
                    "Laid-back tempos around $medianBpm BPM and spacious dynamics define your soundscape.",
                    listOf(0xFF1F4037L, 0xFF4CA1AFL, 0xFF2C3E50L, 0xFF0F2027L),
                )
                else -> Triple(
                    "Deep & Nocturnal",
                    "Moody textures and rich minor-leaning harmony anchor your personal sound around $medianBpm BPM.",
                    listOf(0xFF3A1C71L, 0xFFD76D77L, 0xFF2B5876L, 0xFF16222AL),
                )
            }
            return WrappedAudioAura(
                analyzedCount = samples.size,
                medianBpm = medianBpm,
                majorSharePercent = majorPct,
                avgEnergyPercent = avgEnergy,
                avgVocalPercent = avgVocal,
                label = label,
                description = desc,
                colors = colors,
            )
        }

        // Graceful fallback when fewer than 3 AutoMix analyses are cached:
        // build a Rhythm & Diversity Aura directly from listening cadence and hour profile.
        val diversityPct = ((uniqueArtists.toDouble() / totalListens.coerceAtLeast(1)) * 100.0).roundToInt().coerceIn(5, 100)
        val (label, desc, colors) = when {
            peakHour >= 22 || peakHour < 4 -> Triple(
                "Midnight Indigo",
                "Late-night sessions and focused replays give your listening a cool, after-hours glow.",
                listOf(0xFF141E30L, 0xFF3A1C71L, 0xFF243B55L, 0xFF6A82FBL),
            )
            diversityPct >= 55 -> Triple(
                "Prism Explorer",
                "$uniqueArtists unique artists across $totalListens plays paint a wide, colorful listening spectrum.",
                listOf(0xFF00B4DBL, 0xFF8E2DE2L, 0xFF4A00E0L, 0xFFFF6A88L),
            )
            else -> Triple(
                "Golden Resonance",
                "Steady favorites and familiar albums give your listening a warm, grounded aura.",
                listOf(0xFFDA4453L, 0xFF89216BL, 0xFFF7971EL, 0xFF2C3E50L),
            )
        }
        return WrappedAudioAura(
            analyzedCount = samples.size,
            medianBpm = null,
            majorSharePercent = null,
            avgEnergyPercent = null,
            avgVocalPercent = null,
            label = label,
            description = desc,
            colors = colors,
        )
    }

    fun formatHour(hour: Int): String {
        val h = ((hour % 24) + 24) % 24
        return when {
            h == 0 -> "12 AM"
            h < 12 -> "$h AM"
            h == 12 -> "12 PM"
            else -> "${h - 12} PM"
        }
    }
}
