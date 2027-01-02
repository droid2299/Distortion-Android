package com.music.spotui.data.ai

import android.net.Uri
import app.myspoti.automix.TrackAnalysis
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import kotlin.math.sqrt

/**
 * Compact acoustic summary derived from AutoMix's on-device [TrackAnalysis].
 * All normalized scores lie in 0f..1f so cosine similarity and mood labeling stay fast and pure.
 */
data class AudioProfile(
    val bpm: Double,
    /** 0..11 major (C = 0), 12..23 minor (A minor = 21); -1 unknown. */
    val key: Int,
    val loudnessDb: Double,
    /** Relative low/bass energy, normalized 0..1. */
    val bassEnergy: Float,
    /** Relative high-frequency brightness, normalized 0..1. */
    val brightness: Float,
    /** Mean vocal presence across bars, 0..1. */
    val vocalDensity: Float,
    val steady: Boolean,
    /** Proven measured BPM in 40..240 from acoustic analysis, or null when unsupported/unmeasured (BUG-032). */
    val measuredBpm: Double? = bpm.takeIf { it.isFinite() && it in 40.0..240.0 },
) {
    val isMajor: Boolean get() = key in 0..11
    val isMinor: Boolean get() = key in 12..23
    val hasKey: Boolean get() = key in 0..23

    /** Rough perceptual energy (0..1) combining loudness, tempo, and bass presence. */
    val energy: Float
        get() {
            val loudNorm = ((loudnessDb + 24.0) / 20.0).toFloat().coerceIn(0f, 1f)
            val bpmNorm = ((bpm - 65.0) / 95.0).toFloat().coerceIn(0f, 1f)
            return (0.45f * loudNorm + 0.35f * bpmNorm + 0.20f * bassEnergy).coerceIn(0f, 1f)
        }

    /** Normalized 5-D feature vector for cosine similarity clustering. */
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
        fun fromAnalysis(a: TrackAnalysis): AudioProfile {
            val lowMean = a.barLowDb.meanOr(-20f)
            val highMean = a.barHighDb.meanOr(-26f)
            val vocalMean = a.barVocalRisk.meanOr(0.5f).coerceIn(0f, 1f)
            val bassNorm = ((lowMean + 36f) / 30f).coerceIn(0f, 1f)
            val brightNorm = ((highMean + 42f) / 30f).coerceIn(0f, 1f)
            val validBpm = a.bpm.takeIf { it.isFinite() && it in 40.0..240.0 }
            return AudioProfile(
                bpm = validBpm ?: 110.0,
                key = a.key,
                loudnessDb = a.loudnessDb.takeIf { it.isFinite() } ?: -12.0,
                bassEnergy = bassNorm,
                brightness = brightNorm,
                vocalDensity = vocalMean,
                steady = a.steady,
                measuredBpm = validBpm,
            )
        }

        fun cosineSimilarity(a: AudioProfile, b: AudioProfile): Double {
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
    }
}

private fun FloatArray.meanOr(fallback: Float): Float {
    if (isEmpty()) return fallback
    var sum = 0.0
    var count = 0
    for (v in this) {
        if (v.isFinite()) {
            sum += v
            count++
        }
    }
    return if (count > 0) (sum / count).toFloat() else fallback
}

/**
 * Read-only LRU index over already-cached on-device AutoMix [TrackAnalysis] files.
 * Never triggers audio decoding or network requests.
 */
object LocalAudioFeatureIndex {
    private const val MAX_CACHE = 512
    private val cache = object : LinkedHashMap<String, AudioProfile>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AudioProfile>?) = size > MAX_CACHE
    }

    /**
     * Looks up a cached [AudioProfile] by Spotify track id or local [LocalTrack] URI.
     * Only non-null hits are cached so tracks analyzed or downloaded later are picked up immediately.
     * Safe to call from background threads (`Dispatchers.Default` / `Dispatchers.IO`).
     */
    fun lookup(
        trackKey: String,
        spotifyTrackId: String = "",
        localTrack: LocalTrack? = null,
    ): AudioProfile? = lookup(trackKey, spotifyTrackId, localTrack) { uri ->
        runCatching { AutoMix.cachedFileAnalysis(uri) }.getOrNull()
    }

    internal fun lookup(
        trackKey: String,
        spotifyTrackId: String = "",
        localTrack: LocalTrack? = null,
        analysisLookup: (Uri) -> TrackAnalysis?,
    ): AudioProfile? {
        val uris = buildList<Uri> {
            if (localTrack != null) add(localTrack.uri)
            if (spotifyTrackId.isNotBlank()) {
                runCatching {
                    OfflineStore.list().firstOrNull { it.trackId == spotifyTrackId }?.let {
                        add(OfflineStore.toLocalTrack(it).uri)
                    }
                }
            }
        }
        if (uris.isEmpty()) return null
        synchronized(cache) {
            for (uri in uris) {
                cache[uri.toString()]?.let { return it }
            }
        }
        var found: AudioProfile? = null
        var matchedUri: Uri? = null
        for (uri in uris) {
            val analysis = runCatching { analysisLookup(uri) }.getOrNull()
            if (analysis != null) {
                found = AudioProfile.fromAnalysis(analysis)
                matchedUri = uri
                break
            }
        }
        if (found != null && matchedUri != null) {
            synchronized(cache) { cache[matchedUri.toString()] = found }
        }
        return found
    }

    fun clear() = synchronized(cache) { cache.clear() }
}
