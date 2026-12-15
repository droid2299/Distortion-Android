package com.music.spotui.data.preferences

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myspoti.automix.TrackAnalysis
import com.music.spotui.data.writeTextSafely
import com.music.spotui.di.EqBands
import com.music.spotui.di.Spatial
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

enum class AudioOutputKind { BLUETOOTH, USB, WIRED, SPEAKER }

data class ConnectedAudioOutput(
    val key: String,
    val name: String,
    val kind: AudioOutputKind,
)

data class DeviceEqProfile(
    val deviceKey: String,
    val displayName: String,
    val kind: AudioOutputKind,
    val enabled: Boolean,
    val preset: EqPreset,
    val customGains: FloatArray,
    val customPreamp: Float,
    val spatial: Boolean,
    val spatialWidth: Float,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("key", deviceKey)
        .put("name", displayName)
        .put("kind", kind.name)
        .put("enabled", enabled)
        .put("preset", preset.name)
        .put("gains", JSONArray().apply { customGains.forEach { put(it.toDouble()) } })
        .put("preamp", customPreamp.toDouble())
        .put("spatial", spatial)
        .put("spatialWidth", spatialWidth.toDouble())

    companion object {
        fun fromJson(o: JSONObject): DeviceEqProfile? = runCatching {
            val arr = o.optJSONArray("gains")
            val gains = FloatArray(EqBands.COUNT) { i ->
                arr?.optDouble(i, 0.0)?.toFloat()?.coerceIn(EqBands.MIN_DB, EqBands.MAX_DB) ?: 0f
            }
            DeviceEqProfile(
                deviceKey = o.getString("key"),
                displayName = o.optString("name", "Audio Output"),
                kind = runCatching { AudioOutputKind.valueOf(o.optString("kind", "SPEAKER")) }
                    .getOrDefault(AudioOutputKind.SPEAKER),
                enabled = o.optBoolean("enabled", true),
                preset = runCatching { EqPreset.valueOf(o.optString("preset", "FLAT")) }
                    .getOrDefault(EqPreset.FLAT),
                customGains = gains,
                customPreamp = o.optDouble("preamp", 0.0).toFloat()
                    .coerceIn(EqBands.PREAMP_MIN_DB, EqBands.PREAMP_MAX_DB),
                spatial = o.optBoolean("spatial", false),
                spatialWidth = o.optDouble("spatialWidth", Spatial.DEFAULT_WIDTH.toDouble()).toFloat()
                    .coerceIn(Spatial.MIN_WIDTH, Spatial.MAX_WIDTH),
            )
        }.getOrNull()
    }
}

/**
 * Computes gentle, bounded (±2.5 dB) 10-band acoustic compensation offsets based on cached
 * on-device AutoMix TrackAnalysis or speech/podcast metadata.
 */
object AdaptiveEqEngine {
    const val MAX_OFFSET_DB = 2.5f

    fun computeOffset(analysis: TrackAnalysis?, isSpeech: Boolean): FloatArray {
        val offset = FloatArray(EqBands.COUNT)
        if (isSpeech) {
            // Slight low-rumble cut + vocal clarity presence for podcasts/audiobooks.
            val speechCurve = floatArrayOf(-2.0f, -1.5f, -0.5f, 0.5f, 1.5f, 2.2f, 2.0f, 1.0f, 0f, -0.5f)
            return FloatArray(EqBands.COUNT) { speechCurve[it].coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB) }
        }
        if (analysis == null) return offset
        val lowMean = analysis.barLowDb.asSequence().filter { it.isFinite() }.average()
            .takeIf { !it.isNaN() }?.toFloat() ?: -20f
        val highMean = analysis.barHighDb.asSequence().filter { it.isFinite() }.average()
            .takeIf { !it.isNaN() }?.toFloat() ?: -26f
        val bassNorm = ((lowMean + 36f) / 30f).coerceIn(0f, 1f)
        val brightNorm = ((highMean + 42f) / 30f).coerceIn(0f, 1f)

        // If bass is thin, gently warm sub/low bands; if heavy, gently tame muddiness.
        val bassDelta = ((0.50f - bassNorm) * 3.5f).coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB)
        // If track is dark/dull, add light air; if harsh/bright, soften upper treble.
        val airDelta = ((0.48f - brightNorm) * 3.0f).coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB)

        offset[0] = (bassDelta * 0.90f).coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB)
        offset[1] = (bassDelta * 0.75f).coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB)
        offset[2] = (bassDelta * 0.40f).coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB)
        offset[7] = (airDelta * 0.55f).coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB)
        offset[8] = (airDelta * 0.85f).coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB)
        offset[9] = (airDelta * 0.95f).coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB)
        return offset
    }
}

/**
 * Tracks connected audio output devices (Bluetooth, USB DAC/headset, Wired, Built-in Speaker)
 * via Android's [AudioDeviceCallback] and automatically applies saved per-device Equalizer
 * profiles. 100% local, works identically in Signed-In and Guest modes.
 */
object DeviceAudioProfiles {
    private const val PREFS = "distortion_device_eq_prefs"
    private const val FILE_NAME = "device_audio_profiles.json"
    private const val KEY_AUTO_SWITCH = "auto_switch"
    private const val KEY_ADAPTIVE_EQ = "adaptive_eq"

    private val lock = Any()
    private var appContext: Context? = null
    private var storageFile: File? = null
    private var started = false

    var activeOutput by mutableStateOf(
        ConnectedAudioOutput("builtin:speaker", "Phone Speaker", AudioOutputKind.SPEAKER),
    )
        private set

    var autoSwitch by mutableStateOf(true)
        private set

    var adaptiveEq by mutableStateOf(false)
        private set

    val profiles = mutableStateMapOf<String, DeviceEqProfile>()

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            appContext?.let { refreshActiveOutput(it, applyIfAuto = true) }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            appContext?.let { refreshActiveOutput(it, applyIfAuto = true) }
        }
    }

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            appContext?.let { refreshActiveOutput(it, applyIfAuto = true, reapplySaved = false) }
        }
    }

    fun start(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            appContext = app
            storageFile = File(app.filesDir, FILE_NAME)
            val sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            autoSwitch = sp.getBoolean(KEY_AUTO_SWITCH, true)
            adaptiveEq = sp.getBoolean(KEY_ADAPTIVE_EQ, false)
            loadLocked()
            if (!started) {
                started = true
                runCatching {
                    val am = app.getSystemService(AudioManager::class.java)
                    am?.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
                    am?.registerAudioPlaybackCallback(playbackCallback, Handler(Looper.getMainLooper()))
                }
            }
        }
        refreshActiveOutput(app, applyIfAuto = true)
    }

    fun refreshActiveOutput(context: Context, applyIfAuto: Boolean = false, reapplySaved: Boolean = true): ConnectedAudioOutput {
        val am = context.getSystemService(AudioManager::class.java)
        val available = runCatching { am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.toList() }
            .getOrNull()
            .orEmpty()
        // API 33+ reports the expected media route, which may differ from connected devices.
        val routed = if (Build.VERSION.SDK_INT >= 33 && am != null) runCatching {
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            am.getAudioDevicesForAttributes(attributes)
        }.getOrDefault(emptyList()) else emptyList()
        val devices = preferRouted(routed, available)
        val chosen = pickPrimaryOutput(devices)
        val changed = chosen.key != activeOutput.key
        activeOutput = chosen
        if (applyIfAuto && autoSwitch && (changed || (reapplySaved && profiles.containsKey(chosen.key)))) {
            val profile = profiles[chosen.key] ?: if (changed) neutralProfile(chosen) else null
            profile?.let { EqualizerPref.applyDeviceProfile(context, it) }
        }
        return chosen
    }

    internal fun <T> preferRouted(routed: List<T>, available: List<T>): List<T> = routed.ifEmpty { available }

    internal fun neutralProfile(output: ConnectedAudioOutput) = DeviceEqProfile(
        deviceKey = output.key, displayName = output.name, kind = output.kind,
        enabled = false, preset = EqPreset.FLAT, customGains = FloatArray(EqBands.COUNT),
        customPreamp = 0f, spatial = false, spatialWidth = Spatial.DEFAULT_WIDTH,
    )

    fun saveCurrentForActiveDevice(context: Context): DeviceEqProfile {
        val output = activeOutput
        val profile = EqualizerPref.snapshotProfile(output)
        synchronized(lock) {
            profiles[output.key] = profile
            persistLocked()
        }
        return profile
    }

    fun deleteProfile(deviceKey: String) {
        synchronized(lock) {
            profiles.remove(deviceKey)
            persistLocked()
        }
    }

    fun setAutoSwitch(context: Context, enabled: Boolean) {
        autoSwitch = enabled
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_SWITCH, enabled)
            .apply()
        if (enabled) {
            profiles[activeOutput.key]?.let { EqualizerPref.applyDeviceProfile(context, it) }
        }
    }

    fun setAdaptiveEq(context: Context, enabled: Boolean) {
        adaptiveEq = enabled
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ADAPTIVE_EQ, enabled)
            .apply()
        if (!enabled) {
            EqualizerPref.setAdaptiveOffset(null)
        }
    }

    fun applyAdaptiveForTrack(analysis: TrackAnalysis?, isSpeech: Boolean) {
        if (!adaptiveEq) {
            EqualizerPref.setAdaptiveOffset(null)
            return
        }
        EqualizerPref.setAdaptiveOffset(AdaptiveEqEngine.computeOffset(analysis, isSpeech))
    }

    internal fun pickPrimaryOutput(devices: List<AudioDeviceInfo>): ConnectedAudioOutput {
        val ranked = devices.mapNotNull { info ->
            val kind = classifyDeviceType(info.type) ?: return@mapNotNull null
            val rawName = info.productName?.toString()?.trim().orEmpty()
            val name = rawName.ifBlank { defaultLabelFor(kind) }
            val key = normalizeDeviceKey(kind, name)
            priorityFor(kind) to ConnectedAudioOutput(key, name, kind)
        }.sortedBy { it.first }
        return ranked.firstOrNull()?.second
            ?: ConnectedAudioOutput("builtin:speaker", "Phone Speaker", AudioOutputKind.SPEAKER)
    }

    internal fun classifyDeviceType(type: Int): AudioOutputKind? = when {
        type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= 31 && (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)) ->
            AudioOutputKind.BLUETOOTH
        type == AudioDeviceInfo.TYPE_USB_HEADSET || type == AudioDeviceInfo.TYPE_USB_DEVICE ->
            AudioOutputKind.USB
        type == AudioDeviceInfo.TYPE_WIRED_HEADSET || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ->
            AudioOutputKind.WIRED
        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ->
            AudioOutputKind.SPEAKER
        else -> null
    }

    internal fun normalizeDeviceKey(kind: AudioOutputKind, rawName: String): String {
        val slug = rawName.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(40)
            .ifBlank { kind.name.lowercase(Locale.ROOT) }
        return "${kind.name.lowercase(Locale.ROOT)}:$slug"
    }

    private fun priorityFor(kind: AudioOutputKind): Int = when (kind) {
        AudioOutputKind.BLUETOOTH -> 0
        AudioOutputKind.USB -> 1
        AudioOutputKind.WIRED -> 2
        AudioOutputKind.SPEAKER -> 3
    }

    private fun defaultLabelFor(kind: AudioOutputKind): String = when (kind) {
        AudioOutputKind.BLUETOOTH -> "Bluetooth Audio"
        AudioOutputKind.USB -> "USB Audio"
        AudioOutputKind.WIRED -> "Wired Headphones"
        AudioOutputKind.SPEAKER -> "Phone Speaker"
    }

    internal fun encodeProfiles(map: Map<String, DeviceEqProfile>): String = JSONArray().apply {
        map.values.forEach { put(it.toJson()) }
    }.toString()

    internal fun decodeProfiles(raw: String): Map<String, DeviceEqProfile> = runCatching {
        val arr = JSONArray(raw)
        val out = LinkedHashMap<String, DeviceEqProfile>()
        for (i in 0 until arr.length()) {
            val p = DeviceEqProfile.fromJson(arr.getJSONObject(i)) ?: continue
            out[p.deviceKey] = p
        }
        out
    }.getOrDefault(emptyMap())

    private fun loadLocked() {
        val f = storageFile?.takeIf { it.isFile } ?: return
        val loaded = decodeProfiles(runCatching { f.readText() }.getOrDefault("[]"))
        profiles.clear()
        profiles.putAll(loaded)
    }

    private fun persistLocked() {
        val f = storageFile ?: return
        val json = encodeProfiles(profiles)
        runCatching { writeTextSafely(f, json, sync = false) }
    }
}
