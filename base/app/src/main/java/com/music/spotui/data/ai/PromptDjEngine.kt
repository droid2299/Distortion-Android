package com.music.spotui.data.ai

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import app.myspoti.automix.TrackAnalysis
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalItem
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.TrackIdentity
import com.music.spotui.data.offline.OfflineStore
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

enum class DjVibeTag(val displayName: String) {
    CHILL("Chill"),
    ENERGETIC("Energetic"),
    DARK("Dark"),
    HAPPY("Happy"),
    FOCUS("Focus"),
    WORKOUT("Workout"),
    ACOUSTIC("Acoustic"),
    ELECTRONIC("Electronic"),
    LATE_NIGHT("Late Night"),
    THROWBACK("Throwback"),
}

enum class VocalPreference { ANY, INSTRUMENTAL, VOCAL }

enum class TimeBucket(val label: String, val hours: IntRange) {
    MORNING("Morning", 5..11),
    AFTERNOON("Afternoon", 12..16),
    EVENING("Evening", 17..20),
    LATE_NIGHT("Late Night", 21..23),
    AFTER_HOURS("After Hours", 0..4),
}

data class DjPromptIntent(
    val rawPrompt: String,
    val vibes: Set<DjVibeTag>,
    val bpmMin: Double?,
    val bpmMax: Double?,
    val targetEnergy: Float?,
    val vocalPreference: VocalPreference,
    val timeHint: TimeBucket?,
    val keywords: List<String>,
) {
    val cueLabels: List<String>
        get() = buildList {
            vibes.take(3).forEach { add(it.displayName) }
            if (bpmMin != null && bpmMax != null) {
                add("${bpmMin.roundToInt()}–${bpmMax.roundToInt()} BPM")
            }
            when (vocalPreference) {
                VocalPreference.INSTRUMENTAL -> add("Instrumental")
                VocalPreference.VOCAL -> add("Vocal-Forward")
                VocalPreference.ANY -> Unit
            }
            if (isEmpty() && timeHint != null) add(timeHint.label)
        }
}

data class DjAcousticProfile(
    val bpm: Double,
    val key: Int,
    val loudnessDb: Double,
    val bassEnergy: Float,
    val brightness: Float,
    val vocalDensity: Float,
    val steady: Boolean,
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
        fun fromAnalysis(a: TrackAnalysis): DjAcousticProfile {
            val lowMean = a.barLowDb.asSequence().filter { it.isFinite() }.average()
                .takeIf { !it.isNaN() }?.toFloat() ?: -20f
            val highMean = a.barHighDb.asSequence().filter { it.isFinite() }.average()
                .takeIf { !it.isNaN() }?.toFloat() ?: -26f
            val vocalMean = a.barVocalRisk.asSequence().filter { it.isFinite() }.average()
                .takeIf { !it.isNaN() }?.toFloat() ?: 0.5f
            return DjAcousticProfile(
                bpm = a.bpm.takeIf { it.isFinite() && it in 40.0..240.0 } ?: 110.0,
                key = a.key,
                loudnessDb = a.loudnessDb.takeIf { it.isFinite() } ?: -12.0,
                bassEnergy = ((lowMean + 36f) / 30f).coerceIn(0f, 1f),
                brightness = ((highMean + 42f) / 30f).coerceIn(0f, 1f),
                vocalDensity = vocalMean.coerceIn(0f, 1f),
                steady = a.steady,
            )
        }
    }
}

data class DjCandidate(
    val key: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUri: String,
    val spotifyTrackId: String = "",
    val localTrack: LocalTrack? = null,
    val acoustic: DjAcousticProfile? = null,
    val playCount: Int = 0,
    val typicalHour: Int? = null,
    val lastPlayedMs: Long = 0L,
    val mediaUri: String = "",
    val mediaStoreId: Long? = null,
)

data class DjSelectedTrack(
    val candidate: DjCandidate,
    val score: Float,
    val matchReason: String,
)

data class DjPlaylistResult(
    val title: String,
    val djNote: String,
    val intent: DjPromptIntent,
    val tracks: List<DjSelectedTrack>,
    val averageBpm: Int?,
    val acousticCoverage: Int,
)

data class OnDeviceAiStatus(
    val geminiNanoAvailable: Boolean,
    val engineLabel: String,
)

/**
 * Checks whether Android AICore (Gemini Nano system service) is installed on this device.
 * Pure local capability probe — requires zero API keys, zero network access, and zero APK bloat.
 */
object OnDeviceAiCapability {
    private const val AICORE_PACKAGE = "com.google.android.aicore"

    fun inspect(context: Context): OnDeviceAiStatus {
        val hasAiCore = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && runCatching {
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            pm.getPackageInfo(AICORE_PACKAGE, PackageManager.GET_META_DATA) != null
        }.getOrDefault(false)
        return OnDeviceAiStatus(
            geminiNanoAvailable = hasAiCore,
            engineLabel = if (hasAiCore) "On-Device AI · Gemini Nano ready" else "On-Device AI · Offline Engine",
        )
    }
}

/**
 * Pure Kotlin on-device natural-language AI DJ.
 *
 * Parses free-form vibe prompts (moods, tempo/BPM cues, energy, vocal/instrumental preference,
 * time-of-day, and artist/keyword mentions), ranks the user's local/cached library using cached
 * AutoMix acoustic features plus listening-time patterns, and sequences a cohesive set.
 * Runs 100% locally in both Signed-In and Guest modes.
 */
object PromptDjEngine {

    private val STOP_WORDS = setOf(
        "a", "an", "and", "for", "from", "in", "into", "me", "mix", "music", "my", "of", "on",
        "play", "playlist", "queue", "set", "some", "something", "songs", "that", "the", "to",
        "tracks", "vibe", "vibes", "with", "bpm", "make", "build", "give", "want", "like",
    )

    private val BPM_RANGE_REGEX = Regex("""(\d{2,3})\s*[-–to]+\s*(\d{2,3})\s*bpm""", RegexOption.IGNORE_CASE)
    private val BPM_SINGLE_REGEX = Regex("""(\d{2,3})\s*bpm""", RegexOption.IGNORE_CASE)

    fun parsePrompt(rawPrompt: String): DjPromptIntent {
        val trimmed = rawPrompt.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        val vibes = linkedSetOf<DjVibeTag>()

        fun hasAny(vararg terms: String): Boolean = terms.any { lower.contains(it) }

        if (hasAny("chill", "relax", "calm", "mellow", "soft", "cozy", "sunday", "lounge", "lo-fi", "lofi", "ambient", "downtempo")) {
            vibes += DjVibeTag.CHILL
        }
        if (hasAny("workout", "gym", "run", "running", "sprint", "cardio", "lift", "pump", "beast", "hype", "training")) {
            vibes += DjVibeTag.WORKOUT
        }
        if (hasAny("energetic", "energy", "upbeat", "party", "dance", "club", "fast", "driving", "banger", "roadtrip", "road trip")) {
            vibes += DjVibeTag.ENERGETIC
        }
        if (hasAny("dark", "moody", "noir", "brooding", "rain", "rainy", "storm", "melanchol", "sad", "goth", "shadow", "industrial")) {
            vibes += DjVibeTag.DARK
        }
        if (hasAny("happy", "bright", "sunny", "joy", "uplift", "feel good", "feel-good", "summer", "cheerful", "groove", "funk")) {
            vibes += DjVibeTag.HAPPY
        }
        if (hasAny("focus", "study", "work", "deep", "coding", "code", "read", "reading", "flow", "concentrat", "productive")) {
            vibes += DjVibeTag.FOCUS
        }
        if (hasAny("acoustic", "unplugged", "guitar", "piano", "folk", "indie", "organic", "warm", "coffee", "cafe")) {
            vibes += DjVibeTag.ACOUSTIC
        }
        if (hasAny("electronic", "synth", "techno", "house", "edm", "bass", "cyber", "neon", "electro", "drum and bass", "dnb", "dub")) {
            vibes += DjVibeTag.ELECTRONIC
        }
        if (hasAny("late night", "late-night", "midnight", "3am", "2am", "night", "nocturnal", "drive", "after hours", "after-hours")) {
            vibes += DjVibeTag.LATE_NIGHT
        }
        if (hasAny("throwback", "nostalg", "classic", "old", "retro", "fav", "favorite", "favourite", "all-time", "hits")) {
            vibes += DjVibeTag.THROWBACK
        }

        var bpmMin: Double? = null
        var bpmMax: Double? = null
        val rangeMatch = BPM_RANGE_REGEX.find(lower)
        if (rangeMatch != null) {
            val a = rangeMatch.groupValues[1].toDoubleOrNull()
            val b = rangeMatch.groupValues[2].toDoubleOrNull()
            if (a != null && b != null) {
                bpmMin = minOf(a, b).coerceIn(50.0, 210.0)
                bpmMax = maxOf(a, b).coerceIn(50.0, 210.0)
            }
        } else {
            val singleMatch = BPM_SINGLE_REGEX.find(lower)
            val center = singleMatch?.groupValues?.get(1)?.toDoubleOrNull()
            if (center != null) {
                bpmMin = (center - 12.0).coerceIn(50.0, 210.0)
                bpmMax = (center + 12.0).coerceIn(50.0, 210.0)
            }
        }

        if (bpmMin == null) {
            when {
                DjVibeTag.WORKOUT in vibes || hasAny("fast", "high-bpm", "high bpm", "sprint") -> {
                    bpmMin = 126.0; bpmMax = 172.0
                }
                DjVibeTag.ENERGETIC in vibes || DjVibeTag.ELECTRONIC in vibes -> {
                    bpmMin = 114.0; bpmMax = 148.0
                }
                DjVibeTag.CHILL in vibes || DjVibeTag.ACOUSTIC in vibes || hasAny("slow", "downtempo") -> {
                    bpmMin = 68.0; bpmMax = 108.0
                }
                DjVibeTag.LATE_NIGHT in vibes || DjVibeTag.DARK in vibes -> {
                    bpmMin = 76.0; bpmMax = 116.0
                }
                DjVibeTag.FOCUS in vibes -> {
                    bpmMin = 80.0; bpmMax = 118.0
                }
            }
        }

        val targetEnergy: Float? = when {
            DjVibeTag.WORKOUT in vibes || hasAny("intense", "loud", "heavy", "hype") -> 0.85f
            DjVibeTag.ENERGETIC in vibes || DjVibeTag.HAPPY in vibes -> 0.72f
            DjVibeTag.ELECTRONIC in vibes -> 0.68f
            DjVibeTag.DARK in vibes || DjVibeTag.LATE_NIGHT in vibes -> 0.42f
            DjVibeTag.FOCUS in vibes -> 0.36f
            DjVibeTag.CHILL in vibes || DjVibeTag.ACOUSTIC in vibes -> 0.28f
            else -> null
        }

        val vocalPreference = when {
            hasAny("instrumental", "no lyrics", "no vocals", "wordless", "beats only", "ambient", "study beats", "lo-fi", "lofi") ->
                VocalPreference.INSTRUMENTAL
            hasAny("sing-along", "sing along", "vocal", "lyrics", "karaoke", "anthem") ->
                VocalPreference.VOCAL
            else -> VocalPreference.ANY
        }

        val timeHint = when {
            hasAny("morning", "coffee", "sunrise", "wake", "breakfast") -> TimeBucket.MORNING
            hasAny("afternoon", "midday", "lunch", "daytime") -> TimeBucket.AFTERNOON
            hasAny("evening", "sunset", "dusk", "dinner", "commute") -> TimeBucket.EVENING
            hasAny("3am", "2am", "after hours", "after-hours", "insomnia") -> TimeBucket.AFTER_HOURS
            hasAny("night", "midnight", "late-night", "late night", "nocturnal") -> TimeBucket.LATE_NIGHT
            else -> null
        }

        val keywords = lower
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in STOP_WORDS && it.toIntOrNull() == null }
            .distinct()

        return DjPromptIntent(
            rawPrompt = trimmed,
            vibes = vibes,
            bpmMin = bpmMin,
            bpmMax = bpmMax,
            targetEnergy = targetEnergy,
            vocalPreference = vocalPreference,
            timeHint = timeHint,
            keywords = keywords,
        )
    }

    fun generateSet(
        prompt: String,
        candidates: List<DjCandidate>,
        maxTracks: Int = 20,
        remixSeed: Int = 0,
    ): DjPlaylistResult {
        val intent = parsePrompt(prompt)
        if (candidates.isEmpty()) {
            return DjPlaylistResult(
                title = buildTitle(intent),
                djNote = "Play a few songs or scan local music first — your on-device AI DJ learns straight from this phone.",
                intent = intent,
                tracks = emptyList(),
                averageBpm = null,
                acousticCoverage = 0,
            )
        }

        val scored = candidates.map { candidate ->
            val (score, reason) = scoreCandidate(candidate, intent, remixSeed)
            DjSelectedTrack(candidate, score, reason)
        }.sortedByDescending { it.score }

        val promptMentionsArtist = intent.keywords.any { kw ->
            candidates.any { it.artist.lowercase(Locale.ROOT).contains(kw) }
        }
        val artistCap = if (promptMentionsArtist) 5 else 3
        val artistCounts = HashMap<String, Int>()
        val picked = ArrayList<DjSelectedTrack>(minOf(maxTracks, scored.size))
        for (item in scored) {
            if (picked.size >= maxTracks) break
            val artistKey = item.candidate.artist.lowercase(Locale.ROOT).ifBlank { item.candidate.key }
            val count = artistCounts[artistKey] ?: 0
            if (count >= artistCap) continue
            artistCounts[artistKey] = count + 1
            picked.add(item)
        }
        // Backfill if strict artist cap left the set shorter than available candidates.
        if (picked.size < minOf(maxTracks, scored.size)) {
            val chosenKeys = picked.mapTo(HashSet()) { it.candidate.key }
            for (item in scored) {
                if (picked.size >= maxTracks) break
                if (chosenKeys.add(item.candidate.key)) picked.add(item)
            }
        }

        val sequenced = sequenceSmoothly(picked, intent)
        val bpms = sequenced.mapNotNull { it.candidate.acoustic?.bpm }
        val avgBpm = bpms.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val acousticCount = sequenced.count { it.candidate.acoustic != null }

        return DjPlaylistResult(
            title = buildTitle(intent),
            djNote = buildDjNote(intent, sequenced, avgBpm, acousticCount),
            intent = intent,
            tracks = sequenced,
            averageBpm = avgBpm,
            acousticCoverage = acousticCount,
        )
    }

    private fun scoreCandidate(
        c: DjCandidate,
        intent: DjPromptIntent,
        remixSeed: Int,
    ): Pair<Float, String> {
        var score = 0.25f
        val reasons = ArrayList<String>(3)
        val hayTitle = c.title.lowercase(Locale.ROOT)
        val hayArtist = c.artist.lowercase(Locale.ROOT)
        val hayAlbum = c.album.lowercase(Locale.ROOT)
        val hayAll = "$hayTitle $hayArtist $hayAlbum"

        // 1. Direct keyword / artist / title relevance.
        var directArtistHit = false
        var directTextHits = 0
        for (kw in intent.keywords) {
            if (hayArtist.contains(kw)) {
                score += 1.40f
                directArtistHit = true
            } else if (hayTitle.contains(kw) || hayAlbum.contains(kw)) {
                score += 0.75f
                directTextHits++
            }
        }
        if (directArtistHit) reasons += "Artist match"
        else if (directTextHits > 0) reasons += "Title/vibe cue"

        // 2. Acoustic matching from on-device AutoMix TrackAnalysis (when cached).
        val a = c.acoustic
        if (a != null) {
            if (intent.bpmMin != null && intent.bpmMax != null) {
                val center = (intent.bpmMin + intent.bpmMax) / 2.0
                val halfSpan = ((intent.bpmMax - intent.bpmMin) / 2.0).coerceAtLeast(10.0)
                val bpmFit = gaussian(a.bpm, center, halfSpan * 1.15)
                score += bpmFit * 1.10f
                if (a.bpm in intent.bpmMin..intent.bpmMax) {
                    reasons += "${a.bpm.roundToInt()} BPM"
                }
            }
            intent.targetEnergy?.let { targetE ->
                val eFit = gaussian(a.energy.toDouble(), targetE.toDouble(), 0.28)
                score += eFit * 0.95f
                if (eFit > 0.72f && reasons.size < 2) {
                    reasons += if (targetE >= 0.65f) "High energy" else "Smooth energy"
                }
            }
            when (intent.vocalPreference) {
                VocalPreference.INSTRUMENTAL -> {
                    val instFit = (1f - a.vocalDensity).coerceIn(0f, 1f)
                    score += instFit * 0.90f
                    if (instFit > 0.65f) reasons += "Low vocals"
                }
                VocalPreference.VOCAL -> {
                    score += a.vocalDensity * 0.80f
                    if (a.vocalDensity > 0.60f) reasons += "Vocal-led"
                }
                VocalPreference.ANY -> Unit
            }
            if (DjVibeTag.DARK in intent.vibes && a.isMinor) score += 0.45f
            if (DjVibeTag.HAPPY in intent.vibes && a.isMajor) score += 0.45f
            if (DjVibeTag.ELECTRONIC in intent.vibes && a.steady && a.bassEnergy > 0.5f) {
                score += 0.55f
                if (reasons.size < 2) reasons += "Steady bass"
            }
            if (DjVibeTag.ACOUSTIC in intent.vibes && !a.steady && a.bassEnergy < 0.65f) {
                score += 0.45f
            }
        } else {
            // Lexical fallback cues for tracks without cached audio analysis.
            if (DjVibeTag.ACOUSTIC in intent.vibes && (hayAll.contains("acoustic") || hayAll.contains("unplugged") || hayAll.contains("piano"))) {
                score += 0.65f
                reasons += "Acoustic cue"
            }
            if (DjVibeTag.ELECTRONIC in intent.vibes && (hayAll.contains("remix") || hayAll.contains("mix") || hayAll.contains("synth") || hayAll.contains("club"))) {
                score += 0.60f
                reasons += "Electronic cue"
            }
            if (intent.vocalPreference == VocalPreference.INSTRUMENTAL && (hayAll.contains("instrumental") || hayAll.contains("ambient") || hayAll.contains("ost") || hayAll.contains("score"))) {
                score += 0.75f
                reasons += "Instrumental"
            }
        }

        // 3. Time-of-day listening habit affinity.
        val hour = c.typicalHour
        val bucket = intent.timeHint
        if (hour != null && bucket != null) {
            val inBucket = hour in bucket.hours || (bucket == TimeBucket.LATE_NIGHT && hour in 0..3)
            if (inBucket) {
                score += 0.55f
                if (reasons.size < 2) reasons += "${bucket.label} staple"
            }
        }

        // 4. Familiarity & throwback boost.
        if (c.playCount > 0) {
            val famBoost = (c.playCount.coerceAtMost(15) / 15f) * if (DjVibeTag.THROWBACK in intent.vibes) 0.75f else 0.35f
            score += famBoost
            if (DjVibeTag.THROWBACK in intent.vibes && c.playCount >= 3 && reasons.isEmpty()) {
                reasons += "Top replay"
            }
        }

        // 5. Gentle deterministic jitter on remix so tapping Remix rotates the set cleanly.
        if (remixSeed > 0) {
            val hash = ((c.key.hashCode() * 31) xor (remixSeed * 997)) and 0x7fffffff
            val jitter = ((hash % 100) / 100f) * 0.35f
            score += jitter
        }

        val reasonText = reasons.distinct().take(2).joinToString(" · ").ifBlank {
            when {
                a != null -> "${a.bpm.roundToInt()} BPM · On-device"
                c.playCount > 0 -> "From your listens"
                else -> "From your library"
            }
        }
        return score to reasonText
    }

    private fun sequenceSmoothly(
        picked: List<DjSelectedTrack>,
        intent: DjPromptIntent,
    ): List<DjSelectedTrack> {
        if (picked.size <= 2) return picked
        val energetic = DjVibeTag.WORKOUT in intent.vibes || DjVibeTag.ENERGETIC in intent.vibes
        val chill = DjVibeTag.CHILL in intent.vibes || DjVibeTag.LATE_NIGHT in intent.vibes || DjVibeTag.FOCUS in intent.vibes

        val withAcoustic = picked.count { it.candidate.acoustic != null }
        if (withAcoustic < picked.size / 2) {
            // Keep relevance-first ordering while avoiding back-to-back identical artists.
            return spreadArtists(picked)
        }

        val sortedByEnergy = picked.sortedBy { it.candidate.acoustic?.energy ?: 0.5f }
        val ordered = when {
            energetic -> {
                // Warmup -> high-energy peak -> slight cooldown.
                val split = (sortedByEnergy.size * 0.75f).roundToInt().coerceIn(1, sortedByEnergy.size)
                sortedByEnergy.take(split) + sortedByEnergy.drop(split).reversed()
            }
            chill -> {
                // Smooth gentle descent into deepest chill.
                sortedByEnergy.reversed()
            }
            else -> {
                // Gentle wave: rise to middle peak, ease back down.
                val left = ArrayList<DjSelectedTrack>()
                val right = ArrayList<DjSelectedTrack>()
                sortedByEnergy.forEachIndexed { i, item ->
                    if (i % 2 == 0) left.add(item) else right.add(item)
                }
                left + right.reversed()
            }
        }
        return spreadArtists(ordered)
    }

    private fun spreadArtists(list: List<DjSelectedTrack>): List<DjSelectedTrack> {
        if (list.size <= 2) return list
        val remaining = ArrayDeque(list)
        val result = ArrayList<DjSelectedTrack>(list.size)
        while (remaining.isNotEmpty()) {
            val prevArtist = result.lastOrNull()?.candidate?.artist?.lowercase(Locale.ROOT).orEmpty()
            val idx = if (prevArtist.isBlank()) 0 else remaining.indexOfFirst {
                it.candidate.artist.lowercase(Locale.ROOT) != prevArtist
            }.let { if (it < 0) 0 else it }
            val chosen = remaining.elementAt(idx)
            remaining.remove(chosen)
            result.add(chosen)
        }
        return result
    }

    private fun buildTitle(intent: DjPromptIntent): String {
        val raw = intent.rawPrompt.trim()
        if (raw.isNotBlank() && raw.length <= 30) {
            return raw.split(Regex("\\s+")).joinToString(" ") { w ->
                w.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
            }
        }
        val primary = intent.vibes.firstOrNull()
        val secondary = intent.vibes.drop(1).firstOrNull()
        return when {
            primary != null && secondary != null -> "${primary.displayName} ${secondary.displayName} Mix"
            primary != null -> "${primary.displayName} AI Session"
            intent.timeHint != null -> "${intent.timeHint.label} AI Session"
            else -> "Custom AI DJ Set"
        }
    }

    private fun buildDjNote(
        intent: DjPromptIntent,
        tracks: List<DjSelectedTrack>,
        avgBpm: Int?,
        acousticCount: Int,
    ): String {
        val vibePart = intent.vibes.take(2).joinToString(" & ") { it.displayName.lowercase(Locale.ROOT) }
            .ifBlank { intent.timeHint?.label?.lowercase(Locale.ROOT) ?: "custom" }
        val bpmPart = if (avgBpm != null) " averaging $avgBpm BPM" else ""
        val signalPart = if (acousticCount > 0) {
            "using on-device audio analysis on $acousticCount track${if (acousticCount == 1) "" else "s"}"
        } else {
            "tuned from your on-device listening history & library"
        }
        return "${tracks.size} $vibePart tracks$bpmPart, sequenced $signalPart."
    }

    private fun gaussian(x: Double, mean: Double, sigma: Double): Float {
        val z = (x - mean) / sigma
        return exp(-0.5 * z * z).toFloat()
    }

    /**
     * Collects candidate tracks strictly scoped to either Signed-In or Guest mode.
     * Never mixes account history with guest history, and normalizes URI / MediaStore / legacy
     * playlist occurrence identities before grouping so the same recording appears once.
     */
    suspend fun loadCandidates(context: Context, isGuest: Boolean): List<DjCandidate> {
        val listens = if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
        val hasPerm = LocalMusic.hasPermission(context)
        LocalPlaylists.init(context)
        val playlistItems = LocalPlaylists.allItemsSnapshot(includeAdditions = !isGuest)
        val guestRecent = if (isGuest) GuestListening.recent.value else emptyList()
        val offlineTracks = if (!isGuest) {
            runCatching {
                OfflineStore.tracks.values.filterNot { it.isEpisode }.mapNotNull { o ->
                    val local = runCatching { OfflineStore.toLocalTrack(o) }.getOrNull()
                    Triple(o, local, runCatching { Uri.fromFile(OfflineStore.audioFile(o)) }.getOrNull())
                }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val localFiles = if (hasPerm) {
            runCatching { LocalMusic.tracks(context) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return buildCandidates(
            listens = listens,
            isGuest = isGuest,
            guestRecent = guestRecent,
            offlineEntries = offlineTracks.map { (o, local, audioUri) ->
                OfflineCandidateSeed(
                    trackId = o.trackId,
                    title = o.title,
                    artist = o.artist,
                    album = o.album,
                    coverUrl = o.coverUrl,
                    localTrack = local,
                    audioUri = audioUri,
                )
            },
            localFiles = localFiles,
            playlistItems = playlistItems,
            hasAudioPermission = hasPerm,
            analysisLookup = { uri -> runCatching { AutoMix.analysis(uri) }.getOrNull() },
        )
    }

    internal data class OfflineCandidateSeed(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val coverUrl: String,
        val localTrack: LocalTrack?,
        val audioUri: Uri?,
    )

    internal fun buildCandidates(
        listens: List<ListenHistory.Listen>,
        isGuest: Boolean,
        guestRecent: List<LocalTrack> = emptyList(),
        offlineEntries: List<OfflineCandidateSeed> = emptyList(),
        localFiles: List<LocalTrack> = emptyList(),
        playlistItems: List<LocalItem> = emptyList(),
        hasAudioPermission: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault(),
        analysisLookup: (Uri) -> TrackAnalysis? = { null },
    ): List<DjCandidate> {
        val byKey = LinkedHashMap<String, DjCandidate>()
        val accessibleLocals = buildList {
            if (hasAudioPermission) addAll(localFiles)
            if (isGuest) addAll(guestRecent)
            offlineEntries.mapNotNullTo(this) { it.localTrack }
        }
        val identityContext = TrackIdentity.ResolutionContext(
            localTracks = accessibleLocals,
            playlistItems = playlistItems,
            hasAudioPermission = hasAudioPermission,
        )

        val grouped = LinkedHashMap<String, MutableList<Pair<ListenHistory.Listen, TrackIdentity.NormalizedListenIdentity>>>()
        for (listen in listens) {
            val norm = TrackIdentity.normalizeListen(listen, identityContext)
            grouped.getOrPut(norm.canonicalKey) { mutableListOf() }.add(listen to norm)
        }
        for ((canonicalKey, entries) in grouped) {
            val plays = entries.map { it.first }
            val norms = entries.map { it.second }
            val latest = plays.maxByOrNull { it.atMs } ?: continue
            val hours = plays.map { Instant.ofEpochMilli(it.atMs).atZone(zone).hour }
            val modeHour = hours.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val spId = norms.firstNotNullOfOrNull { it.spotifyTrackId.takeIf(String::isNotBlank) }.orEmpty()
            val mediaUri = norms.lastOrNull { it.mediaUri.isNotBlank() }?.mediaUri.orEmpty()
            val mediaStoreId = norms.lastOrNull { it.mediaStoreId != null }?.mediaStoreId
            val ambiguous = norms.all { it.ambiguousLegacyHash }
            val resolvedLocal = TrackIdentity.resolveLocalTrack(
                key = if (ambiguous) latest.key else canonicalKey,
                mediaUri = mediaUri,
                mediaStoreId = mediaStoreId,
                spotifyTrackId = spId,
                ctx = identityContext,
                offlineBySpotifyId = { id -> offlineEntries.firstOrNull { it.trackId == id }?.localTrack },
            )
            val analysis = resolvedLocal?.let { runCatching { analysisLookup(it.uri) }.getOrNull() }
            byKey[canonicalKey] = DjCandidate(
                key = canonicalKey,
                title = latest.title,
                artist = latest.artist,
                album = latest.album,
                coverUri = plays.lastOrNull { it.cover.isNotBlank() }?.cover.orEmpty(),
                spotifyTrackId = spId,
                localTrack = resolvedLocal,
                acoustic = analysis?.let(DjAcousticProfile::fromAnalysis),
                playCount = plays.size,
                typicalHour = modeHour,
                lastPlayedMs = latest.atMs,
                mediaUri = mediaUri.ifBlank { resolvedLocal?.let(TrackIdentity::mediaUriOf).orEmpty() },
                mediaStoreId = mediaStoreId ?: resolvedLocal?.let(TrackIdentity::mediaStoreIdOf),
            )
        }

        if (isGuest) {
            for (t in guestRecent) {
                val rawUri = runCatching { t.uri.toString() }.getOrDefault("")
                if (!hasAudioPermission && TrackIdentity.requiresAudioPermission(rawUri)) continue
                val sid = TrackIdentity.spotifyIdFromUri(rawUri)
                val key = TrackIdentity.canonicalKeyOf(t)
                val analysis = runCatching { analysisLookup(t.uri) }.getOrNull()
                val existing = byKey[key]
                byKey[key] = (existing ?: DjCandidate(
                    key = key,
                    title = t.title,
                    artist = t.artist,
                    album = t.album,
                    coverUri = t.artUri.toString(),
                    spotifyTrackId = sid,
                    mediaUri = TrackIdentity.mediaUriOf(t),
                    mediaStoreId = TrackIdentity.mediaStoreIdOf(t),
                )).copy(
                    localTrack = existing?.localTrack ?: t,
                    acoustic = existing?.acoustic ?: analysis?.let(DjAcousticProfile::fromAnalysis),
                    playCount = maxOf(existing?.playCount ?: 0, 1),
                    mediaUri = existing?.mediaUri?.ifBlank { TrackIdentity.mediaUriOf(t) } ?: TrackIdentity.mediaUriOf(t),
                    mediaStoreId = existing?.mediaStoreId ?: TrackIdentity.mediaStoreIdOf(t),
                )
            }
        } else {
            for (o in offlineEntries) {
                val key = "spotify:track:${o.trackId}"
                val analysis = o.audioUri?.let { runCatching { analysisLookup(it) }.getOrNull() }
                val existing = byKey[key]
                byKey[key] = (existing ?: DjCandidate(
                    key = key,
                    title = o.title,
                    artist = o.artist,
                    album = o.album,
                    coverUri = o.coverUrl,
                    spotifyTrackId = o.trackId,
                    mediaUri = o.localTrack?.let(TrackIdentity::mediaUriOf).orEmpty(),
                    mediaStoreId = o.localTrack?.let(TrackIdentity::mediaStoreIdOf),
                )).copy(
                    localTrack = existing?.localTrack ?: o.localTrack,
                    acoustic = existing?.acoustic ?: analysis?.let(DjAcousticProfile::fromAnalysis),
                )
            }
        }

        if (hasAudioPermission) {
            for (t in localFiles) {
                val key = TrackIdentity.canonicalKeyOf(t)
                val analysis = runCatching { analysisLookup(t.uri) }.getOrNull()
                val existing = byKey[key]
                byKey[key] = (existing ?: DjCandidate(
                    key = key,
                    title = t.title,
                    artist = t.artist,
                    album = t.album,
                    coverUri = t.artUri.toString(),
                    mediaUri = TrackIdentity.mediaUriOf(t),
                    mediaStoreId = TrackIdentity.mediaStoreIdOf(t),
                )).copy(
                    localTrack = t,
                    acoustic = existing?.acoustic ?: analysis?.let(DjAcousticProfile::fromAnalysis),
                    mediaUri = TrackIdentity.mediaUriOf(t),
                    mediaStoreId = TrackIdentity.mediaStoreIdOf(t),
                )
            }
        }

        return byKey.values.filter { it.title.isNotBlank() }
    }
}
