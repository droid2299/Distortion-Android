package com.music.spotui.data.ai

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myspoti.automix.TrackAnalysis
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.SongPlayer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/** Persisted preference for the Smart Sleep Timer's shake-to-extend feature. */
object SleepTimerPref {
    private const val PREFS = "distortion_sleep_prefs"
    private const val KEY_SHAKE = "shake_to_extend"

    var shakeToExtend by mutableStateOf(false)
        private set

    fun init(context: Context) {
        shakeToExtend = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHAKE, false)
    }

    fun setShakeToExtend(context: Context, enabled: Boolean) {
        shakeToExtend = enabled
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHAKE, enabled)
            .apply()
        val active = SongPlayer.sleepEndsAt.value?.let { it > 0L } == true
        SleepShakeWatcher.onTimerStateChanged(context, active)
    }
}

/**
 * Listens to the device accelerometer ONLY while a timed sleep countdown is actively running and
 * [SleepTimerPref.shakeToExtend] is enabled. A deliberate shake extends the sleep timer by
 * [EXTEND_MINUTES] minutes and triggers a gentle confirmation buzz.
 */
object SleepShakeWatcher : SensorEventListener {
    const val EXTEND_MINUTES = 10
    internal const val NET_ACCEL_THRESHOLD = 6.8f
    internal const val DEBOUNCE_MS = 2_500L
    private const val GRAVITY = 9.81f

    private var sensorManager: SensorManager? = null
    private var appContext: Context? = null
    private var registered = false
    private var lastShakeMs = 0L

    fun onTimerStateChanged(context: Context, timerActive: Boolean) {
        val app = context.applicationContext
        appContext = app
        if (!timerActive || !SleepTimerPref.shakeToExtend) {
            unregister()
            return
        }
        register(app)
    }

    private fun register(context: Context) {
        if (registered) return
        val sm = context.getSystemService(SensorManager::class.java) ?: return
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensorManager = sm
        registered = sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun unregister() {
        if (!registered) return
        runCatching { sensorManager?.unregisterListener(this) }
        registered = false
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.values.size < 3) return
        val now = SystemClock.elapsedRealtime()
        if (isShakeDetected(event.values[0], event.values[1], event.values[2], lastShakeMs, now)) {
            lastShakeMs = now
            if (SongPlayer.extendSleepTimer(EXTEND_MINUTES)) {
                appContext?.let(::buzzSoft)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    internal fun isShakeDetected(
        ax: Float,
        ay: Float,
        az: Float,
        lastTriggerMs: Long,
        nowMs: Long,
    ): Boolean {
        if (lastTriggerMs > 0L && nowMs - lastTriggerMs < DEBOUNCE_MS) return false
        val mag = sqrt((ax * ax + ay * ay + az * az).toDouble()).toFloat()
        return abs(mag - GRAVITY) >= NET_ACCEL_THRESHOLD
    }

    private fun buzzSoft(context: Context) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            } ?: return
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
        }
    }
}

data class WindDownTrack(
    val key: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUri: String,
    val spotifyTrackId: String = "",
    val localTrack: LocalTrack? = null,
    val bpm: Double? = null,
    val energy: Float? = null,
    val lateNightPlays: Int = 0,
) {
    /** Estimated calmness score in 0..1 (higher = calmer). */
    val calmScore: Float
        get() {
            val bpmCalm = bpm?.let { ((135.0 - it) / 70.0).toFloat().coerceIn(0f, 1f) }
            val energyCalm = energy?.let { (1f - it).coerceIn(0f, 1f) }
            val lexicalBonus = lexicalCalmBonus(title, album)
            val nightBonus = (lateNightPlays.coerceAtMost(5) / 5f) * 0.25f
            return when {
                bpmCalm != null && energyCalm != null ->
                    (0.50f * energyCalm + 0.35f * bpmCalm + 0.15f * nightBonus + lexicalBonus).coerceIn(0f, 1f)
                energyCalm != null -> (0.75f * energyCalm + 0.25f * nightBonus + lexicalBonus).coerceIn(0f, 1f)
                else -> (0.45f + nightBonus + lexicalBonus).coerceIn(0f, 1f)
            }
        }

    companion object {
        internal fun energyOf(a: TrackAnalysis): Float {
            val loudNorm = (((a.loudnessDb.takeIf { it.isFinite() } ?: -12.0) + 24.0) / 20.0).toFloat().coerceIn(0f, 1f)
            val bpmNorm = (((a.bpm.takeIf { it.isFinite() } ?: 110.0) - 65.0) / 95.0).toFloat().coerceIn(0f, 1f)
            val lowMean = a.barLowDb.asSequence().filter { it.isFinite() }.average()
                .takeIf { !it.isNaN() }?.toFloat() ?: -20f
            val bassNorm = ((lowMean + 36f) / 30f).coerceIn(0f, 1f)
            return (0.45f * loudNorm + 0.35f * bpmNorm + 0.20f * bassNorm).coerceIn(0f, 1f)
        }

        private fun lexicalCalmBonus(title: String, album: String): Float {
            val hay = "$title $album".lowercase(Locale.ROOT)
            val calmWords = listOf("ambient", "sleep", "acoustic", "piano", "rain", "night", "lullaby", "soft", "chill", "lo-fi", "lofi", "slow")
            val hypeWords = listOf("remix", "club", "workout", "metal", "hardstyle", "rave", "sprint")
            var delta = 0f
            if (calmWords.any { hay.contains(it) }) delta += 0.22f
            if (hypeWords.any { hay.contains(it) }) delta -= 0.28f
            return delta
        }
    }
}

/**
 * Builds a descending-energy acoustic wind-down set from the user's on-device listening history
 * and local library (strictly scoped to Signed-In vs. Guest mode).
 */
object SleepWindDownEngine {

    fun buildWindDownQueue(
        candidates: List<WindDownTrack>,
        targetMinutes: Int = 30,
    ): List<WindDownTrack> {
        if (candidates.isEmpty()) return emptyList()
        val desiredCount = (targetMinutes.coerceIn(10, 90) / 3).coerceIn(5, 20)
        // Pick the calmest pool first while keeping artist diversity (max 3 per artist).
        val sortedCalm = candidates.sortedByDescending { it.calmScore }
        val artistCounts = HashMap<String, Int>()
        val selected = ArrayList<WindDownTrack>(minOf(desiredCount, sortedCalm.size))
        for (track in sortedCalm) {
            if (selected.size >= desiredCount) break
            val artistKey = track.artist.lowercase(Locale.ROOT).ifBlank { track.key }
            val count = artistCounts[artistKey] ?: 0
            if (count >= 3) continue
            artistCounts[artistKey] = count + 1
            selected.add(track)
        }
        if (selected.size < minOf(desiredCount, sortedCalm.size)) {
            val seen = selected.mapTo(HashSet()) { it.key }
            for (track in sortedCalm) {
                if (selected.size >= desiredCount) break
                if (seen.add(track.key)) selected.add(track)
            }
        }
        // Sequence from warmest opener (lowest calmScore among the selected calm pool) down to
        // deepest calm (highest calmScore last), creating a natural wind-down arc!
        return selected.sortedBy { it.calmScore }
    }

    suspend fun loadCandidates(context: Context, isGuest: Boolean): List<WindDownTrack> {
        val byKey = LinkedHashMap<String, WindDownTrack>()
        val zone = ZoneId.systemDefault()
        val listens = if (isGuest) ListenHistory.allGuest() else ListenHistory.all()
        for ((key, plays) in listens.groupBy { it.spotifyTrackId.ifBlank { it.key } }) {
            val latest = plays.maxByOrNull { it.atMs } ?: continue
            val nightCount = plays.count {
                val h = Instant.ofEpochMilli(it.atMs).atZone(zone).hour
                h >= 21 || h <= 4
            }
            byKey[key] = WindDownTrack(
                key = key,
                title = latest.title,
                artist = latest.artist,
                album = latest.album,
                coverUri = latest.cover,
                spotifyTrackId = latest.spotifyTrackId,
                lateNightPlays = nightCount,
            )
        }

        if (isGuest) {
            for (t in GuestListening.recent.value) {
                val sid = if (t.uri.scheme == "myspoti-ext" && t.uri.authority == "track") {
                    t.uri.lastPathSegment.orEmpty()
                } else ""
                val key = sid.ifBlank { t.uri.toString() }
                val a = runCatching { AutoMix.analysis(t.uri) }.getOrNull()
                val existing = byKey[key]
                byKey[key] = (existing ?: WindDownTrack(
                    key = key,
                    title = t.title,
                    artist = t.artist,
                    album = t.album,
                    coverUri = t.artUri.toString(),
                    spotifyTrackId = sid,
                )).copy(
                    localTrack = existing?.localTrack ?: t,
                    bpm = existing?.bpm ?: a?.bpm?.takeIf { it.isFinite() && it in 40.0..240.0 },
                    energy = existing?.energy ?: a?.let(WindDownTrack::energyOf),
                )
            }
        } else {
            val offline = runCatching { OfflineStore.tracks.values.filterNot { it.isEpisode } }.getOrDefault(emptyList())
            for (o in offline) {
                val audioUri = runCatching { Uri.fromFile(OfflineStore.audioFile(o)) }.getOrNull()
                val a = audioUri?.let { runCatching { AutoMix.analysis(it) }.getOrNull() }
                val local = runCatching { OfflineStore.toLocalTrack(o) }.getOrNull()
                val existing = byKey[o.trackId]
                byKey[o.trackId] = (existing ?: WindDownTrack(
                    key = o.trackId,
                    title = o.title,
                    artist = o.artist,
                    album = o.album,
                    coverUri = o.coverUrl,
                    spotifyTrackId = o.trackId,
                )).copy(
                    localTrack = existing?.localTrack ?: local,
                    bpm = existing?.bpm ?: a?.bpm?.takeIf { it.isFinite() && it in 40.0..240.0 },
                    energy = existing?.energy ?: a?.let(WindDownTrack::energyOf),
                )
            }
        }

        for (t in runCatching { LocalMusic.tracks(context) }.getOrDefault(emptyList())) {
            val key = t.uri.toString()
            val a = runCatching { AutoMix.analysis(t.uri) }.getOrNull()
            val existing = byKey[key]
            byKey[key] = (existing ?: WindDownTrack(
                key = key,
                title = t.title,
                artist = t.artist,
                album = t.album,
                coverUri = t.artUri.toString(),
            )).copy(
                localTrack = t,
                bpm = existing?.bpm ?: a?.bpm?.takeIf { it.isFinite() && it in 40.0..240.0 },
                energy = existing?.energy ?: a?.let(WindDownTrack::energyOf),
            )
        }

        return byKey.values.filter { it.title.isNotBlank() }
    }
}
