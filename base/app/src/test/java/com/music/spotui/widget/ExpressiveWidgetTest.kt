package com.music.spotui.widget

import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import app.myspoti.engine.R
import com.music.spotui.ui.navigation.Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExpressiveWidgetTest {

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
        WidgetRoutes.consume(Routes.AiDj.route)
        assertNull(WidgetRoutes.pending.value)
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
