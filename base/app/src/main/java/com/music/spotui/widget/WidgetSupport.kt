package com.music.spotui.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import androidx.annotation.StringRes
import app.myspoti.engine.R
import com.music.spotui.ui.navigation.Routes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Allowlisted in-app deep-link router for Distortion home screen widgets.
 * Works identically in both Signed-In ([com.music.spotui.App]) and Guest ([com.music.spotui.ui.screens.GuestScreen]) modes.
 */
object WidgetRoutes {
    const val EXTRA_WIDGET_ROUTE = "app.distortion.music.WIDGET_ROUTE"

    private val ALLOWED: Set<String> = setOf(
        Routes.AiDj.route,
        Routes.Moods.route,
        Routes.Wrapped.route,
        Routes.Equalizer.route,
        Routes.VibeFlow.route,
        Routes.LocalFiles.route,
        Routes.Search.route,
    )

    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending.asStateFlow()

    /** Returns the route only if it is in the strict allowlist; null otherwise. */
    fun sanitize(raw: String?): String? {
        val candidate = raw?.trim().orEmpty()
        return candidate.takeIf { it in ALLOWED }
    }

    /** Enqueues a sanitized route for the active navigation host (Signed-In or Guest). */
    fun dispatch(raw: String?): Boolean {
        val safe = sanitize(raw) ?: return false
        _pending.value = safe
        return true
    }

    fun consume(route: String) {
        if (_pending.value == route) _pending.value = null
    }
}

/** Shared helpers for Material You Expressive home screen widgets. */
object WidgetSupport {
    @StringRes
    fun greetingResForHour(hourOfDay: Int): Int = when (hourOfDay) {
        in 5..11 -> R.string.widget_greeting_morning
        in 12..17 -> R.string.widget_greeting_afternoon
        in 18..22 -> R.string.widget_greeting_evening
        else -> R.string.widget_greeting_night
    }

    /** Clips square cover artwork into a soft Material 3 Expressive rounded-corner bitmap. */
    fun roundedBitmap(source: Bitmap, cornerRadiusPx: Float = 28f): Bitmap {
        val w = source.width.coerceAtLeast(1)
        val h = source.height.coerceAtLeast(1)
        val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, w, h)
        val rectF = RectF(rect)
        canvas.drawRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(source, rect, rect, paint)
        return output
    }
}
