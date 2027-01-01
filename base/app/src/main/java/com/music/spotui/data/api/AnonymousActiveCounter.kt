package com.music.spotui.data.api

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myspoti.engine.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Privacy-preserving, zero-ID anonymous active-user counter (opt-out).
 *
 * How it works without tracking anyone:
 * - No device ID, no random UUID, no account info, no OS/model fingerprint, no music data.
 * - Deduplication happens strictly on this phone using two local calendar strings
 *   (`last_day` = YYYY-MM-DD, `last_month` = YYYY-MM) that NEVER leave the device.
 * - When due, if enabled and an HTTPS endpoint is configured via
 *   [BuildConfig.ANON_COUNTER_URL], sends a small JSON body:
 *     `{"d":true,"m":false,"v":"1.2"}`
 * - Fails silently when offline or blocked; never retries aggressively or interrupts playback.
 * - Server reference implementation is open-source in `docs/anon_counter_worker.js` and stores
 *   only aggregate integer counts (never IP addresses or headers).
 */
object AnonymousActiveCounter {
    private const val PREFS = "distortion_anon_counter"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAST_DAY = "last_day"
    private const val KEY_LAST_MONTH = "last_month"
    private const val KEY_NOTICE_DISMISSED = "notice_dismissed"
    private const val KEY_LAST_PING_AT = "last_ping_at"

    private val DAY_FMT = DateTimeFormatter.ISO_LOCAL_DATE
    private val MONTH_FMT = DateTimeFormatter.ofPattern("yyyy-MM")
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val VERSION_REGEX = Regex("""(\d+\.\d+)""")

    private val pingLock = Mutex()

    private val defaultHttp by lazy {
        com.music.spotui.data.AppHttp.client.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .callTimeout(8, TimeUnit.SECONDS)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    data class PingPayload(
        val daily: Boolean,
        val monthly: Boolean,
        val version: String,
    ) {
        fun toJson(): String = JSONObject()
            .put("d", daily)
            .put("m", monthly)
            .put("v", version)
            .toString()
    }

    data class LocalStatus(
        val enabled: Boolean,
        val configured: Boolean,
        val lastDay: String,
        val lastMonth: String,
        val lastPingAtMs: Long,
        val samplePayload: String,
    )

    /** Opt-out by default (enabled = true); hydrated in [init] before UI renders. */
    var enabled by mutableStateOf(true)
        private set

    var noticeDismissed by mutableStateOf(false)
        private set

    fun init(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        enabled = sp.getBoolean(KEY_ENABLED, true)
        noticeDismissed = sp.getBoolean(KEY_NOTICE_DISMISSED, false)
    }

    fun setEnabled(context: Context, value: Boolean) {
        enabled = value
        noticeDismissed = true
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, value)
            .putBoolean(KEY_NOTICE_DISMISSED, true)
            .apply()
    }

    fun dismissNotice(context: Context) {
        noticeDismissed = true
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NOTICE_DISMISSED, true)
            .apply()
    }

    /** Clears local date markers only (useful for testing or resetting local state). */
    fun clearLocalDates(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LAST_DAY)
            .remove(KEY_LAST_MONTH)
            .remove(KEY_LAST_PING_AT)
            .apply()
    }

    fun isConfigured(endpoint: String = BuildConfig.ANON_COUNTER_URL): Boolean =
        isAllowedEndpoint(endpoint)

    internal fun isAllowedEndpoint(endpoint: String, allowHttpForTest: Boolean = false): Boolean {
        val trimmed = endpoint.trim()
        if (trimmed.isBlank()) return false
        return trimmed.startsWith("https://") || (allowHttpForTest && trimmed.startsWith("http://"))
    }

    /** Truncates app version to coarse `major.minor` (e.g. `1.2`) to prevent build fingerprinting. */
    internal fun coarseVersion(rawVersion: String = BuildConfig.VERSION_NAME): String =
        VERSION_REGEX.find(rawVersion)?.groupValues?.get(1) ?: "0.0"

    /** Pure decision function: returns a minimal [PingPayload] only if UTC day or month rolled over. */
    internal fun buildPayload(
        lastDay: String,
        lastMonth: String,
        today: LocalDate,
        rawVersion: String = BuildConfig.VERSION_NAME,
    ): PingPayload? {
        val todayDay = today.format(DAY_FMT)
        val todayMonth = today.format(MONTH_FMT)
        val needDay = lastDay != todayDay
        val needMonth = lastMonth != todayMonth
        if (!needDay && !needMonth) return null
        return PingPayload(
            daily = needDay,
            monthly = needMonth,
            version = coarseVersion(rawVersion),
        )
    }

    fun status(
        context: Context,
        endpoint: String = BuildConfig.ANON_COUNTER_URL,
        rawVersion: String = BuildConfig.VERSION_NAME,
    ): LocalStatus {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val isOn = sp.getBoolean(KEY_ENABLED, true)
        return LocalStatus(
            enabled = isOn,
            configured = isAllowedEndpoint(endpoint),
            lastDay = sp.getString(KEY_LAST_DAY, "").orEmpty(),
            lastMonth = sp.getString(KEY_LAST_MONTH, "").orEmpty(),
            lastPingAtMs = sp.getLong(KEY_LAST_PING_AT, 0L),
            samplePayload = PingPayload(daily = true, monthly = true, version = coarseVersion(rawVersion)).toJson(),
        )
    }

    /** Retry offline failures on a later foreground check. Never wake a background process. */
    internal fun nextCheckDelayMs(clock: Clock = Clock.systemUTC()): Long {
        val now = clock.instant()
        val midnight = now.atZone(ZoneOffset.UTC).toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC)
        return Duration.between(now, midnight).toMillis().coerceIn(1_000L, 3_600_000L)
    }

    /**
     * Sends an anonymous daily/monthly increment if enabled, configured, and the
     * UTC day or month has rolled over since the last successful ping.
     *
     * Returns true if a ping succeeded, false if skipped, opted out, unconfigured, or failed.
     */
    suspend fun pingIfNeeded(
        context: Context,
        endpoint: String = BuildConfig.ANON_COUNTER_URL,
        clock: Clock = Clock.systemUTC(),
        httpClient: OkHttpClient = defaultHttp,
        rawVersion: String = BuildConfig.VERSION_NAME,
        allowHttpForTest: Boolean = false,
    ): Boolean = withContext(Dispatchers.IO) {
        // Serialize the read, request and marker update across overlapping foreground hosts.
        pingLock.withLock {
            val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!sp.getBoolean(KEY_NOTICE_DISMISSED, false)) return@withLock false
            if (!sp.getBoolean(KEY_ENABLED, true)) return@withLock false
            if (!isAllowedEndpoint(endpoint, allowHttpForTest = allowHttpForTest)) return@withLock false

            val today = LocalDate.now(clock.withZone(ZoneOffset.UTC))
            val lastDay = sp.getString(KEY_LAST_DAY, "").orEmpty()
            val lastMonth = sp.getString(KEY_LAST_MONTH, "").orEmpty()
            val payload = buildPayload(lastDay, lastMonth, today, rawVersion) ?: return@withLock false

            val ok = runCatching {
                val req = Request.Builder()
                    .url(endpoint.trim())
                    .header("User-Agent", "Distortion")
                    .post(payload.toJson().toRequestBody(JSON_MEDIA))
                    .build()
                httpClient.newCall(req).execute().use { resp -> resp.isSuccessful }
            }.getOrDefault(false)

            if (ok) {
                sp.edit().apply {
                    if (payload.daily) putString(KEY_LAST_DAY, today.format(DAY_FMT))
                    if (payload.monthly) putString(KEY_LAST_MONTH, today.format(MONTH_FMT))
                    putLong(KEY_LAST_PING_AT, clock.millis())
                }.commit()
            }
            ok
        }
    }
}
