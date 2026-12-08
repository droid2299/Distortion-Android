package com.music.spotui.ui.components

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import com.bumptech.glide.Glide
import com.music.spotui.data.ai.WrappedReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Renders a 1080×1920 Distortion Wrapped summary poster into `cache/shared/` and shares it
 * through the app's FileProvider (100% on-device, works in both Signed-In and Guest modes).
 */
object WrappedShareCard {
    private const val W = 1080
    private const val H = 1920

    suspend fun share(context: Context, report: WrappedReport, chooserTitle: String): Boolean {
        val file = withContext(Dispatchers.IO) {
            runCatching {
                val topCover = loadCover(context, report.topArtists.firstOrNull()?.coverUri.orEmpty())
                val bmp = render(report, topCover)
                try {
                    val dir = File(context.cacheDir, "shared").apply { mkdirs() }
                    File(dir, "distortion_wrapped.png").also { f ->
                        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                    }
                } finally {
                    bmp.recycle()
                }
            }.getOrNull()
        } ?: return false

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, chooserTitle).apply {
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        return true
    }

    private fun loadCover(context: Context, uri: String): Bitmap? {
        if (uri.isBlank()) return null
        val bmp = runCatching {
            Glide.with(context.applicationContext).asBitmap().load(app.myspoti.host.android.Covers.large(uri)).submit(600, 600).get()
        }.getOrNull() ?: return null
        return if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false) else bmp
    }

    internal fun render(report: WrappedReport, topCover: Bitmap?): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Aura gradient backdrop.
        val auraInts = report.aura.colors.take(3).map { it.toInt() }.ifEmpty {
            listOf(Color.rgb(58, 28, 113), Color.rgb(43, 88, 118), Color.rgb(20, 20, 26))
        }
        paint.shader = LinearGradient(
            0f, 0f, W.toFloat(), H.toFloat(),
            auraInts.toIntArray(),
            null,
            Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), paint)
        paint.shader = null

        // Subtle darkening scrim for high-contrast typography.
        paint.color = Color.argb(125, 10, 10, 14)
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), paint)

        val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = bold }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 255, 255, 255) }
        val mutedPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(175, 255, 255, 255) }

        var y = 140f
        mutedPaint.textSize = 34f
        c.drawText("DISTORTION WRAPPED · ${report.period.displayLabel.uppercase()}", 84f, y, mutedPaint)

        y += 90f
        titlePaint.textSize = 96f
        c.drawText("${report.totalMinutes} min", 84f, y, titlePaint)

        y += 58f
        bodyPaint.textSize = 38f
        c.drawText("${report.totalListens} plays · ${report.uniqueArtists} artists · ${report.activeDays} days", 84f, y, bodyPaint)

        // Persona & Aura pill card.
        y += 64f
        val cardRect = RectF(84f, y, W - 84f, y + 220f)
        paint.color = Color.argb(75, 255, 255, 255)
        c.drawRoundRect(cardRect, 36f, 36f, paint)
        if (topCover != null) {
            val coverBox = RectF(116f, y + 30f, 276f, y + 190f)
            val layer = c.saveLayer(coverBox, null)
            c.drawRoundRect(coverBox, 28f, 28f, paint.apply { color = Color.BLACK })
            paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
            c.drawBitmap(topCover, null, coverBox, paint)
            paint.xfermode = null
            c.restoreToCount(layer)
        }
        val textLeft = if (topCover != null) 310f else 120f
        val textMaxW = W - 116f - textLeft
        mutedPaint.textSize = 30f
        c.drawText("LISTENING PERSONA", textLeft, y + 76f, mutedPaint)
        titlePaint.textSize = 48f
        c.drawText(TextUtils.ellipsize(report.persona.title, titlePaint, textMaxW, TextUtils.TruncateAt.END).toString(), textLeft, y + 134f, titlePaint)
        bodyPaint.textSize = 32f
        c.drawText(TextUtils.ellipsize("Aura: ${report.aura.label}", bodyPaint, textMaxW, TextUtils.TruncateAt.END).toString(), textLeft, y + 182f, bodyPaint)

        y += 300f
        val maxLineW = (W - 168f)

        // Top Artists
        mutedPaint.textSize = 34f
        c.drawText("TOP ARTISTS", 84f, y, mutedPaint)
        y += 58f
        titlePaint.textSize = 44f
        report.topArtists.take(5).forEachIndexed { idx, artist ->
            val line = "${idx + 1}. ${artist.name}"
            c.drawText(TextUtils.ellipsize(line, titlePaint, maxLineW, TextUtils.TruncateAt.END).toString(), 84f, y, titlePaint)
            y += 62f
        }

        y += 44f
        // Top Tracks
        mutedPaint.textSize = 34f
        c.drawText("TOP TRACKS", 84f, y, mutedPaint)
        y += 58f
        bodyPaint.textSize = 40f
        report.topTracks.take(5).forEachIndexed { idx, track ->
            val line = "${idx + 1}. ${track.name} — ${track.subtitle}"
            c.drawText(TextUtils.ellipsize(line, bodyPaint, maxLineW, TextUtils.TruncateAt.END).toString(), 84f, y, bodyPaint)
            y += 58f
        }

        // Footer
        mutedPaint.textSize = 30f
        c.drawText("Generated 100% on-device · Distortion", 84f, H - 96f, mutedPaint)
        return out
    }
}
