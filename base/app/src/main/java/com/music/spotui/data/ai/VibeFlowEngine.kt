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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Four DJ energy trajectories for the on-device Energy-Curve Auto-Sequencer. */
enum class FlowArc(val label: String, val tagline: String) {
    WAVE("Wave", "Warm-up → Peak → Cool-down"),
    PEAK("Peak", "Sustained high-energy workout arc"),
    FLOW("Flow", "Steady, low-distraction focus groove"),
    UNWIND("Unwind", "Smooth wind-down into calm tracks");

    /** Target perceptual energy in 0f..1f at normalized position [t] in 0f..1f. */
    fun targetEnergy(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return when (this) {
            WAVE -> (0.32f + 0.58f * sin(x * PI * 0.85 + 0.15).toFloat()).coerceIn(0.25f, 0.92f)
            PEAK -> (0.72f + 0.22f * sin(x * PI).toFloat()).coerceIn(0.68f, 0.96f)
            FLOW -> (0.48f + 0.06f * cos(x * PI * 2.0).toFloat()).coerceIn(0.40f, 0.58f)
            UNWIND -> (0.78f - 0.54f * x).coerceIn(0.22f, 0.80f)
        }
    }
}

/** Compact acoustic profile read from AutoMix's on-device [TrackAnalysis] cache. */
data class VibeAudio(
    val bpm: Double,
    /** 0..11 major (C = 0), 12..23 minor (A minor = 21); -1 unknown. */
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

    fun vector(): FloatArray = floatArrayOf(
        ((bpm - 60.0) / 120.0).toFloat().coerceIn(0f, 1f),
        energy,
        brightness.coerceIn(0f, 1f),
        vocalDensity.coerceIn(0f, 1f),
        when {
            isMajor -> 1f
            isMinor -> 0f
            else -> 0.5f
        },
    )

    companion object {
        fun fromAnalysis(a: TrackAnalysis): VibeAudio {
            val lowMean = a.barLowDb.asSequence().filter { it.isFinite() }.average().takeIf { !it.isNaN() }?.toFloat() ?: -20f
            val highMean = a.barHighDb.asSequence().filter { it.isFinite() }.average().takeIf { !it.isNaN() }?.toFloat() ?: -26f
            val vocalMean = a.barVocalRisk.asSequence().filter { it.isFinite() }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0.5f
            return VibeAudio(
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

data class VibeTrack(
    val key: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUri: String,
    val spotifyTrackId: String = "",
    val localTrack: LocalTrack? = null,
    val audio: VibeAudio? = null,
) {
    /** Estimated perceptual energy (uses real AutoMix analysis when present, deterministic neutral fallback otherwise). */
    val effectiveEnergy: Float
        get() = audio?.energy ?: (0.35f + (abs(key.hashCode() % 35) / 100f))
}

data class VibeFlowPlan(
    val arc: FlowArc,
    val tracks: List<VibeTrack>,
    /** 0..100 harmonic + tempo smoothness score across adjacent transitions. */
    val smoothnessPercent: Int,
    /** Per-track normalized energy curve (0..1) for visual waveform preview. */
    val energyCurve: List<Float>,
    val analyzedCount: Int,
    val bpmRange: IntRange?,
)

/**
 * Pure-Kotlin on-device DJ engine powering:
 * 1. **Energy-Curve Auto-Sequencer** (Wave / Peak / Flow / Unwind) with Camelot harmonic compatibility.
 * 2. **"Match This Vibe" Instant Local Radio** via 5-D acoustic cosine similarity.
 * 3. **Skip-Aware Smart Shuffle** adapting in-session to skips vs. full listens.
 */
object VibeFlowEngine {
    // Pitch class (0=C..11=B) -> Camelot wheel position (0..11) on circle of fifths.
    private val MAJOR_CAMELOT = intArrayOf(8, 3, 10, 5, 0, 7, 2, 9, 4, 11, 6, 1)
    private val MINOR_CAMELOT = intArrayOf(5, 0, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)

    /**
     * Harmonic distance on the Camelot wheel between two keys (`0..11` major, `12..23` minor).
     * 0 = identical key; 1 = relative major/minor or ±1 fifth (classic DJ harmonic mix); 6 = furthest.
     */
    fun camelotDistance(keyA: Int, keyB: Int): Int {
        if (keyA !in 0..23 || keyB !in 0..23) return 3
        val majorA = keyA < 12
        val majorB = keyB < 12
        val posA = if (majorA) MAJOR_CAMELOT[keyA] else MINOR_CAMELOT[keyA - 12]
        val posB = if (majorB) MAJOR_CAMELOT[keyB] else MINOR_CAMELOT[keyB - 12]
        val diff = abs(posA - posB)
        val circleDist = min(diff, 12 - diff)
        val modePenalty = if (majorA == majorB) 0 else 1
        return (circleDist + modePenalty).coerceAtMost(6)
    }

    fun cosineSimilarity(a: VibeAudio, b: VibeAudio): Double {
        val va = a.vector()
        val vb = b.vector()
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in va.indices) {
            dot += va[i] * vb[i]
            na += va[i] * va[i]
            nb += vb[i] * vb[i]
        }
        val denom = sqrt(na * nb)
        return if (denom > 1e-6) (dot / denom).coerceIn(0.0, 1.0) else 0.0
    }

    /** Transition compatibility in 0.0..1.0 combining BPM match, Camelot harmony, and acoustic similarity. */
    fun transitionScore(a: VibeTrack, b: VibeTrack): Double {
        val aa = a.audio
        val ab = b.audio
        if (aa == null || ab == null) {
            val sameArtist = a.artist.isNotBlank() && a.artist.equals(b.artist, ignoreCase = true)
            return if (sameArtist) 0.55 else 0.72
        }
        // Account for half/double-time BPM compatibility (e.g. 70 BPM <-> 140 BPM).
        val directDiff = abs(aa.bpm - ab.bpm)
        val halfDiff = min(abs(aa.bpm * 2.0 - ab.bpm), abs(aa.bpm - ab.bpm * 2.0))
        val bpmDiff = min(directDiff, halfDiff)
        val bpmScore = (1.0 - (bpmDiff / 36.0).coerceIn(0.0, 1.0))
        val camDist = camelotDistance(aa.key, ab.key)
        val harmonicScore = (1.0 - (camDist / 6.0)).coerceIn(0.0, 1.0)
        val timbreScore = cosineSimilarity(aa, ab)
        return (0.45 * bpmScore + 0.35 * harmonicScore + 0.20 * timbreScore).coerceIn(0.0, 1.0)
    }

    /** Sequences [pool] into a cohesive DJ set following [arc] while maximizing harmonic/BPM flow. */
    fun sequenceByArc(pool: List<VibeTrack>, arc: FlowArc, limit: Int = 25): VibeFlowPlan {
        val unique = pool.distinctBy { it.key }
        if (unique.isEmpty()) {
            return VibeFlowPlan(arc, emptyList(), 0, emptyList(), 0, null)
        }
        val targetSize = min(limit, unique.size)
        val remaining = unique.toMutableList()
        val ordered = ArrayList<VibeTrack>(targetSize)

        // Pick opener closest to arc start energy (for Focus, prefer lower vocal density & steady grid).
        val startTarget = arc.targetEnergy(0f)
        val openerIdx = remaining.indices.minByOrNull { i ->
            val t = remaining[i]
            val energyErr = abs(t.effectiveEnergy - startTarget)
            val focusPenalty = if (arc == FlowArc.FLOW) (t.audio?.vocalDensity ?: 0.5f) * 0.25f else 0f
            energyErr + focusPenalty
        } ?: 0
        ordered += remaining.removeAt(openerIdx)

        while (ordered.size < targetSize && remaining.isNotEmpty()) {
            val prev = ordered.last()
            val progress = ordered.size.toFloat() / (targetSize - 1).coerceAtLeast(1).toFloat()
            val targetE = arc.targetEnergy(progress)
            var bestIdx = 0
            var bestValue = Double.NEGATIVE_INFINITY
            for (i in remaining.indices) {
                val cand = remaining[i]
                val energyFit = 1.0 - abs(cand.effectiveEnergy - targetE).toDouble()
                val flow = transitionScore(prev, cand)
                val sameArtistPenalty = if (cand.artist.isNotBlank() && cand.artist.equals(prev.artist, ignoreCase = true)) -0.45 else 0.0
                val focusBonus = if (arc == FlowArc.FLOW) {
                    val lowVocal = 1.0 - (cand.audio?.vocalDensity?.toDouble() ?: 0.5)
                    val steady = if (cand.audio?.steady == true) 0.12 else 0.0
                    lowVocal * 0.18 + steady
                } else 0.0
                val total = 0.65 * energyFit + 0.35 * flow + sameArtistPenalty + focusBonus
                if (total > bestValue) {
                    bestValue = total
                    bestIdx = i
                }
            }
            ordered += remaining.removeAt(bestIdx)
        }

        val smoothness = if (ordered.size >= 2) {
            val meanFlow = (0 until ordered.lastIndex).map { transitionScore(ordered[it], ordered[it + 1]) }.average()
            (meanFlow * 100.0).roundToInt().coerceIn(50, 99)
        } else 95

        val bpms = ordered.mapNotNull { it.audio?.bpm?.roundToInt() }
        val bpmRange = if (bpms.isNotEmpty()) bpms.min()..bpms.max() else null
        return VibeFlowPlan(
            arc = arc,
            tracks = ordered,
            smoothnessPercent = smoothness,
            energyCurve = ordered.map { it.effectiveEnergy },
            analyzedCount = ordered.count { it.audio != null },
            bpmRange = bpmRange,
        )
    }

    /** Builds an instant acoustic "Match This Vibe" radio starting from [seed]. */
    fun matchVibe(seed: VibeTrack, pool: List<VibeTrack>, limit: Int = 20): List<VibeTrack> {
        val others = pool.distinctBy { it.key }.filterNot { it.key == seed.key }
        if (others.isEmpty()) return listOf(seed)
        val ranked = others.sortedByDescending { cand ->
            val acoustic = transitionScore(seed, cand)
            val artistBonus = if (seed.artist.isNotBlank() && cand.artist.equals(seed.artist, ignoreCase = true)) 0.12 else 0.0
            val albumBonus = if (seed.album.isNotBlank() && cand.album.equals(seed.album, ignoreCase = true)) 0.08 else 0.0
            acoustic + artistBonus + albumBonus
        }
        return (listOf(seed) + ranked).take(limit)
    }

    /** Loads candidate tracks from either Signed-In or Guest local storage + AutoMix audio cache. */
    suspend fun loadCandidates(context: Context, isGuest: Boolean): List<VibeTrack> {
        val listens = if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
        val localTracks = buildList {
            if (isGuest) addAll(GuestListening.recent.value)
            runCatching { addAll(OfflineStore.list().map(OfflineStore::toLocalTrack)) }
            if (LocalMusic.hasPermission(context)) {
                runCatching { addAll(LocalMusic.tracks(context)) }
            }
        }.distinctBy(TrackIdentity::canonicalKeyOf)
        val identities = TrackIdentity.ResolutionContext(localTracks, hasAudioPermission = LocalMusic.hasPermission(context))
        val downloadsBySpId = runCatching {
            OfflineStore.list().associate { it.trackId to OfflineStore.toLocalTrack(it) }
        }.getOrDefault(emptyMap())

        val result = LinkedHashMap<String, VibeTrack>()

        fun cachedAudio(uri: Uri?): VibeAudio? =
            uri?.let { runCatching { AutoMix.cachedFileAnalysis(it) }.getOrNull()?.let(VibeAudio::fromAnalysis) }

        for (listen in listens.asReversed()) {
            if (listen.title.isBlank()) continue
            val sp = listen.spotifyId()
            val identity = TrackIdentity.normalizeListen(listen, identities)
            if (identity.ambiguousLegacyHash) continue
            val canonical = identity.canonicalKey
            if (result.containsKey(canonical)) continue
            val local = if (sp.isNotBlank()) downloadsBySpId[sp] else TrackIdentity.resolveLocalTrack(
                canonical, identity.mediaUri, identity.mediaStoreId, ctx = identities,
            )
            val audio = cachedAudio(local?.uri)
            result[canonical] = VibeTrack(
                key = canonical,
                title = listen.title,
                artist = listen.artist,
                album = listen.album,
                coverUri = listen.cover.ifBlank { local?.artUri?.toString().orEmpty() },
                spotifyTrackId = sp,
                localTrack = local,
                audio = audio,
            )
            if (result.size >= 150) break
        }

        // Supplement with local/downloaded tracks not yet in ListenHistory (works great for offline FLAC libraries & Guest).
        for (track in localTracks) {
            if (result.size >= 180) break
            val sp = if (track.uri.scheme == "myspoti-ext") track.uri.lastPathSegment.orEmpty() else ""
            val canonical = TrackIdentity.canonicalKeyOf(track)
            if (result.containsKey(canonical)) continue
            result[canonical] = VibeTrack(
                key = canonical,
                title = track.title,
                artist = track.artist,
                album = track.album,
                coverUri = track.artUri.toString(),
                spotifyTrackId = sp,
                localTrack = track,
                audio = cachedAudio(track.uri),
            )
        }
        return result.values.toList()
    }
}

/**
 * In-session Skip-Aware Smart Shuffler:
 * Tracks rapid skips vs. completed plays and smoothly steers upcoming tracks toward the user's
 * preferred energy/BPM region while softly cooling down skipped artists.
 */
class SkipAwareShuffler {
    private var desiredEnergy: Float = 0.55f
    private var desiredBpm: Double = 112.0
    private val cooledArtists = LinkedHashMap<String, Int>()

    val targetEnergy: Float get() = desiredEnergy
    val targetBpm: Double get() = desiredBpm

    /** Records an early skip: pushes desired energy/BPM away from the skipped track. */
    fun recordSkip(track: VibeTrack) {
        val e = track.effectiveEnergy
        desiredEnergy = (desiredEnergy + (0.5f - e) * 0.45f).coerceIn(0.15f, 0.90f)
        track.audio?.let { a ->
            val delta = if (a.bpm >= desiredBpm) -12.0 else 10.0
            desiredBpm = (desiredBpm + delta).coerceIn(72.0, 155.0)
        }
        val artist = track.artist.lowercase().trim()
        if (artist.isNotBlank()) {
            cooledArtists[artist] = (cooledArtists[artist] ?: 0) + 1
        }
    }

    /** Records a completed listen: anchors desired energy/BPM closer to the enjoyed track. */
    fun recordCompleted(track: VibeTrack) {
        desiredEnergy = (desiredEnergy * 0.65f + track.effectiveEnergy * 0.35f).coerceIn(0.15f, 0.90f)
        track.audio?.let { a ->
            desiredBpm = (desiredBpm * 0.65 + a.bpm * 0.35).coerceIn(72.0, 155.0)
        }
        cooledArtists.remove(track.artist.lowercase().trim())
    }

    /** Re-ranks [upcoming] according to the live in-session energy/BPM drift and skip cooldowns. */
    fun rankUpcoming(upcoming: List<VibeTrack>): List<VibeTrack> = upcoming.sortedByDescending { track ->
        val energyMatch = 1.0 - abs(track.effectiveEnergy - desiredEnergy).toDouble()
        val bpmMatch = track.audio?.let { a ->
            1.0 - (abs(a.bpm - desiredBpm) / 50.0).coerceIn(0.0, 1.0)
        } ?: 0.5
        val cooldown = (cooledArtists[track.artist.lowercase().trim()] ?: 0) * 0.40
        (0.60 * energyMatch + 0.40 * bpmMatch) - cooldown
    }

    fun reset() {
        desiredEnergy = 0.55f
        desiredBpm = 112.0
        cooledArtists.clear()
    }
}
