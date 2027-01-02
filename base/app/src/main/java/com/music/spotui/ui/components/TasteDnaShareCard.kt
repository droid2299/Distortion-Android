package com.music.spotui.ui.components

import android.content.ActivityNotFoundException
import android.content.ClipData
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
import android.net.Uri
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.music.spotui.data.ai.TasteDnaProfile
import com.music.spotui.data.ai.TasteMatchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.UUID

/**
 * Generates crisp offline ZXing QR bitmaps and 1080×1920 share posters for Taste DNA & Friend Match.
 */
object TasteDnaShareCard {
    private const val W = 1080
    private const val H = 1920
    internal const val STALE_FILE_MAX_AGE_MS = 15L * 60L * 1000L

    enum class ShareFailureReason {
        RENDER_FAILED,
        WRITE_FAILED,
        PROVIDER_FAILED,
        LAUNCH_FAILED,
    }

    sealed interface ShareOutcome {
        /** System share chooser launched cleanly (does not claim the user completed sharing). */
        data object Launched : ShareOutcome
        data class Failed(val reason: ShareFailureReason, val cause: Throwable? = null) : ShareOutcome
    }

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

    suspend fun shareDna(
        context: Context,
        profile: TasteDnaProfile,
        code: String,
        chooserTitle: String,
    ): Boolean = shareDnaDetailed(context, profile, code, chooserTitle) is ShareOutcome.Launched

    suspend fun shareDnaDetailed(
        context: Context,
        profile: TasteDnaProfile,
        code: String,
        chooserTitle: String,
    ): ShareOutcome = shareBitmapDetailed(
        context = context,
        filePrefix = "distortion_taste_dna",
        chooserTitle = chooserTitle,
        render = { renderDnaPoster(profile, code) },
    )

    suspend fun shareMatch(
        context: Context,
        mine: TasteDnaProfile,
        match: TasteMatchResult,
        chooserTitle: String,
    ): Boolean = shareMatchDetailed(context, mine, match, chooserTitle) is ShareOutcome.Launched

    suspend fun shareMatchDetailed(
        context: Context,
        mine: TasteDnaProfile,
        match: TasteMatchResult,
        chooserTitle: String,
    ): ShareOutcome = shareBitmapDetailed(
        context = context,
        filePrefix = "distortion_friend_match",
        chooserTitle = chooserTitle,
        render = { renderMatchPoster(mine, match) },
    )

    /** Removes stale PNG posters older than [maxAgeMs] from the shared cache directory without touching [keepFile]. */
    internal fun cleanupStaleFiles(
        dir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = STALE_FILE_MAX_AGE_MS,
        keepFile: File? = null,
    ) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (!child.isFile) continue
            if (keepFile != null && child.name == keepFile.name) continue
            if (!child.name.endsWith(".png", ignoreCase = true)) continue
            val age = nowMs - child.lastModified()
            if (age >= maxAgeMs) {
                runCatching { child.delete() }
            }
        }
    }

    internal suspend fun shareBitmapDetailed(
        context: Context,
        filePrefix: String,
        chooserTitle: String,
        render: () -> Bitmap,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        cacheDirProvider: () -> File = { context.cacheDir },
        compressPng: (Bitmap, OutputStream) -> Boolean = { bmp, out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
        },
        uriForFile: (File) -> Uri = { f ->
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
        },
        launchChooser: (Intent) -> Unit = { chooser -> context.startActivity(chooser) },
        clockMs: () -> Long = { System.currentTimeMillis() },
        uniqueSuffix: () -> String = { UUID.randomUUID().toString().substring(0, 8) },
    ): ShareOutcome {
        currentCoroutineContext().ensureActive()
        val written = withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val bmp = try {
                render()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                return@withContext Result.failure<File>(ShareStageException(ShareFailureReason.RENDER_FAILED, t))
            }
            var targetFile: File? = null
            try {
                currentCoroutineContext().ensureActive()
                val dir = File(cacheDirProvider(), "shared")
                if (!dir.exists() && !dir.mkdirs()) {
                    return@withContext Result.failure<File>(
                        ShareStageException(ShareFailureReason.WRITE_FAILED, IllegalStateException("Cannot create cache dir")),
                    )
                }
                val now = clockMs()
                cleanupStaleFiles(dir, nowMs = now)
                val file = File(dir, "${filePrefix}_${now}_${uniqueSuffix()}.png")
                targetFile = file
                val compressed = file.outputStream().use { out ->
                    compressPng(bmp, out).also { out.flush() }
                }
                if (!compressed || !file.exists() || file.length() <= 0L) {
                    runCatching { file.delete() }
                    return@withContext Result.failure<File>(
                        ShareStageException(ShareFailureReason.WRITE_FAILED, IllegalStateException("PNG compression failed")),
                    )
                }
                Result.success(file)
            } catch (ce: CancellationException) {
                targetFile?.let { runCatching { it.delete() } }
                throw ce
            } catch (t: Throwable) {
                targetFile?.let { runCatching { it.delete() } }
                Result.failure(ShareStageException(ShareFailureReason.WRITE_FAILED, t))
            } finally {
                bmp.recycle()
            }
        }

        val file = written.getOrElse { err ->
            val stage = (err as? ShareStageException)?.reason ?: ShareFailureReason.WRITE_FAILED
            return ShareOutcome.Failed(stage, err.cause ?: err)
        }

        currentCoroutineContext().ensureActive()
        val uri = try {
            uriForFile(file)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            runCatching { file.delete() }
            return ShareOutcome.Failed(ShareFailureReason.PROVIDER_FAILED, t)
        }

        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("image/png", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        currentCoroutineContext().ensureActive()
        return try {
            launchChooser(chooser)
            ShareOutcome.Launched
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ActivityNotFoundException) {
            ShareOutcome.Failed(ShareFailureReason.LAUNCH_FAILED, e)
        } catch (e: SecurityException) {
            ShareOutcome.Failed(ShareFailureReason.LAUNCH_FAILED, e)
        } catch (e: IllegalArgumentException) {
            ShareOutcome.Failed(ShareFailureReason.LAUNCH_FAILED, e)
        } catch (e: RuntimeException) {
            ShareOutcome.Failed(ShareFailureReason.LAUNCH_FAILED, e)
        }
    }

    private class ShareStageException(val reason: ShareFailureReason, cause: Throwable) : Exception(cause)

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
