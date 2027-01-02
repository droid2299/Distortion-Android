package com.music.spotui.data.ai

import android.content.Context
import android.net.Uri
import app.myspoti.automix.TrackAnalysis
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.TrackIdentity
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.local.spotifyId
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.writeTextSafely
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.math.exp

enum class TrackMood(val label: String, val tagline: String) {
    CHILL("Chill", "Laid-back & easygoing"),
    ENERGETIC("Energetic", "Upbeat & high-momentum"),
    DARK("Dark", "Moody & nocturnal"),
    HAPPY("Happy", "Bright & uplifting"),
    FOCUS("Focus", "Steady & low-distraction"),
    WORKOUT("Workout", "Fast-tempo & driving"),
    ACOUSTIC("Acoustic", "Warm & organic"),
    ELECTRONIC("Electronic", "Crisp, steady & bass-rich"),
}

enum class MoodSignalSource {
    /** Classified from on-device AutoMix acoustic analysis (BPM, key, energy, vocal density). */
    ACOUSTIC,
    /** Classified from listening time-of-day context and metadata cues. */
    CONTEXT,
    /** Manually pinned by the user on this device. */
    USER_PINNED,
}

data class MoodAcousticInput(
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
        fun fromAnalysis(a: TrackAnalysis): MoodAcousticInput {
            val lowMean = a.barLowDb.asSequence().filter { it.isFinite() }.average().takeIf { !it.isNaN() }?.toFloat() ?: -20f
            val highMean = a.barHighDb.asSequence().filter { it.isFinite() }.average().takeIf { !it.isNaN() }?.toFloat() ?: -26f
            val vocalMean = a.barVocalRisk.asSequence().filter { it.isFinite() }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0.5f
            return MoodAcousticInput(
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

data class TaggedTrack(
    val key: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUri: String,
    val spotifyTrackId: String = "",
    val localTrack: LocalTrack? = null,
    val moods: List<TrackMood>,
    val confidence: Float,
    val signalSource: MoodSignalSource,
)

/**
 * Pure-Kotlin on-device audio mood tagger.
 * Uses AutoMix acoustic vectors when cached and gracefully blends listening-hour & metadata cues
 * so every local, downloaded, and history track is immediately filterable by mood.
 */
object MoodClassifier {

    fun classify(
        title: String,
        album: String = "",
        folder: String = "",
        acoustic: MoodAcousticInput? = null,
        peakHour: Int? = null,
        pinnedMoods: List<TrackMood> = emptyList(),
    ): Triple<List<TrackMood>, Float, MoodSignalSource> {
        if (pinnedMoods.isNotEmpty()) {
            return Triple(pinnedMoods.distinct().take(2), 1.0f, MoodSignalSource.USER_PINNED)
        }
        val scores = EnumMapScore()

        if (acoustic != null) {
            val e = acoustic.energy
            val bpm = acoustic.bpm
            val bass = acoustic.bassEnergy
            val bright = acoustic.brightness
            val vocal = acoustic.vocalDensity
            val steady = if (acoustic.steady) 1f else 0f

            // Gaussian / feature-space scoring across all 8 moods.
            scores.add(TrackMood.CHILL, (1f - e) * 1.1f + (if (bpm < 106.0) 0.45f else 0f) + (1f - bass) * 0.25f)
            scores.add(TrackMood.ENERGETIC, e * 1.15f + (if (bpm >= 115.0) 0.45f else 0f) + bright * 0.30f)
            scores.add(TrackMood.DARK, (if (acoustic.isMinor) 0.75f else 0.10f) + (1f - bright) * 0.65f + bass * 0.35f)
            scores.add(TrackMood.HAPPY, (if (acoustic.isMajor) 0.75f else 0.10f) + bright * 0.55f + e * 0.45f)
            scores.add(TrackMood.FOCUS, (1f - vocal) * 0.85f + steady * 0.45f + gaussian(e, 0.48f, 0.20f) * 0.60f)
            scores.add(TrackMood.WORKOUT, (if (bpm >= 122.0) 0.85f else 0f) + e * 0.80f + bass * 0.45f)
            scores.add(TrackMood.ACOUSTIC, (1f - bass) * 0.55f + (1f - steady) * 0.55f + vocal * 0.35f + gaussian(e, 0.42f, 0.22f) * 0.40f)
            scores.add(TrackMood.ELECTRONIC, steady * 0.65f + bass * 0.55f + bright * 0.40f + (if (bpm in 116.0..145.0) 0.45f else 0f))
        }

        // Blend lexical & listening-context priors (stronger when acoustic analysis isn't cached yet).
        val text = "$title $album $folder".lowercase()
        val cueWeight = if (acoustic != null) 0.30f else 1.0f
        fun matchAny(vararg words: String) = words.any { text.contains(it) }

        if (matchAny("chill", "lofi", "lo-fi", "sleep", "calm", "ambient", "rain", "soft", "slow", "sunset")) {
            scores.add(TrackMood.CHILL, 0.95f * cueWeight)
        }
        if (matchAny("acoustic", "unplugged", "piano", "guitar", "folk", "ballad", "live")) {
            scores.add(TrackMood.ACOUSTIC, 0.95f * cueWeight)
        }
        if (matchAny("remix", "club", "synth", "house", "techno", "edm", "electro", "dance", "dubstep", "trance")) {
            scores.add(TrackMood.ELECTRONIC, 0.95f * cueWeight)
        }
        if (matchAny("workout", "gym", "run", "pump", "beast", "power", "hype", "fast", "sprint")) {
            scores.add(TrackMood.WORKOUT, 0.95f * cueWeight)
            scores.add(TrackMood.ENERGETIC, 0.55f * cueWeight)
        }
        if (matchAny("dark", "night", "midnight", "shadow", "sad", "heartbreak", "blue", "melancholy", "noir")) {
            scores.add(TrackMood.DARK, 0.90f * cueWeight)
        }
        if (matchAny("happy", "sun", "summer", "smile", "joy", "good", "bright", "love", "party")) {
            scores.add(TrackMood.HAPPY, 0.85f * cueWeight)
        }
        if (matchAny("study", "focus", "instrumental", "classical", "score", "ost", "soundtrack", "piano")) {
            scores.add(TrackMood.FOCUS, 0.90f * cueWeight)
        }

        if (peakHour != null) {
            when (peakHour) {
                in 22..23, in 0..4 -> {
                    scores.add(TrackMood.DARK, 0.45f * cueWeight)
                    scores.add(TrackMood.CHILL, 0.45f * cueWeight)
                }
                in 5..10 -> {
                    scores.add(TrackMood.HAPPY, 0.40f * cueWeight)
                    scores.add(TrackMood.ACOUSTIC, 0.35f * cueWeight)
                }
                in 11..16 -> {
                    scores.add(TrackMood.FOCUS, 0.40f * cueWeight)
                    scores.add(TrackMood.ENERGETIC, 0.35f * cueWeight)
                }
                else -> {
                    scores.add(TrackMood.ENERGETIC, 0.40f * cueWeight)
                    scores.add(TrackMood.ELECTRONIC, 0.30f * cueWeight)
                }
            }
        }

        // Deterministic fallback if no signal fired so every track gets a clean mood tag.
        if (scores.maxValue() <= 0.05f) {
            val idx = kotlin.math.abs(text.hashCode()) % TrackMood.entries.size
            scores.add(TrackMood.entries[idx], 0.55f)
        }

        val ranked = scores.ranked()
        val top = ranked.first()
        val second = ranked.getOrNull(1)
        val picked = buildList {
            add(top.first)
            if (second != null && second.second >= top.second * 0.78f) add(second.first)
        }
        val conf = if (acoustic != null) (top.second / (top.second + 0.65f)).coerceIn(0.60f, 0.98f)
        else (top.second / (top.second + 0.90f)).coerceIn(0.40f, 0.82f)
        val source = if (acoustic != null) MoodSignalSource.ACOUSTIC else MoodSignalSource.CONTEXT
        return Triple(picked, conf, source)
    }

    private fun gaussian(x: Float, mean: Float, sigma: Float): Float {
        val d = (x - mean) / sigma
        return exp((-0.5f * d * d).toDouble()).toFloat()
    }

    private class EnumMapScore {
        private val map = FloatArray(TrackMood.entries.size)
        fun add(mood: TrackMood, delta: Float) { map[mood.ordinal] += delta.coerceAtLeast(0f) }
        fun maxValue(): Float = map.maxOrNull() ?: 0f
        fun ranked(): List<Pair<TrackMood, Float>> =
            TrackMood.entries.map { it to map[it.ordinal] }.sortedByDescending { it.second }
    }
}

/** Persisted user mood overrides + loader across Signed-In and Guest libraries. */
object MoodTagStore {
    private const val MAX_ENTRIES = 50_000
    private val lock = Any()
    private var file: File? = null
    private var overrides: MutableMap<String, List<TrackMood>>? = null

    private fun ensureLoaded(context: Context): MutableMap<String, List<TrackMood>> = synchronized(lock) {
        if (com.music.spotui.data.local.BackupWriteFence.isRecoveryRequired()) {
            overrides = null
            return@synchronized LinkedHashMap()
        }
        val target = File(context.applicationContext.filesDir, "mood_tags.json")
        val sameTarget = runCatching { file?.canonicalFile == target.canonicalFile }.getOrDefault(false)
        if (sameTarget) overrides?.let { return it }
        file = target
        val loaded = LinkedHashMap<String, List<TrackMood>>()
        if (target.isFile) {
            runCatching {
                val root = JSONObject(target.readText())
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val arr = root.optJSONArray(k) ?: continue
                    val list = (0 until arr.length()).mapNotNull { i ->
                        TrackMood.entries.firstOrNull { it.name == arr.optString(i) }
                    }
                    if (list.isNotEmpty()) loaded[k] = list
                }
            }
        }
        overrides = loaded
        loaded
    }

    fun pinMood(context: Context, trackKey: String, mood: TrackMood) {
        if (!com.music.spotui.data.local.BackupWriteFence.tryEnterEdit()) return
        try {
            synchronized(lock) {
                val map = ensureLoaded(context)
                map[trackKey] = listOf(mood)
                persistLocked(map)
            }
        } finally {
            com.music.spotui.data.local.BackupWriteFence.exitEdit()
        }
    }

    /**
     * Strictly decodes and validates a mood tags JSON object for backup import before any store
     * mutation. Accepts `{}` as an explicit empty map; rejects malformed JSON, blank keys,
     * non-array values, empty mood arrays, or unknown [TrackMood] enum names.
     */
    internal fun parseStrict(json: String): LinkedHashMap<String, List<TrackMood>> {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid backup section 'moodTags': expected JSON object", e)
        }
        val total = root.length()
        if (total > MAX_ENTRIES) {
            throw IllegalArgumentException("Invalid backup section 'moodTags' (total $total rows): exceeds limit $MAX_ENTRIES")
        }
        val incoming = LinkedHashMap<String, List<TrackMood>>(total)
        val keys = root.keys()
        var row = 0
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.isBlank()) {
                throw IllegalArgumentException("Invalid backup section 'moodTags' at row $row (total $total rows): blank track key")
            }
            val values = root.opt(key) as? JSONArray
                ?: throw IllegalArgumentException("Invalid backup section 'moodTags' at row $row (total $total rows): expected JSON array of moods")
            if (values.length() == 0) {
                throw IllegalArgumentException("Invalid backup section 'moodTags' at row $row (total $total rows): empty mood list")
            }
            val moods = ArrayList<TrackMood>(values.length())
            for (i in 0 until values.length()) {
                val rawMood = values.opt(i) as? String
                    ?: throw IllegalArgumentException("Invalid backup section 'moodTags' at row $row (total $total rows): non-string mood at index $i")
                val mood = TrackMood.entries.firstOrNull { it.name == rawMood }
                    ?: throw IllegalArgumentException("Invalid backup section 'moodTags' at row $row (total $total rows): unknown mood '$rawMood'")
                moods += mood
            }
            incoming[key] = moods.distinct()
            row++
        }
        return incoming
    }

    /** Applies an already-validated mood override map atomically through the store lock and cache. */
    internal fun applyParsed(
        context: Context,
        parsed: Map<String, List<TrackMood>>,
        replace: Boolean,
        bypassFence: Boolean = false,
        sync: Boolean = false,
        onSerialized: (String) -> Unit = {},
    ): Boolean {
        if (!bypassFence && !com.music.spotui.data.local.BackupWriteFence.tryEnterEdit()) return false
        return try {
            synchronized(lock) {
                val current = ensureLoaded(context)
                val result = if (replace) LinkedHashMap(parsed) else LinkedHashMap(current).apply {
                    parsed.forEach { (key, value) -> putIfAbsent(key, value) }
                }
                val target = file ?: return@synchronized false
                if (target.exists() && !target.isFile) return@synchronized false
                val output = JSONObject().apply { result.forEach { (key, moods) -> put(key, JSONArray(moods.map { it.name })) } }
                val text = output.toString()
                onSerialized(text)
                val written = runCatching { writeTextSafely(target, text, sync = sync); true }.getOrDefault(false)
                if (!written) return@synchronized false
                overrides = result
                true
            }
        } finally {
            if (!bypassFence) com.music.spotui.data.local.BackupWriteFence.exitEdit()
        }
    }

    internal fun clearInMemoryForRecoveryBlock() = synchronized(lock) {
        overrides = null
    }

    internal fun reloadAfterRecovery(context: Context) = synchronized(lock) {
        overrides = null
        file = null
        ensureLoaded(context)
        Unit
    }

    /** Restore through the same lock and cache used by edits, so later pins cannot undo it. */
    fun importJson(context: Context, json: String, replace: Boolean): Boolean {
        val parsed = runCatching { parseStrict(json) }.getOrNull() ?: return false
        return applyParsed(context, parsed, replace)
    }

    private fun persistLocked(map: Map<String, List<TrackMood>>) {
        val target = file ?: return
        val root = JSONObject()
        map.forEach { (k, list) -> root.put(k, JSONArray(list.map { it.name })) }
        runCatching { writeTextSafely(target, root.toString(), sync = false) }
    }

    suspend fun loadTaggedLibrary(context: Context, isGuest: Boolean): List<TaggedTrack> {
        if (com.music.spotui.data.local.BackupWriteFence.isRecoveryRequired()) return emptyList()
        val pinned = synchronized(lock) { ensureLoaded(context).toMap() }
        val listens = if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
        val zone = ZoneId.systemDefault()
        val localTracks = buildList {
            if (isGuest) addAll(GuestListening.recent.value)
            runCatching { addAll(OfflineStore.list().map(OfflineStore::toLocalTrack)) }
            if (LocalMusic.hasPermission(context)) {
                runCatching { addAll(LocalMusic.tracks(context)) }
            }
        }.distinctBy(TrackIdentity::canonicalKeyOf)
        val identities = TrackIdentity.ResolutionContext(localTracks, hasAudioPermission = LocalMusic.hasPermission(context))
        val peakHourByKey = listens
            .groupBy { l -> TrackIdentity.canonicalRecordingKey(l, identities) }
            .mapValues { (_, events) ->
                events.groupingBy { Instant.ofEpochMilli(it.atMs).atZone(zone).hour }
                    .eachCount().maxByOrNull { it.value }?.key
            }

        val downloadsBySpId = runCatching {
            OfflineStore.list().associate { it.trackId to OfflineStore.toLocalTrack(it) }
        }.getOrDefault(emptyMap())

        fun cachedAcoustic(uri: Uri?): MoodAcousticInput? =
            uri?.let { runCatching { AutoMix.cachedFileAnalysis(it) }.getOrNull()?.let(MoodAcousticInput::fromAnalysis) }

        val out = LinkedHashMap<String, TaggedTrack>()
        for (listen in listens.asReversed()) {
            if (listen.title.isBlank()) continue
            val sp = listen.spotifyId()
            val identity = TrackIdentity.normalizeListen(listen, identities)
            if (identity.ambiguousLegacyHash) continue
            val canonical = identity.canonicalKey
            if (out.containsKey(canonical)) continue
            val local = if (sp.isNotBlank()) downloadsBySpId[sp] else TrackIdentity.resolveLocalTrack(
                canonical, identity.mediaUri, identity.mediaStoreId, ctx = identities,
            )
            val (moods, conf, src) = MoodClassifier.classify(
                title = listen.title,
                album = listen.album,
                folder = local?.folder.orEmpty(),
                acoustic = cachedAcoustic(local?.uri),
                peakHour = peakHourByKey[canonical],
                pinnedMoods = (pinned[canonical] ?: pinned[listen.key]).orEmpty(),
            )
            out[canonical] = TaggedTrack(
                key = canonical,
                title = listen.title,
                artist = listen.artist,
                album = listen.album,
                coverUri = listen.cover.ifBlank { local?.artUri?.toString().orEmpty() },
                spotifyTrackId = sp,
                localTrack = local,
                moods = moods,
                confidence = conf,
                signalSource = src,
            )
            if (out.size >= 250) break
        }

        for (track in localTracks) {
            if (out.size >= 300) break
            val sp = if (track.uri.scheme == "myspoti-ext") track.uri.lastPathSegment.orEmpty() else ""
            val canonical = TrackIdentity.canonicalKeyOf(track)
            if (out.containsKey(canonical)) continue
            val (moods, conf, src) = MoodClassifier.classify(
                title = track.title,
                album = track.album,
                folder = track.folder,
                acoustic = cachedAcoustic(track.uri),
                peakHour = peakHourByKey[canonical],
                pinnedMoods = pinned[canonical].orEmpty(),
            )
            out[canonical] = TaggedTrack(
                key = canonical,
                title = track.title,
                artist = track.artist,
                album = track.album,
                coverUri = track.artUri.toString(),
                spotifyTrackId = sp,
                localTrack = track,
                moods = moods,
                confidence = conf,
                signalSource = src,
            )
        }
        return out.values.toList()
    }
}
