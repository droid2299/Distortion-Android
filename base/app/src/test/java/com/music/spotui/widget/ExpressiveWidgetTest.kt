package com.music.spotui.widget

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import app.myspoti.engine.R
import com.music.spotui.ui.navigation.Routes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExpressiveWidgetTest {

    @Before
    fun setUp() {
        WidgetRoutes.resetForTest()
    }

    @After
    fun tearDown() {
        WidgetRoutes.resetForTest()
    }

    @Test
    fun widgetRoutesAllowlistAcceptsKnownRoutesAndRejectsArbitraryStrings() {
        assertEquals(Routes.AiDj.route, WidgetRoutes.sanitize(Routes.AiDj.route))
        assertEquals(Routes.Moods.route, WidgetRoutes.sanitize("  moods  "))
        assertEquals(Routes.Wrapped.route, WidgetRoutes.sanitize(Routes.Wrapped.route))
        assertEquals(Routes.Equalizer.route, WidgetRoutes.sanitize(Routes.Equalizer.route))

        assertNull(WidgetRoutes.sanitize(""))
        assertNull(WidgetRoutes.sanitize("https://evil.example"))
        assertNull(WidgetRoutes.sanitize("settings/../admin"))
        assertFalse(WidgetRoutes.dispatch("javascript:alert(1)"))

        assertTrue(WidgetRoutes.dispatch(Routes.AiDj.route))
        assertEquals(Routes.AiDj.route, WidgetRoutes.pending.value)
        val req = WidgetRoutes.pendingRequest.value
        assertNotNull(req)
        assertEquals(Routes.AiDj.route, req!!.route)
        assertFalse(WidgetRoutes.dispatch("https://evil.example"))
        // Rejecting an invalid route must never clear valid pending state.
        assertEquals(req, WidgetRoutes.pendingRequest.value)
        assertTrue(WidgetRoutes.acknowledge(req.id))
        assertNull(WidgetRoutes.pending.value)
        assertNull(WidgetRoutes.pendingRequest.value)
    }

    @Test
    fun quickVibeRouteIntentsAreDistinctSanitizedAndScoped() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val tileRoutes = listOf(
            Routes.AiDj.route,
            Routes.Moods.route,
            Routes.Wrapped.route,
            Routes.Equalizer.route,
        )
        val intents = tileRoutes.map { route ->
            val intent = QuickVibeWidget.buildRouteIntent(ctx, route)
            assertNotNull("Expected intent for allowlisted route $route", intent)
            assertEquals(WidgetRoutes.ACTION_WIDGET_NAVIGATE, intent!!.action)
            assertEquals(route, intent.getStringExtra(WidgetRoutes.EXTRA_WIDGET_ROUTE))
            assertEquals(route, WidgetRoutes.routeFromUri(intent.data))
            assertTrue((intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0)
            assertTrue((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
            assertNotNull(QuickVibeWidget.routeIntent(ctx, route, 100 + tileRoutes.indexOf(route)))
            intent
        }
        // Every tile intent must be distinct under Intent.filterEquals so PendingIntents never collide.
        for (i in intents.indices) {
            for (j in i + 1 until intents.size) {
                assertFalse(
                    "Tile intents $i and $j must not collide under filterEquals",
                    intents[i].filterEquals(intents[j]),
                )
            }
        }
        assertNull(QuickVibeWidget.buildRouteIntent(ctx, "https://evil.example"))
        assertNull(QuickVibeWidget.routeIntent(ctx, "../admin", 999))
    }

    @Test
    fun widgetIntentHandlingRejectsHistoryDuplicatesAndPreservesValidPendingState() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val moodsIntent = QuickVibeWidget.buildRouteIntent(ctx, Routes.Moods.route)!!
        val first = WidgetRoutes.handleIntent(moodsIntent)
        assertTrue(first is WidgetIntentOutcome.Dispatched)
        val dispatched = (first as WidgetIntentOutcome.Dispatched).request
        assertEquals(Routes.Moods.route, dispatched.route)
        assertFalse(moodsIntent.hasExtra(WidgetRoutes.EXTRA_WIDGET_ROUTE))

        // Re-delivering the exact same Intent instance must be ignored without re-enqueueing.
        val dup = WidgetRoutes.handleIntent(moodsIntent)
        assertTrue(dup is WidgetIntentOutcome.IgnoredDuplicate)
        assertEquals(dispatched.id, WidgetRoutes.pendingRequest.value?.id)

        // History re-launch intent must be ignored and not overwrite valid pending state.
        val historyIntent = QuickVibeWidget.buildRouteIntent(ctx, Routes.Wrapped.route)!!.apply {
            addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        assertTrue(WidgetRoutes.handleIntent(historyIntent) is WidgetIntentOutcome.IgnoredDuplicate)
        assertEquals(dispatched.id, WidgetRoutes.pendingRequest.value?.id)

        // Invalid intent must be rejected cleanly without clearing valid pending state.
        val badIntent = Intent(ctx, app.myspoti.MainActivity::class.java).apply {
            action = WidgetRoutes.ACTION_WIDGET_NAVIGATE
            putExtra(WidgetRoutes.EXTRA_WIDGET_ROUTE, "settings/../admin")
        }
        assertTrue(WidgetRoutes.handleIntent(badIntent) is WidgetIntentOutcome.RejectedInvalid)
        assertEquals(dispatched.id, WidgetRoutes.pendingRequest.value?.id)

        // A fresh tile intent supersedes with a strictly higher monotonic request ID.
        val wrappedIntent = QuickVibeWidget.buildRouteIntent(ctx, Routes.Wrapped.route)!!
        val second = WidgetRoutes.handleIntent(wrappedIntent) as WidgetIntentOutcome.Dispatched
        assertTrue(second.request.id > dispatched.id)
        assertNotEquals(dispatched.intentToken, second.request.intentToken)
        assertEquals(Routes.Wrapped.route, WidgetRoutes.pendingRequest.value?.route)
    }

    @Test
    fun greetingSelectsCorrectTimeOfDayString() {
        assertEquals(R.string.widget_greeting_morning, WidgetSupport.greetingResForHour(8))
        assertEquals(R.string.widget_greeting_afternoon, WidgetSupport.greetingResForHour(14))
        assertEquals(R.string.widget_greeting_evening, WidgetSupport.greetingResForHour(20))
        assertEquals(R.string.widget_greeting_night, WidgetSupport.greetingResForHour(2))
    }

    @Test
    fun roundedBitmapPreservesDimensions() {
        val src = Bitmap.createBitmap(168, 168, Bitmap.Config.ARGB_8888)
        val rounded = WidgetSupport.roundedBitmap(src, cornerRadiusPx = 30f)
        assertEquals(168, rounded.width)
        assertEquals(168, rounded.height)
    }

    @Test
    fun quickVibeAndNowPlayingWidgetsAreRegisteredInManifest() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pm = ctx.packageManager
        val nowPlaying = pm.getReceiverInfo(ComponentName(ctx, NowPlayingWidget::class.java), PackageManager.GET_META_DATA)
        val quickVibe = pm.getReceiverInfo(ComponentName(ctx, QuickVibeWidget::class.java), PackageManager.GET_META_DATA)
        assertNotNull(nowPlaying)
        assertNotNull(quickVibe)
        assertFalse(quickVibe.exported)
    }
}
