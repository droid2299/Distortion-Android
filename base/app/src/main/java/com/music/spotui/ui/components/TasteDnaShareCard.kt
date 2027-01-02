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
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.music.spotui.data.ai.TasteDnaProfile
import com.music.spotui.data.ai.TasteMatchResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Generates crisp offline ZXing QR bitmaps and 1080×1920 share posters for Taste DNA & Friend Match.
 */
object TasteDnaShareCard {
    private const val W = 1080
    private const val H = 1920

    fun renderQrBitmap(
        content: String,
        sizePx: Int = 512,
        fgColor: Int = Color.BLACK,
        bgColor: Int = Color.WHITE,
    ): Bitmap? {
        if (content.isBlank() || content.length > com.music.spotui.data.ai.TasteDnaEngine.MAX_CODE_LENGTH) return null
        return runCatching {
            val matrix = QRCodeWriter().encode(
                content,
                BarcodeFormat.QR_CODE,
                sizePx,
                sizePx,
                mapOf(
                    EncodeHintType.MARGIN to 1,
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                ),
            )
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val rowOffset = y * w
                for (x in 0 until w) {
                    pixels[rowOffset + x] = if (matrix.get(x, y)) fgColor else bgColor
                }
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        }.getOrNull()
    }

    /**
     * Generates a QR bitmap off the UI thread on [dispatcher], honouring coroutine cancellation so
     * superseded keystroke or session renders never publish or leak native bitmap memory (BUG-028).
     */
    suspend fun renderQrBitmapAsync(
        content: String,
        sizePx: Int = 512,
        fgColor: Int = Color.BLACK,
        bgColor: Int = Color.WHITE,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): Bitmap? = withContext(dispatcher) {
        currentCoroutineContext().ensureActive()
        val bmp = renderQrBitmap(content, sizePx, fgColor, bgColor) ?: return@withContext null
        if (!currentCoroutineContext().isActive) {
            bmp.recycle()
            currentCoroutineContext().ensureActive()
        }
        bmp
    }

    suspend fun shareDna(
        context: Context,
        profile: TasteDnaProfile,
        code: String,
        chooserTitle: String,
    ): Boolean = shareBitmap(context, "distortion_taste_dna.png", chooserTitle) {
        renderDnaPoster(profile, code)
    }

    suspend fun shareMatch(
        context: Context,
        mine: TasteDnaProfile,
        match: TasteMatchResult,
        chooserTitle: String,
    ): Boolean = shareBitmap(context, "distortion_friend_match.png", chooserTitle) {
        renderMatchPoster(mine, match)
    }

    private suspend fun shareBitmap(
        context: Context,
        fileName: String,
        chooserTitle: String,
        render: () -> Bitmap,
    ): Boolean {
        val file = withContext(Dispatchers.IO) {
            runCatching {
                val bmp = render()
                try {
                    val dir = File(context.cacheDir, "shared").apply { mkdirs() }
                    File(dir, fileName).also { f ->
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

    private fun renderDnaPoster(profile: TasteDnaProfile, code: String): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawPosterBackground(c)

        val eyebrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#25D966")
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 86f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#B8B8C2")
            textSize = 44f
        }

        c.drawText("DISTORTION · TASTE DNA", 96f, 170f, eyebrowPaint)
        c.drawText(profile.nickname, 96f, 275f, titlePaint)
        val subText = if (profile.avgBpm != null) {
            "${profile.archetype} · ${profile.explorerScore}% Explorer · ${profile.avgBpm} BPM"
        } else {
            "${profile.archetype} · ${profile.explorerScore}% Explorer · ${profile.totalListens} plays"
        }
        c.drawText(subText, 96f, 345f, subPaint)

        // Top artists list
        val artistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 48f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        var y = 470f
        profile.topArtists.take(5).forEachIndexed { idx, a ->
            c.drawText("${idx + 1}.  ${a.name}", 96f, y, artistPaint)
            y += 74f
        }

        // Offline QR card
        val qr = renderQrBitmap(code, 540, Color.parseColor("#101014"), Color.WHITE)
        if (qr != null) {
            val cardRect = RectF(230f, 940f, 850f, 1560f)
            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            c.drawRoundRect(cardRect, 48f, 48f, cardPaint)
            c.drawBitmap(qr, null, RectF(270f, 980f, 810f, 1520f), null)
            qr.recycle()
        }

        val footPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8F8F99")
            textSize = 34f
            textAlign = Paint.Align.CENTER
        }
        c.drawText("Scan in Distortion → Taste DNA to match offline", W / 2f, 1650f, footPaint)
        return bmp
    }

    private fun renderMatchPoster(mine: TasteDnaProfile, match: TasteMatchResult): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawPosterBackground(c)

        val eyebrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#25D966")
            textSize = 38f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        val scorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 230f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val namesPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D8D8E0")
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val itemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 46f
        }

        c.drawText("DISTORTION · SONIC MATCH", 96f, 180f, eyebrowPaint)
        c.drawText("${match.scorePercent}%", 96f, 450f, scorePaint)
        c.drawText("${mine.nickname}  ×  ${match.friendName}", 96f, 550f, namesPaint)

        var y = 700f
        if (match.sharedArtists.isNotEmpty()) {
            c.drawText("SHARED ARTISTS", 96f, y, eyebrowPaint)
            y += 66f
            match.sharedArtists.take(5).forEach { artist ->
                c.drawText("•  $artist", 96f, y, itemPaint)
                y += 68f
            }
        }
        y += 50f
        if (match.discoveriesFromFriend.isNotEmpty()) {
            c.drawText("NEW TO TRY FROM ${match.friendName.uppercase()}", 96f, y, eyebrowPaint)
            y += 66f
            match.discoveriesFromFriend.take(4).forEach { artist ->
                c.drawText("•  $artist", 96f, y, itemPaint)
                y += 68f
            }
        }
        return bmp
    }

    private fun drawPosterBackground(c: Canvas) {
        val bgPaint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, W.toFloat(), H.toFloat(),
                intArrayOf(Color.parseColor("#0A0D0C"), Color.parseColor("#102218"), Color.parseColor("#0B0B0F")),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), bgPaint)
    }
}
