package com.music.spotui.data.api

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnonymousActiveCounterTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("distortion_anon_counter", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        AnonymousActiveCounter.init(context)
    }

    @Test
    fun defaultsToOptOutEnabled() {
        assertTrue(AnonymousActiveCounter.enabled)
        assertFalse(AnonymousActiveCounter.noticeDismissed)
        val status = AnonymousActiveCounter.status(context, endpoint = "", rawVersion = "2.4.1-beta.3")
        assertTrue(status.enabled)
        assertFalse(status.configured)
        assertEquals("", status.lastDay)
        assertEquals("", status.lastMonth)
        assertEquals("""{"d":true,"m":true,"v":"2.4"}""", status.samplePayload)
    }

    @Test
    fun coarseVersionStripsPatchAndBetaMetadata() {
        assertEquals("2.4", AnonymousActiveCounter.coarseVersion("2.4.1-beta.3"))
        assertEquals("1.0", AnonymousActiveCounter.coarseVersion("1.0.9"))
        assertEquals("0.0", AnonymousActiveCounter.coarseVersion("dev"))
    }

    @Test
    fun buildPayloadDeduplicatesByUtcDayAndMonth() {
        val day1 = LocalDate.of(2026, 6, 15)
        val first = AnonymousActiveCounter.buildPayload("", "", day1, "2.5.0")
        assertNotNull(first)
        assertTrue(first!!.daily)
        assertTrue(first.monthly)
        assertEquals("2.5", first.version)

        // Same UTC day: no request needed
        assertNull(AnonymousActiveCounter.buildPayload("2026-06-15", "2026-06", day1, "2.5.0"))

        // Next UTC day in same month: daily only
        val day2 = LocalDate.of(2026, 6, 16)
        val nextDay = AnonymousActiveCounter.buildPayload("2026-06-15", "2026-06", day2, "2.5.0")
        assertNotNull(nextDay)
        assertTrue(nextDay!!.daily)
        assertFalse(nextDay.monthly)

        // Next month: both daily and monthly
        val nextMonthDay = LocalDate.of(2026, 7, 1)
        val nextMonth = AnonymousActiveCounter.buildPayload("2026-06-30", "2026-06", nextMonthDay, "2.5.0")
        assertNotNull(nextMonth)
        assertTrue(nextMonth!!.daily)
        assertTrue(nextMonth.monthly)
    }

    @Test
    fun pingIfNeededSendsMinimalZeroIdPayloadAndDeduplicatesLocally() = runBlocking {
        AnonymousActiveCounter.dismissNotice(context)
        val captured = mutableListOf<Pair<Request, String>>()
        val client = fakeHttpClient(code = 204, captured = captured)
        val endpoint = "https://counter.example.invalid/ping"
        val day1Clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC)

        // First ping on day 1 succeeds with d=true, m=true
        assertTrue(
            AnonymousActiveCounter.pingIfNeeded(
                context = context,
                endpoint = endpoint,
                clock = day1Clock,
                httpClient = client,
                rawVersion = "2.4.7-beta.1",
            ),
        )
        assertEquals(1, captured.size)
        val (req1, body1) = captured[0]
        assertEquals("Distortion", req1.header("User-Agent"))
        val json1 = JSONObject(body1)
        assertEquals(setOf("d", "m", "v"), json1.keys().asSequence().toSet())
        assertTrue(json1.getBoolean("d"))
        assertTrue(json1.getBoolean("m"))
        assertEquals("2.4", json1.getString("v"))

        // Second ping on same UTC day is skipped locally (zero network calls)
        assertFalse(
            AnonymousActiveCounter.pingIfNeeded(
                context = context,
                endpoint = endpoint,
                clock = day1Clock,
                httpClient = client,
                rawVersion = "2.4.7-beta.1",
            ),
        )
        assertEquals(1, captured.size)

        // Next UTC day in same month sends d=true, m=false
        val day2Clock = Clock.fixed(Instant.parse("2026-06-16T00:05:00Z"), ZoneOffset.UTC)
        assertTrue(
            AnonymousActiveCounter.pingIfNeeded(
                context = context,
                endpoint = endpoint,
                clock = day2Clock,
                httpClient = client,
                rawVersion = "2.4.7-beta.1",
            ),
        )
        assertEquals(2, captured.size)
        val json2 = JSONObject(captured[1].second)
        assertTrue(json2.getBoolean("d"))
        assertFalse(json2.getBoolean("m"))
    }

    @Test
    fun pingIfNeededRespectsOptOutAndHttpsRequirementAndServerFailure() = runBlocking {
        val captured = mutableListOf<Pair<Request, String>>()
        val okClient = fakeHttpClient(code = 204, captured = captured)
        val failClient = fakeHttpClient(code = 500, captured = captured)
        val clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC)

        AnonymousActiveCounter.dismissNotice(context)
        // Plaintext HTTP rejected in production mode
        assertFalse(
            AnonymousActiveCounter.pingIfNeeded(
                context = context,
                endpoint = "http://insecure.example.invalid/ping",
                clock = clock,
                httpClient = okClient,
            ),
        )
        assertEquals(0, captured.size)

        // HTTP 500 does not stamp local dates so a later run can still count once
        assertFalse(
            AnonymousActiveCounter.pingIfNeeded(
                context = context,
                endpoint = "https://counter.example.invalid/ping",
                clock = clock,
                httpClient = failClient,
            ),
        )
        assertEquals(1, captured.size)
        assertEquals("", AnonymousActiveCounter.status(context).lastDay)

        // Opt-out blocks all requests immediately
        AnonymousActiveCounter.setEnabled(context, false)
        assertFalse(AnonymousActiveCounter.enabled)
        assertTrue(AnonymousActiveCounter.noticeDismissed)
        assertFalse(
            AnonymousActiveCounter.pingIfNeeded(
                context = context,
                endpoint = "https://counter.example.invalid/ping",
                clock = clock,
                httpClient = okClient,
            ),
        )
        assertEquals(1, captured.size)
    }

    @Test
    fun firstNoticeIsRequiredAndConcurrentChecksShareOneSuccess() = runBlocking {
        val captured = java.util.Collections.synchronizedList(mutableListOf<Pair<Request, String>>())
        val client = fakeHttpClient(204, captured)
        val clock = Clock.fixed(Instant.parse("2026-12-31T23:59:57Z"), ZoneOffset.UTC)
        suspend fun checkDay() = AnonymousActiveCounter.pingIfNeeded(
            context, "https://counter.example.invalid/ping", clock, client,
        )
        assertFalse(checkDay())
        assertTrue(captured.isEmpty())
        AnonymousActiveCounter.dismissNotice(context)
        val results = List(16) { async { checkDay() } }.awaitAll()
        assertEquals(1, results.count { it })
        assertEquals(1, captured.size)
        assertEquals(3_000L, AnonymousActiveCounter.nextCheckDelayMs(clock))
        val midnight = Clock.offset(clock, java.time.Duration.ofSeconds(3))
        assertEquals(3_600_000L, AnonymousActiveCounter.nextCheckDelayMs(midnight))
        assertTrue(AnonymousActiveCounter.pingIfNeeded(context, "https://counter.example.invalid/ping", midnight, client))
        assertTrue(JSONObject(captured.last().second).getBoolean("m"))
    }

    private fun fakeHttpClient(
        code: Int,
        captured: MutableList<Pair<Request, String>>,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            val buf = Buffer()
            request.body?.writeTo(buf)
            captured += request to buf.readUtf8()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code in 200..299) "OK" else "ERR")
                .body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }
        .build()
}
