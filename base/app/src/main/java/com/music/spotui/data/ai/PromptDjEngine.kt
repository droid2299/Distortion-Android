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

data class DjClarificationOption(
    val label: String,
    val suggestedPrompt: String,
)

data class DjPromptConflict(
    val summary: String,
    val options: List<DjClarificationOption>,
)

data class DjPromptIntent(
    val rawPrompt: String,
    val vibes: Set<DjVibeTag>,
    val bpmMin: Double?,
    val bpmMax: Double?,
    val targetEnergy: Float?,
    val vocalPreference: VocalPreference,
    val timeHint: TimeBucket?,
    val keywords: List<String>,
    val excludedVibes: Set<DjVibeTag> = emptySet(),
    val artistSpans: List<String> = emptyList(),
    val excludedArtistSpans: List<String> = emptyList(),
    val hasExplicitBpm: Boolean = false,
    val excludedSlowTempo: Boolean = false,
    val excludedFastTempo: Boolean = false,
    val conflicts: List<DjPromptConflict> = emptyList(),
    val disclosures: List<String> = emptyList(),
) {
    val cueLabels: List<String>
        get() = buildList {
            vibes.take(3).forEach { add(it.displayName) }
            artistSpans.take(2).forEach { add(it) }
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
    val constraintNotices: List<String> = emptyList(),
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

    internal const val MIN_SUPPORTED_BPM = 40.0
    internal const val MAX_SUPPORTED_BPM = 240.0

    private val STOP_WORDS = setOf(
        "a", "an", "and", "for", "from", "in", "into", "me", "mix", "music", "my", "of", "on",
        "play", "playlist", "queue", "set", "some", "something", "songs", "that", "the", "to",
        "tracks", "vibe", "vibes", "with", "bpm", "make", "build", "give", "want", "like",
        "or", "nor", "but", "just", "only", "by", "at", "very", "too", "super", "really", "any", "more",
    )

    private val NEGATION_TOKENS = setOf(
        "no", "not", "without", "non", "avoid", "exclude", "excluding", "except", "minus", "skip",
        "never", "dont", "doesnt",
    )

    private val CONTRAST_TOKENS = setOf(
        "but", "instead", "however", "just", "only", "actually",
    )

    private val NEGATION_FILLER_TOKENS = setOf(
        "too", "very", "super", "really", "so", "any", "more", "play", "playing", "want", "like",
        "a", "an", "the", "music", "songs", "song", "tracks", "track", "vibe", "vibes", "beats",
        "by", "from",
    )

    private val ARTIST_INTRODUCER_TOKENS = setOf(
        "by", "from", "artist", "feat", "ft", "featuring", "like",
    )

    private val BPM_BETWEEN_RANGE_REGEX = Regex(
        """\bbetween\s+(-?\d{1,4})\s*(?:bpm\s*)?\band\s+(-?\d{1,4})\s*bpm\b""",
        RegexOption.IGNORE_CASE,
    )
    private val BPM_RANGE_REGEX = Regex(
        """(?<!\w)(-?\d{1,4})\s*(?:bpm\s*)?(?:[-–—]|\bto\b)\s*(-?\d{1,4})\s*bpm\b""",
        RegexOption.IGNORE_CASE,
    )
    private val BPM_SINGLE_REGEX = Regex(
        """(?<!\w)(-?\d{1,4})\s*bpm\b""",
        RegexOption.IGNORE_CASE,
    )

    private data class PromptToken(
        val text: String,
        val raw: String,
        val start: Int,
        val end: Int,
        val clauseIndex: Int,
        val quoted: Boolean,
    )

    private data class BpmSpec(
        val start: Int,
        val end: Int,
        val rawLabel: String,
        val min: Double?,
        val max: Double?,
        val disclosure: String?,
    )

    private enum class TempoCue { FAST, SLOW }

    private data class VibeLexicon(
        val tag: DjVibeTag,
        val exactTokens: Set<String>,
        val prefixStems: Set<String> = emptySet(),
        val phrases: List<List<String>> = emptyList(),
    )

    private val VIBE_LEXICONS = listOf(
        VibeLexicon(
            tag = DjVibeTag.CHILL,
            exactTokens = setOf(
                "chill", "chilling", "chilled", "relax", "relaxing", "relaxed", "calm", "calming",
                "mellow", "soft", "cozy", "sunday", "lounge", "lofi", "ambient", "downtempo",
            ),
            phrases = listOf(listOf("lo", "fi")),
        ),
        VibeLexicon(
            tag = DjVibeTag.WORKOUT,
            exactTokens = setOf(
                "workout", "workouts", "gym", "run", "runs", "running", "runner", "runners",
                "sprint", "sprints", "sprinting", "cardio", "lift", "lifting", "pump", "pumping",
                "beast", "hype", "hyped", "training",
            ),
        ),
        VibeLexicon(
            tag = DjVibeTag.ENERGETIC,
            exactTokens = setOf(
                "energetic", "energy", "upbeat", "party", "parties", "dance", "dancing", "club",
                "fast", "driving", "banger", "bangers", "roadtrip", "roadtrips",
            ),
            phrases = listOf(listOf("road", "trip")),
        ),
        VibeLexicon(
            tag = DjVibeTag.DARK,
            exactTokens = setOf(
                "dark", "darker", "darkness", "moody", "noir", "brooding", "rain", "rainy",
                "storm", "stormy", "sad", "goth", "gothic", "shadow", "shadows", "shadowy",
                "industrial",
            ),
            prefixStems = setOf("melanchol"),
        ),
        VibeLexicon(
            tag = DjVibeTag.HAPPY,
            exactTokens = setOf(
                "happy", "bright", "sunny", "joy", "joyful", "summer", "cheerful",
                "groove", "groovy", "funk", "funky",
            ),
            prefixStems = setOf("uplift"),
            phrases = listOf(listOf("feel", "good")),
        ),
        VibeLexicon(
            tag = DjVibeTag.FOCUS,
            exactTokens = setOf(
                "focus", "focused", "focusing", "study", "studying", "work", "working", "deep",
                "coding", "code", "read", "reading", "flow", "productive", "productivity",
            ),
            prefixStems = setOf("concentrat"),
        ),
        VibeLexicon(
            tag = DjVibeTag.ACOUSTIC,
            exactTokens = setOf(
                "acoustic", "unplugged", "guitar", "piano", "folk", "indie", "organic", "warm",
                "coffee", "cafe",
            ),
        ),
        VibeLexicon(
            tag = DjVibeTag.ELECTRONIC,
            exactTokens = setOf(
                "electronic", "electronica", "electro", "synth", "synths", "synthwave", "techno",
                "house", "edm", "bass", "cyber", "cyberpunk", "neon", "dnb", "dub", "dubstep",
            ),
            phrases = listOf(listOf("drum", "and", "bass")),
        ),
        VibeLexicon(
            tag = DjVibeTag.LATE_NIGHT,
            exactTokens = setOf(
                "midnight", "3am", "2am", "night", "nights", "nocturnal", "drive", "drives",
            ),
            phrases = listOf(listOf("late", "night"), listOf("after", "hours")),
        ),
        VibeLexicon(
            tag = DjVibeTag.THROWBACK,
            exactTokens = setOf(
                "throwback", "throwbacks", "classic", "classics", "old", "oldies", "retro",
                "fav", "favs", "favorite", "favorites", "favourite", "favourites", "hits", "hit",
            ),
            prefixStems = setOf("nostalg"),
            phrases = listOf(listOf("all", "time")),
        ),
    )

    private val FAST_EXACT_TOKENS = setOf("fast", "uptempo", "sprint", "sprinting")
    private val FAST_PHRASES = listOf(listOf("high", "bpm"), listOf("high", "tempo"), listOf("up", "tempo"))

    private val SLOW_EXACT_TOKENS = setOf("slow", "slower", "downtempo")
    private val SLOW_PHRASES = listOf(listOf("low", "bpm"), listOf("low", "tempo"), listOf("down", "tempo"))

    private val HIGH_ENERGY_TOKENS = setOf("intense", "loud", "heavy", "hype", "hyped")

    private val INSTRUMENTAL_TOKENS = setOf("instrumental", "instrumentals", "wordless", "ambient", "lofi")
    private val INSTRUMENTAL_PHRASES = listOf(
        listOf("beats", "only"),
        listOf("study", "beats"),
        listOf("lo", "fi"),
    )
    private val VOCAL_TOKENS = setOf("vocal", "vocals", "lyrics", "lyrical", "karaoke", "anthem", "anthems")
    private val VOCAL_PHRASES = listOf(listOf("sing", "along"), listOf("vocal", "forward"))

    private val TIME_RULES: List<Pair<TimeBucket, Pair<Set<String>, List<List<String>>>>> = listOf(
        TimeBucket.MORNING to (setOf("morning", "mornings", "coffee", "sunrise", "wake", "breakfast") to emptyList()),
        TimeBucket.AFTERNOON to (setOf("afternoon", "midday", "lunch", "daytime") to emptyList()),
        TimeBucket.EVENING to (setOf("evening", "evenings", "sunset", "dusk", "dinner", "commute") to emptyList()),
        TimeBucket.AFTER_HOURS to (setOf("3am", "2am", "insomnia") to listOf(listOf("after", "hours"))),
        TimeBucket.LATE_NIGHT to (setOf("night", "nights", "midnight", "nocturnal") to listOf(listOf("late", "night"))),
    )

    private val OPPOSING_VIBE_PAIRS = listOf(
        DjVibeTag.CHILL to DjVibeTag.WORKOUT,
        DjVibeTag.CHILL to DjVibeTag.ENERGETIC,
        DjVibeTag.DARK to DjVibeTag.HAPPY,
    )

    private val AMBIGUOUS_SINGLE_TOKEN_CUE_WORDS: Set<String> by lazy {
        buildSet {
            addAll(STOP_WORDS)
            addAll(NEGATION_TOKENS)
            addAll(CONTRAST_TOKENS)
            VIBE_LEXICONS.forEach { addAll(it.exactTokens) }
            addAll(FAST_EXACT_TOKENS)
            addAll(SLOW_EXACT_TOKENS)
            addAll(HIGH_ENERGY_TOKENS)
            addAll(INSTRUMENTAL_TOKENS)
            addAll(VOCAL_TOKENS)
            TIME_RULES.forEach { addAll(it.second.first) }
        }
    }

    private fun tokenize(input: String): List<PromptToken> {
        val tokens = ArrayList<PromptToken>()
        var clauseIndex = 0
        var inQuotes = false
        var i = 0
        val n = input.length
        while (i < n) {
            val ch = input[i]
            if (ch == '"' || ch == '“' || ch == '”') {
                inQuotes = !inQuotes
                i++
                continue
            }
            if (ch == ',' || ch == ';' || ch == '.' || ch == '!' || ch == '?' || ch == '\n' || ch == '\r' || ch == '|' || ch == '/') {
                clauseIndex++
                i++
                continue
            }
            if (ch.isLetterOrDigit()) {
                val start = i
                val sb = StringBuilder()
                while (i < n) {
                    val c = input[i]
                    if (c.isLetterOrDigit()) {
                        sb.append(c.lowercaseChar())
                        i++
                    } else if ((c == '\'' || c == '\u2019') && i + 1 < n && input[i + 1].isLetter()) {
                        // Fold contractions like don't -> dont without splitting on apostrophe.
                        i++
                    } else {
                        break
                    }
                }
                val text = sb.toString()
                if (text.isNotEmpty()) {
                    tokens.add(
                        PromptToken(
                            text = text,
                            raw = input.substring(start, i),
                            start = start,
                            end = i,
                            clauseIndex = clauseIndex,
                            quoted = inQuotes,
                        ),
                    )
                }
            } else {
                i++
            }
        }
        return tokens
    }

    private fun tokenizeNormalizedWords(input: String): List<String> =
        tokenize(input).map { it.text }

    private fun extractBpmSpecs(rawPrompt: String): List<BpmSpec> {
        val specs = ArrayList<BpmSpec>()
        val usedRanges = ArrayList<IntRange>()

        fun overlapsUsed(range: IntRange): Boolean =
            usedRanges.any { it.first <= range.last && range.first <= it.last }

        fun addRangeMatch(match: MatchResult) {
            val span = match.range
            if (overlapsUsed(span)) return
            val a = match.groupValues[1].toDoubleOrNull() ?: return
            val b = match.groupValues[2].toDoubleOrNull() ?: return
            usedRanges.add(span)
            val rawLo = minOf(a, b)
            val rawHi = maxOf(a, b)
            val rawLabel = "${rawLo.roundToInt()}–${rawHi.roundToInt()} BPM"
            when {
                rawHi < MIN_SUPPORTED_BPM || rawLo > MAX_SUPPORTED_BPM -> {
                    specs.add(
                        BpmSpec(
                            start = span.first,
                            end = span.last + 1,
                            rawLabel = rawLabel,
                            min = null,
                            max = null,
                            disclosure = "Requested tempo $rawLabel is outside the supported ${MIN_SUPPORTED_BPM.roundToInt()}–${MAX_SUPPORTED_BPM.roundToInt()} BPM range; tempo filter was not applied.",
                        ),
                    )
                }
                rawLo < MIN_SUPPORTED_BPM || rawHi > MAX_SUPPORTED_BPM -> {
                    val normLo = rawLo.coerceIn(MIN_SUPPORTED_BPM, MAX_SUPPORTED_BPM)
                    val normHi = rawHi.coerceIn(MIN_SUPPORTED_BPM, MAX_SUPPORTED_BPM)
                    specs.add(
                        BpmSpec(
                            start = span.first,
                            end = span.last + 1,
                            rawLabel = rawLabel,
                            min = normLo,
                            max = normHi,
                            disclosure = "Requested tempo $rawLabel was normalized to the supported ${normLo.roundToInt()}–${normHi.roundToInt()} BPM range.",
                        ),
                    )
                }
                else -> {
                    specs.add(
                        BpmSpec(
                            start = span.first,
                            end = span.last + 1,
                            rawLabel = rawLabel,
                            min = rawLo,
                            max = rawHi,
                            disclosure = null,
                        ),
                    )
                }
            }
        }

        BPM_BETWEEN_RANGE_REGEX.findAll(rawPrompt).forEach(::addRangeMatch)
        BPM_RANGE_REGEX.findAll(rawPrompt).forEach(::addRangeMatch)
        BPM_SINGLE_REGEX.findAll(rawPrompt).forEach { match ->
            val span = match.range
            if (overlapsUsed(span)) return@forEach
            val center = match.groupValues[1].toDoubleOrNull() ?: return@forEach
            usedRanges.add(span)
            val rawLabel = "${center.roundToInt()} BPM"
            if (center < MIN_SUPPORTED_BPM || center > MAX_SUPPORTED_BPM) {
                specs.add(
                    BpmSpec(
                        start = span.first,
                        end = span.last + 1,
                        rawLabel = rawLabel,
                        min = null,
                        max = null,
                        disclosure = "Requested tempo $rawLabel is outside the supported ${MIN_SUPPORTED_BPM.roundToInt()}–${MAX_SUPPORTED_BPM.roundToInt()} BPM range; tempo filter was not applied.",
                    ),
                )
            } else {
                val lo = (center - 12.0).coerceIn(MIN_SUPPORTED_BPM, MAX_SUPPORTED_BPM)
                val hi = (center + 12.0).coerceIn(MIN_SUPPORTED_BPM, MAX_SUPPORTED_BPM)
                specs.add(
                    BpmSpec(
                        start = span.first,
                        end = span.last + 1,
                        rawLabel = rawLabel,
                        min = lo,
                        max = hi,
                        disclosure = null,
                    ),
                )
            }
        }
        return specs.sortedBy { it.start }
    }

    private fun isTokenPrecededByNegation(tokens: List<PromptToken>, index: Int): Boolean {
        if (index <= 0) return false
        val clause = tokens[index].clauseIndex
        var j = index - 1
        var fillerSteps = 0
        while (j >= 0 && tokens[j].clauseIndex == clause && fillerSteps <= 3) {
            val t = tokens[j].text
            if (t in NEGATION_TOKENS) return true
            if (t in CONTRAST_TOKENS) return false
            if (t in NEGATION_FILLER_TOKENS) {
                fillerSteps++
                j--
                continue
            }
            return false
        }
        return false
    }

    private fun VibeLexicon.matchesSingleToken(token: String): Boolean =
        token in exactTokens || prefixStems.any { token.startsWith(it) }

    private fun matchesPhraseAt(
        tokens: List<PromptToken>,
        index: Int,
        phrase: List<String>,
        claimed: BooleanArray,
    ): Boolean {
        if (index + phrase.size > tokens.size) return false
        val clause = tokens[index].clauseIndex
        for (k in phrase.indices) {
            val tok = tokens[index + k]
            if (claimed[index + k] || tok.clauseIndex != clause || tok.text != phrase[k]) return false
        }
        return true
    }

    private fun buildClarifiedPrompt(
        vibes: Set<DjVibeTag>,
        excludedVibes: Set<DjVibeTag>,
        artistSpans: List<String>,
        bpmMin: Double?,
        bpmMax: Double?,
        hasExplicitBpm: Boolean,
        vocalPreference: VocalPreference,
        timeHint: TimeBucket?,
        extraKeywords: List<String> = emptyList(),
    ): String {
        val parts = ArrayList<String>()
        artistSpans.forEach { parts.add(it) }
        vibes.forEach { parts.add(it.displayName.lowercase(Locale.ROOT)) }
        if (hasExplicitBpm && bpmMin != null && bpmMax != null) {
            parts.add("${bpmMin.roundToInt()}–${bpmMax.roundToInt()} BPM")
        }
        when (vocalPreference) {
            VocalPreference.INSTRUMENTAL -> parts.add("instrumental")
            VocalPreference.VOCAL -> parts.add("vocals")
            VocalPreference.ANY -> Unit
        }
        if (vibes.isEmpty() && timeHint != null) {
            parts.add(timeHint.label.lowercase(Locale.ROOT))
        }
        extraKeywords.forEach { if (it.isNotBlank()) parts.add(it) }
        excludedVibes.forEach { parts.add("no ${it.displayName.lowercase(Locale.ROOT)}") }
        return parts.joinToString(", ").ifBlank { "custom mix" }
    }

    fun parsePrompt(
        rawPrompt: String,
        knownArtists: Collection<String> = emptyList(),
    ): DjPromptIntent {
        val trimmed = rawPrompt.trim()
        val tokens = tokenize(trimmed)
        val bpmSpecs = extractBpmSpecs(trimmed)
        val claimed = BooleanArray(tokens.size)
        val bpmClaimed = BooleanArray(tokens.size)

        // Claim tokens covered by explicit BPM expressions.
        for (spec in bpmSpecs) {
            for (i in tokens.indices) {
                if (tokens[i].start < spec.end && tokens[i].end > spec.start) {
                    bpmClaimed[i] = true
                    claimed[i] = true
                }
            }
        }

        // Preserve exact artist spans before any vibe/tempo/time tag matching.
        val artistSpans = ArrayList<String>()
        val excludedArtistSpans = ArrayList<String>()
        val artistClaimed = BooleanArray(tokens.size)

        val normalizedKnownArtists = knownArtists
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .map { artist -> artist to tokenizeNormalizedWords(artist) }
            .filter { (_, words) -> words.isNotEmpty() }
            .distinctBy { (_, words) -> words }
            .sortedWith(compareByDescending<Pair<String, List<String>>> { it.second.size }.thenByDescending { it.first.length })
            .toList()

        for ((artistName, artistWords) in normalizedKnownArtists) {
            var i = 0
            while (i + artistWords.size <= tokens.size) {
                val clause = tokens[i].clauseIndex
                var match = true
                for (k in artistWords.indices) {
                    val tok = tokens[i + k]
                    if (claimed[i + k] || tok.clauseIndex != clause || tok.text != artistWords[k]) {
                        match = false
                        break
                    }
                }
                if (match) {
                    val singleCueWord = artistWords.size == 1 && artistWords[0] in AMBIGUOUS_SINGLE_TOKEN_CUE_WORDS
                    val explicitlyIntroduced = tokens[i].quoted ||
                        (i > 0 && tokens[i - 1].clauseIndex == clause && tokens[i - 1].text in ARTIST_INTRODUCER_TOKENS)
                    if (!singleCueWord || explicitlyIntroduced) {
                        val negatedArtist = isTokenPrecededByNegation(tokens, i)
                        if (negatedArtist) {
                            if (artistName !in excludedArtistSpans) excludedArtistSpans.add(artistName)
                        } else {
                            if (artistName !in artistSpans) artistSpans.add(artistName)
                        }
                        for (k in artistWords.indices) {
                            claimed[i + k] = true
                            artistClaimed[i + k] = true
                        }
                        i += artistWords.size
                        continue
                    }
                }
                i++
            }
        }

        // Walk remaining tokens per clause with explicit phrase/stem boundaries and negation tracking.
        val requestedVibes = linkedSetOf<DjVibeTag>()
        val excludedVibes = linkedSetOf<DjVibeTag>()
        val negatedTokenIndices = BooleanArray(tokens.size)
        var wantsFast = false
        var negatedFast = false
        var wantsSlow = false
        var negatedSlow = false
        var wantsHighEnergy = false
        var wantsInstrumental = false
        var explicitNoVocals = false
        var negatedInstrumental = false
        var wantsVocal = false
        var timeHint: TimeBucket? = null

        var i = 0
        var activeNegation = false
        var negationMatchedCue = false
        var currentClause = -1

        while (i < tokens.size) {
            val tok = tokens[i]
            if (tok.clauseIndex != currentClause) {
                currentClause = tok.clauseIndex
                activeNegation = false
                negationMatchedCue = false
            }
            if (claimed[i]) {
                if (negationMatchedCue) {
                    activeNegation = false
                    negationMatchedCue = false
                }
                i++
                continue
            }

            val word = tok.text
            if (word in CONTRAST_TOKENS) {
                activeNegation = false
                negationMatchedCue = false
                i++
                continue
            }
            if (word in NEGATION_TOKENS) {
                activeNegation = true
                negationMatchedCue = false
                negatedTokenIndices[i] = true
                i++
                continue
            }
            if (activeNegation && negationMatchedCue && (word == "or" || word == "nor" || word == "and")) {
                negatedTokenIndices[i] = true
                i++
                continue
            }
            if (activeNegation && !negationMatchedCue && word in NEGATION_FILLER_TOKENS) {
                negatedTokenIndices[i] = true
                i++
                continue
            }

            var consumed = 0
            var matchedCue = false
            var matchedOnlyTempoModifier = false

            // 1. Multi-word vibe phrases.
            for (lex in VIBE_LEXICONS) {
                for (phrase in lex.phrases) {
                    if (matchesPhraseAt(tokens, i, phrase, claimed)) {
                        if (activeNegation) excludedVibes += lex.tag else requestedVibes += lex.tag
                        consumed = maxOf(consumed, phrase.size)
                        matchedCue = true
                    }
                }
            }
            // 2. Multi-word tempo phrases.
            for (phrase in FAST_PHRASES) {
                if (matchesPhraseAt(tokens, i, phrase, claimed)) {
                    if (activeNegation) negatedFast = true else wantsFast = true
                    consumed = maxOf(consumed, phrase.size)
                    matchedCue = true
                    matchedOnlyTempoModifier = true
                }
            }
            for (phrase in SLOW_PHRASES) {
                if (matchesPhraseAt(tokens, i, phrase, claimed)) {
                    if (activeNegation) negatedSlow = true else wantsSlow = true
                    consumed = maxOf(consumed, phrase.size)
                    matchedCue = true
                    matchedOnlyTempoModifier = true
                }
            }
            // 3. Multi-word vocal phrases.
            for (phrase in INSTRUMENTAL_PHRASES) {
                if (matchesPhraseAt(tokens, i, phrase, claimed)) {
                    if (activeNegation) negatedInstrumental = true else wantsInstrumental = true
                    consumed = maxOf(consumed, phrase.size)
                    matchedCue = true
                }
            }
            for (phrase in VOCAL_PHRASES) {
                if (matchesPhraseAt(tokens, i, phrase, claimed)) {
                    if (activeNegation) {
                        wantsInstrumental = true
                        explicitNoVocals = true
                    } else {
                        wantsVocal = true
                    }
                    consumed = maxOf(consumed, phrase.size)
                    matchedCue = true
                }
            }
            // 4. Multi-word time phrases (only when not negated).
            if (!activeNegation && timeHint == null) {
                for ((bucket, rules) in TIME_RULES) {
                    for (phrase in rules.second) {
                        if (matchesPhraseAt(tokens, i, phrase, claimed)) {
                            timeHint = bucket
                            consumed = maxOf(consumed, phrase.size)
                            matchedCue = true
                            break
                        }
                    }
                    if (timeHint != null) break
                }
            }

            if (consumed > 0) {
                if (activeNegation) {
                    for (k in 0 until consumed) negatedTokenIndices[i + k] = true
                    negationMatchedCue = !matchedOnlyTempoModifier
                    val nextWord = tokens.getOrNull(i + consumed)
                        ?.takeIf { it.clauseIndex == currentClause }
                        ?.text
                    if (!matchedOnlyTempoModifier && nextWord != "or" && nextWord != "nor" && nextWord != "and") {
                        activeNegation = false
                        negationMatchedCue = false
                    }
                }
                i += consumed
                continue
            }

            // 5. Single-token exact / explicit-stem cues.
            for (lex in VIBE_LEXICONS) {
                if (lex.matchesSingleToken(word)) {
                    if (activeNegation) excludedVibes += lex.tag else requestedVibes += lex.tag
                    matchedCue = true
                }
            }
            if (word in FAST_EXACT_TOKENS) {
                if (activeNegation) negatedFast = true else wantsFast = true
                matchedCue = true
            }
            if (word in SLOW_EXACT_TOKENS) {
                if (activeNegation) negatedSlow = true else wantsSlow = true
                matchedCue = true
            }
            if (word in HIGH_ENERGY_TOKENS && !activeNegation) {
                wantsHighEnergy = true
                matchedCue = true
            }
            if (word in INSTRUMENTAL_TOKENS) {
                if (activeNegation) negatedInstrumental = true else wantsInstrumental = true
                matchedCue = true
            }
            if (word in VOCAL_TOKENS) {
                if (activeNegation) {
                    wantsInstrumental = true
                    explicitNoVocals = true
                } else {
                    wantsVocal = true
                }
                matchedCue = true
            }
            if (!activeNegation && timeHint == null) {
                for ((bucket, rules) in TIME_RULES) {
                    if (word in rules.first) {
                        timeHint = bucket
                        break
                    }
                }
            }

            if (activeNegation) {
                if (matchedCue) {
                    negatedTokenIndices[i] = true
                    negationMatchedCue = true
                    // Keep negation alive only if the next token in the clause is a chaining conjunction.
                    val nextWord = tokens.getOrNull(i + 1)
                        ?.takeIf { it.clauseIndex == currentClause }
                        ?.text
                    if (nextWord != "or" && nextWord != "nor" && nextWord != "and") {
                        activeNegation = false
                        negationMatchedCue = false
                    }
                } else {
                    // Non-cue token after negation ends the negation span cleanly.
                    activeNegation = false
                    negationMatchedCue = false
                }
            }
            i++
        }

        // Resolve conflicts and build editable clarifications.
        val conflicts = ArrayList<DjPromptConflict>()
        val disclosures = ArrayList<String>()

        // Explicit BPM bounds & disclosures.
        val hasExplicitBpm = bpmSpecs.isNotEmpty()
        val validBpmSpecs = bpmSpecs.filter { it.min != null && it.max != null }
        bpmSpecs.mapNotNullTo(disclosures) { it.disclosure }

        var bpmMin: Double? = validBpmSpecs.firstOrNull()?.min
        var bpmMax: Double? = validBpmSpecs.firstOrNull()?.max

        // Active vibes: exclusions always win over requested tags so no excluded tag remains active.
        val selfConflictedVibes = requestedVibes.intersect(excludedVibes)
        val vibes = linkedSetOf<DjVibeTag>().apply {
            addAll(requestedVibes)
            removeAll(excludedVibes)
        }

        // Vocal preference resolution.
        var vocalPreference = when {
            wantsInstrumental && negatedInstrumental -> VocalPreference.ANY
            wantsInstrumental && wantsVocal -> if (explicitNoVocals) VocalPreference.INSTRUMENTAL else VocalPreference.ANY
            wantsInstrumental -> VocalPreference.INSTRUMENTAL
            wantsVocal -> VocalPreference.VOCAL
            else -> VocalPreference.ANY
        }

        // Conflict 1: same vibe both requested and excluded.
        for (tag in selfConflictedVibes) {
            val keepExcludedPrompt = buildClarifiedPrompt(
                vibes = vibes,
                excludedVibes = excludedVibes,
                artistSpans = artistSpans,
                bpmMin = bpmMin,
                bpmMax = bpmMax,
                hasExplicitBpm = hasExplicitBpm,
                vocalPreference = vocalPreference,
                timeHint = timeHint,
            )
            val keepIncludedPrompt = buildClarifiedPrompt(
                vibes = vibes + tag,
                excludedVibes = excludedVibes - tag,
                artistSpans = artistSpans,
                bpmMin = bpmMin,
                bpmMax = bpmMax,
                hasExplicitBpm = hasExplicitBpm,
                vocalPreference = vocalPreference,
                timeHint = timeHint,
            )
            conflicts.add(
                DjPromptConflict(
                    summary = "Conflicting cue: ${tag.displayName} was both requested and excluded",
                    options = listOf(
                        DjClarificationOption("Exclude ${tag.displayName}", keepExcludedPrompt),
                        DjClarificationOption("Keep ${tag.displayName}", keepIncludedPrompt),
                    ),
                ),
            )
        }

        // Conflict 2: opposing vibe pairs.
        for ((a, b) in OPPOSING_VIBE_PAIRS) {
            if (a in vibes && b in vibes) {
                val keepAPrompt = buildClarifiedPrompt(
                    vibes = vibes - b,
                    excludedVibes = excludedVibes,
                    artistSpans = artistSpans,
                    bpmMin = bpmMin,
                    bpmMax = bpmMax,
                    hasExplicitBpm = hasExplicitBpm,
                    vocalPreference = vocalPreference,
                    timeHint = timeHint,
                )
                val keepBPrompt = buildClarifiedPrompt(
                    vibes = vibes - a,
                    excludedVibes = excludedVibes,
                    artistSpans = artistSpans,
                    bpmMin = bpmMin,
                    bpmMax = bpmMax,
                    hasExplicitBpm = hasExplicitBpm,
                    vocalPreference = vocalPreference,
                    timeHint = timeHint,
                )
                conflicts.add(
                    DjPromptConflict(
                        summary = "Conflicting cues: ${a.displayName} vs ${b.displayName}",
                        options = listOf(
                            DjClarificationOption("Keep ${a.displayName}", keepAPrompt),
                            DjClarificationOption("Keep ${b.displayName}", keepBPrompt),
                        ),
                    ),
                )
            }
        }

        // Conflict 3: vocal preference contradiction.
        if ((wantsInstrumental && wantsVocal) || (wantsInstrumental && negatedInstrumental)) {
            val keepInstrumental = buildClarifiedPrompt(
                vibes = vibes,
                excludedVibes = excludedVibes,
                artistSpans = artistSpans,
                bpmMin = bpmMin,
                bpmMax = bpmMax,
                hasExplicitBpm = hasExplicitBpm,
                vocalPreference = VocalPreference.INSTRUMENTAL,
                timeHint = timeHint,
            )
            val keepVocals = buildClarifiedPrompt(
                vibes = vibes,
                excludedVibes = excludedVibes,
                artistSpans = artistSpans,
                bpmMin = bpmMin,
                bpmMax = bpmMax,
                hasExplicitBpm = hasExplicitBpm,
                vocalPreference = VocalPreference.VOCAL,
                timeHint = timeHint,
            )
            conflicts.add(
                DjPromptConflict(
                    summary = "Conflicting vocal cues: Instrumental vs Vocal-Forward",
                    options = listOf(
                        DjClarificationOption("Keep Instrumental", keepInstrumental),
                        DjClarificationOption("Keep Vocals", keepVocals),
                    ),
                ),
            )
        }

        // Conflict 4: tempo cue contradiction (fast vs slow, or requested & negated same tempo).
        if ((wantsFast && wantsSlow) || (wantsFast && negatedFast) || (wantsSlow && negatedSlow)) {
            val summary = when {
                wantsFast && wantsSlow -> "Conflicting tempo cues: fast vs slow"
                wantsFast && negatedFast -> "Conflicting tempo cue: fast was both requested and excluded"
                else -> "Conflicting tempo cue: slow was both requested and excluded"
            }
            val fastOption = buildClarifiedPrompt(
                vibes = vibes,
                excludedVibes = excludedVibes,
                artistSpans = artistSpans,
                bpmMin = bpmMin,
                bpmMax = bpmMax,
                hasExplicitBpm = hasExplicitBpm,
                vocalPreference = vocalPreference,
                timeHint = timeHint,
                extraKeywords = listOf("fast"),
            )
            val slowOption = buildClarifiedPrompt(
                vibes = vibes,
                excludedVibes = excludedVibes,
                artistSpans = artistSpans,
                bpmMin = bpmMin,
                bpmMax = bpmMax,
                hasExplicitBpm = hasExplicitBpm,
                vocalPreference = vocalPreference,
                timeHint = timeHint,
                extraKeywords = listOf("slow"),
            )
            conflicts.add(
                DjPromptConflict(
                    summary = summary,
                    options = listOf(
                        DjClarificationOption("Keep Fast", fastOption),
                        DjClarificationOption("Keep Slow", slowOption),
                    ),
                ),
            )
            if (wantsFast && negatedFast) wantsFast = false
            if (wantsSlow && negatedSlow) wantsSlow = false
        }

        // Conflict 5: multiple non-overlapping explicit BPM targets.
        if (validBpmSpecs.size >= 2) {
            val first = validBpmSpecs[0]
            val second = validBpmSpecs[1]
            if (first.max!! < second.min!! || second.max!! < first.min!!) {
                val keepFirst = buildClarifiedPrompt(
                    vibes = vibes,
                    excludedVibes = excludedVibes,
                    artistSpans = artistSpans,
                    bpmMin = first.min,
                    bpmMax = first.max,
                    hasExplicitBpm = true,
                    vocalPreference = vocalPreference,
                    timeHint = timeHint,
                )
                val keepSecond = buildClarifiedPrompt(
                    vibes = vibes,
                    excludedVibes = excludedVibes,
                    artistSpans = artistSpans,
                    bpmMin = second.min,
                    bpmMax = second.max,
                    hasExplicitBpm = true,
                    vocalPreference = vocalPreference,
                    timeHint = timeHint,
                )
                conflicts.add(
                    DjPromptConflict(
                        summary = "Conflicting tempo targets: ${first.rawLabel} vs ${second.rawLabel}",
                        options = listOf(
                            DjClarificationOption("Use ${first.rawLabel}", keepFirst),
                            DjClarificationOption("Use ${second.rawLabel}", keepSecond),
                        ),
                    ),
                )
            }
        }

        // Implied BPM only when user did not provide an explicit BPM constraint.
        if (!hasExplicitBpm && bpmMin == null) {
            when {
                (DjVibeTag.WORKOUT in vibes || wantsFast) && !negatedFast -> {
                    bpmMin = 126.0; bpmMax = 172.0
                }
                (DjVibeTag.ENERGETIC in vibes || DjVibeTag.ELECTRONIC in vibes) && !negatedFast -> {
                    bpmMin = 114.0; bpmMax = 148.0
                }
                (DjVibeTag.CHILL in vibes || DjVibeTag.ACOUSTIC in vibes || wantsSlow) && !negatedSlow -> {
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
            DjVibeTag.WORKOUT in vibes || wantsHighEnergy -> 0.85f
            DjVibeTag.ENERGETIC in vibes || DjVibeTag.HAPPY in vibes -> 0.72f
            DjVibeTag.ELECTRONIC in vibes -> 0.68f
            DjVibeTag.DARK in vibes || DjVibeTag.LATE_NIGHT in vibes -> 0.42f
            DjVibeTag.FOCUS in vibes -> 0.36f
            DjVibeTag.CHILL in vibes || DjVibeTag.ACOUSTIC in vibes -> 0.28f
            else -> null
        }

        val keywords = buildList {
            for (idx in tokens.indices) {
                if (bpmClaimed[idx] || artistClaimed[idx] || negatedTokenIndices[idx]) continue
                val word = tokens[idx].text
                if (word.length >= 3 && word !in STOP_WORDS && word !in NEGATION_TOKENS && word.toIntOrNull() == null) {
                    add(word)
                }
            }
        }.distinct()

        return DjPromptIntent(
            rawPrompt = trimmed,
            vibes = vibes,
            bpmMin = bpmMin,
            bpmMax = bpmMax,
            targetEnergy = targetEnergy,
            vocalPreference = vocalPreference,
            timeHint = timeHint,
            keywords = keywords,
            excludedVibes = excludedVibes,
            artistSpans = artistSpans,
            excludedArtistSpans = excludedArtistSpans,
            hasExplicitBpm = hasExplicitBpm,
            excludedSlowTempo = negatedSlow,
            excludedFastTempo = negatedFast,
            conflicts = conflicts,
            disclosures = disclosures.distinct(),
        )
    }

    fun generateSet(
        prompt: String,
        candidates: List<DjCandidate>,
        maxTracks: Int = 20,
        remixSeed: Int = 0,
    ): DjPlaylistResult {
        val knownArtists = candidates.mapNotNull { it.artist.trim().takeIf(String::isNotBlank) }.distinct()
        val intent = parsePrompt(prompt, knownArtists = knownArtists)
        if (candidates.isEmpty()) {
            return DjPlaylistResult(
                title = buildTitle(intent),
                djNote = "Play a few songs or scan local music first — your on-device AI DJ learns straight from this phone.",
                intent = intent,
                tracks = emptyList(),
                averageBpm = null,
                acousticCoverage = 0,
                constraintNotices = intent.disclosures,
            )
        }

        val scored = candidates.map { candidate ->
            val (score, reason) = scoreCandidate(candidate, intent, remixSeed)
            DjSelectedTrack(candidate, score, reason)
        }.sortedByDescending { it.score }

        val candidateArtistTokens = candidates.associate { it.key to tokenizeNormalizedWords(it.artist).toSet() }
        val promptMentionsArtist = intent.artistSpans.isNotEmpty() || intent.keywords.any { kw ->
            candidates.any { candidate -> kw in (candidateArtistTokens[candidate.key] ?: emptySet()) }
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
        val constraintNotices = buildConstraintNotices(intent, candidates, sequenced, acousticCount)

        return DjPlaylistResult(
            title = buildTitle(intent),
            djNote = buildDjNote(intent, sequenced, avgBpm, acousticCount, constraintNotices),
            intent = intent,
            tracks = sequenced,
            averageBpm = avgBpm,
            acousticCoverage = acousticCount,
            constraintNotices = constraintNotices,
        )
    }

    private fun buildConstraintNotices(
        intent: DjPromptIntent,
        candidates: List<DjCandidate>,
        sequenced: List<DjSelectedTrack>,
        acousticCount: Int,
    ): List<String> {
        val notices = ArrayList<String>(intent.disclosures)
        val bpmMin = intent.bpmMin
        val bpmMax = intent.bpmMax
        if (bpmMin != null && bpmMax != null) {
            val rangeLabel = "${bpmMin.roundToInt()}–${bpmMax.roundToInt()} BPM"
            val analyzedBpms = candidates.mapNotNull { it.acoustic?.bpm }
            when {
                analyzedBpms.isEmpty() -> {
                    if (intent.hasExplicitBpm) {
                        notices.add(
                            "Tempo target $rangeLabel could not be verified — no tracks in this library have measured acoustic BPM yet.",
                        )
                    } else {
                        notices.add(
                            "Tempo is unmeasured for these tracks — ranked from metadata and listening history.",
                        )
                    }
                }
                intent.hasExplicitBpm -> {
                    val inRangeCount = analyzedBpms.count { it in bpmMin..bpmMax }
                    if (inRangeCount == 0) {
                        val minAvail = analyzedBpms.min().roundToInt()
                        val maxAvail = analyzedBpms.max().roundToInt()
                        notices.add(
                            "No analyzed tracks match $rangeLabel (measured library range: $minAvail–$maxAvail BPM); showing closest candidates.",
                        )
                    } else if (acousticCount < sequenced.size) {
                        notices.add(
                            "Tempo $rangeLabel verified on $acousticCount of ${sequenced.size} tracks; remaining tracks lack acoustic BPM analysis.",
                        )
                    }
                }
            }
        }
        return notices.distinct()
    }

    private fun scoreCandidate(
        c: DjCandidate,
        intent: DjPromptIntent,
        remixSeed: Int,
    ): Pair<Float, String> {
        var score = 0.25f
        val reasons = ArrayList<String>(3)
        val titleTokens = tokenizeNormalizedWords(c.title).toSet()
        val artistTokens = tokenizeNormalizedWords(c.artist).toSet()
        val albumTokens = tokenizeNormalizedWords(c.album).toSet()
        val allTokens = titleTokens + artistTokens + albumTokens
        val normalizedArtist = tokenizeNormalizedWords(c.artist)

        // 1. Exact artist spans & word-boundary keyword relevance.
        var directArtistHit = false
        var directTextHits = 0
        for (span in intent.artistSpans) {
            val spanWords = tokenizeNormalizedWords(span)
            if (spanWords.isNotEmpty() && (normalizedArtist == spanWords || spanWords.all { it in artistTokens })) {
                score += 2.0f
                directArtistHit = true
            }
        }
        for (excludedSpan in intent.excludedArtistSpans) {
            val spanWords = tokenizeNormalizedWords(excludedSpan)
            if (spanWords.isNotEmpty() && (normalizedArtist == spanWords || spanWords.all { it in artistTokens })) {
                score -= 2.5f
            }
        }
        for (kw in intent.keywords) {
            if (kw in artistTokens) {
                score += 1.40f
                directArtistHit = true
            } else if (kw in titleTokens || kw in albumTokens) {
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

            // Penalize candidates strongly aligned with negated vibes.
            if (DjVibeTag.WORKOUT in intent.excludedVibes && (a.bpm >= 130.0 || a.energy >= 0.72f)) score -= 0.85f
            if (DjVibeTag.ENERGETIC in intent.excludedVibes && a.energy >= 0.70f) score -= 0.75f
            if (DjVibeTag.CHILL in intent.excludedVibes && a.energy <= 0.35f) score -= 0.75f
            if (DjVibeTag.DARK in intent.excludedVibes && a.isMinor) score -= 0.60f
            if (DjVibeTag.HAPPY in intent.excludedVibes && a.isMajor && a.energy >= 0.55f) score -= 0.55f
            if (DjVibeTag.ELECTRONIC in intent.excludedVibes && a.steady && a.bassEnergy > 0.55f) score -= 0.65f
            if (DjVibeTag.ACOUSTIC in intent.excludedVibes && !a.steady && a.bassEnergy < 0.55f) score -= 0.65f
            if (intent.excludedSlowTempo && a.bpm < 95.0) score -= 0.70f
            if (intent.excludedFastTempo && a.bpm > 135.0) score -= 0.70f
        } else {
            // Lexical fallback cues for tracks without cached audio analysis (word-boundary matched).
            if (DjVibeTag.ACOUSTIC in intent.vibes && ("acoustic" in allTokens || "unplugged" in allTokens || "piano" in allTokens)) {
                score += 0.65f
                reasons += "Acoustic cue"
            }
            if (DjVibeTag.ELECTRONIC in intent.vibes && ("remix" in allTokens || "mix" in allTokens || "synth" in allTokens || "club" in allTokens)) {
                score += 0.60f
                reasons += "Electronic cue"
            }
            if (intent.vocalPreference == VocalPreference.INSTRUMENTAL && ("instrumental" in allTokens || "ambient" in allTokens || "ost" in allTokens || "score" in allTokens)) {
                score += 0.75f
                reasons += "Instrumental"
            }
        }

        // Lexical penalty for excluded vibes (works whether or not acoustic analysis is present).
        for (excluded in intent.excludedVibes) {
            val lex = VIBE_LEXICONS.firstOrNull { it.tag == excluded } ?: continue
            if (allTokens.any { lex.matchesSingleToken(it) }) {
                score -= 0.90f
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
            intent.artistSpans.isNotEmpty() -> "${intent.artistSpans.first()} AI Session"
            intent.timeHint != null -> "${intent.timeHint.label} AI Session"
            else -> "Custom AI DJ Set"
        }
    }

    private fun buildDjNote(
        intent: DjPromptIntent,
        tracks: List<DjSelectedTrack>,
        avgBpm: Int?,
        acousticCount: Int,
        constraintNotices: List<String>,
    ): String {
        val vibePart = intent.vibes.take(2).joinToString(" & ") { it.displayName.lowercase(Locale.ROOT) }
            .ifBlank {
                intent.artistSpans.firstOrNull()
                    ?: intent.timeHint?.label?.lowercase(Locale.ROOT)
                    ?: "custom"
            }
        val bpmPart = if (avgBpm != null) " averaging $avgBpm BPM" else ""
        val signalPart = if (acousticCount > 0) {
            "using on-device audio analysis on $acousticCount track${if (acousticCount == 1) "" else "s"}"
        } else {
            "from your on-device listening history & library"
        }
        val base = "${tracks.size} $vibePart tracks$bpmPart, sequenced $signalPart."
        val leadNotice = constraintNotices.firstOrNull()
        return if (leadNotice != null) "$base $leadNotice" else base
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
