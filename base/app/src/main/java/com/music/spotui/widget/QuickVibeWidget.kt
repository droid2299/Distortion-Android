package com.music.spotui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.myspoti.MainActivity
import app.myspoti.engine.R
import com.music.spotui.ui.navigation.Routes
import java.util.Calendar

/**
 * Material You Expressive Quick Vibe Launcher Widget (4x2):
 * Displays a time-of-day greeting and 4 one-tap tonal tiles (AI DJ, Moods, Wrapped, Equalizer)
 * that deep-link cleanly into Distortion in both Signed-In and Guest modes.
 */
class QuickVibeWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        render(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        fun refreshAll(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, QuickVibeWidget::class.java))
            if (ids.isNotEmpty()) render(app, manager, ids)
        }

        internal fun render(
            context: Context,
            manager: AppWidgetManager,
            ids: IntArray,
            hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        ) {
            val greeting = context.getString(WidgetSupport.greetingResForHour(hourOfDay))
            val views = RemoteViews(context.packageName, R.layout.widget_quick_vibe).apply {
                setTextViewText(R.id.vibe_widget_greeting, greeting)
                setOnClickPendingIntent(R.id.vibe_tile_aidj, routeIntent(context, Routes.AiDj.route, 101))
                setOnClickPendingIntent(R.id.vibe_tile_moods, routeIntent(context, Routes.Moods.route, 102))
                setOnClickPendingIntent(R.id.vibe_tile_wrapped, routeIntent(context, Routes.Wrapped.route, 103))
                setOnClickPendingIntent(R.id.vibe_tile_eq, routeIntent(context, Routes.Equalizer.route, 104))
                val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
                if (open != null) {
                    setOnClickPendingIntent(
                        R.id.vibe_widget_header,
                        PendingIntent.getActivity(
                            context,
                            100,
                            open,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        ),
                    )
                }
            }
            manager.updateAppWidget(ids, views)
        }

        private fun routeIntent(context: Context, route: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(WidgetRoutes.EXTRA_WIDGET_ROUTE, route)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
