package com.music.spotui.ui.components

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TasteDnaShareCardTest {

    @Test
    fun tcBug031A_reportsFailureOnCompressionProviderAndChooserErrorsAndGrantsReadOnlyOnSuccess() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val tempRoot = Files.createTempDirectory("taste_dna_share_test").toFile()
        try {
            // 1. PNG compression returns false -> Failed(WRITE_FAILED) and deletes empty file.
            val compressFail = TasteDnaShareCard.shareBitmapDetailed(
                context = ctx,
                filePrefix = "dna",
                chooserTitle = "Taste DNA",
                render = { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888) },
                ioDispatcher = Dispatchers.Unconfined,
                cacheDirProvider = { tempRoot },
                compressPng = { _, _ -> false },
                uriForFile = { Uri.parse("content://test/${it.name}") },
                launchChooser = {},
                clockMs = { 10_000L },
                uniqueSuffix = { "aaaa1111" },
            )
            assertTrue(compressFail is TasteDnaShareCard.ShareOutcome.Failed)
            assertEquals(
                TasteDnaShareCard.ShareFailureReason.WRITE_FAILED,
                (compressFail as TasteDnaShareCard.ShareOutcome.Failed).reason,
            )
            assertFalse(File(File(tempRoot, "shared"), "dna_10000_aaaa1111.png").exists())

            // 2. FileProvider error -> Failed(PROVIDER_FAILED) and removes orphaned temp file.
            val providerFail = TasteDnaShareCard.shareBitmapDetailed(
                context = ctx,
                filePrefix = "dna",
                chooserTitle = "Taste DNA",
                render = { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888) },
                ioDispatcher = Dispatchers.Unconfined,
                cacheDirProvider = { tempRoot },
                compressPng = { _, out -> out.write(byteArrayOf(1, 2, 3, 4)); true },
                uriForFile = { throw IllegalArgumentException("Unconfigured FileProvider") },
                launchChooser = {},
                clockMs = { 10_001L },
                uniqueSuffix = { "bbbb2222" },
            )
            assertTrue(providerFail is TasteDnaShareCard.ShareOutcome.Failed)
            assertEquals(
                TasteDnaShareCard.ShareFailureReason.PROVIDER_FAILED,
                (providerFail as TasteDnaShareCard.ShareOutcome.Failed).reason,
            )
            assertFalse(File(File(tempRoot, "shared"), "dna_10001_bbbb2222.png").exists())

            // 3. Chooser launch ActivityNotFoundException -> Failed(LAUNCH_FAILED), never escapes.
            val launchFail = TasteDnaShareCard.shareBitmapDetailed(
                context = ctx,
                filePrefix = "dna",
                chooserTitle = "Taste DNA",
                render = { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888) },
                ioDispatcher = Dispatchers.Unconfined,
                cacheDirProvider = { tempRoot },
                compressPng = { _, out -> out.write(byteArrayOf(1, 2, 3, 4)); true },
                uriForFile = { Uri.parse("content://test/${it.name}") },
                launchChooser = { throw ActivityNotFoundException("No share target") },
                clockMs = { 10_002L },
                uniqueSuffix = { "cccc3333" },
            )
            assertTrue(launchFail is TasteDnaShareCard.ShareOutcome.Failed)
            assertEquals(
                TasteDnaShareCard.ShareFailureReason.LAUNCH_FAILED,
                (launchFail as TasteDnaShareCard.ShareOutcome.Failed).reason,
            )

            // 4. Successful share: read-only URI permission grant (no write flag), ACTION_CHOOSER wrapping ACTION_SEND.
            var launchedIntent: Intent? = null
            val ok = TasteDnaShareCard.shareBitmapDetailed(
                context = ctx,
                filePrefix = "dna",
                chooserTitle = "Taste DNA",
                render = { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888) },
                ioDispatcher = Dispatchers.Unconfined,
                cacheDirProvider = { tempRoot },
                compressPng = { _, out -> out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)); true },
                uriForFile = { Uri.parse("content://test.fileprovider/shared/${it.name}") },
                launchChooser = { launchedIntent = it },
                clockMs = { 10_003L },
                uniqueSuffix = { "dddd4444" },
            )
            assertEquals(TasteDnaShareCard.ShareOutcome.Launched, ok)
            val chooser = requireNotNull(launchedIntent)
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertEquals(0, chooser.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            @Suppress("DEPRECATION")
            val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("image/png", send.type)
            assertTrue((send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertEquals(0, send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun tcBug031B_isolatesTempFilesCleansStalePostersAndPreservesCancellation() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val tempRoot = Files.createTempDirectory("taste_dna_share_iso").toFile()
        try {
            val sharedDir = File(tempRoot, "shared").apply { mkdirs() }
            val staleFile = File(sharedDir, "distortion_taste_dna_old.png").apply {
                writeBytes(byteArrayOf(1, 2, 3))
                setLastModified(1_000L)
            }
            val recentFile = File(sharedDir, "distortion_taste_dna_recent.png").apply {
                writeBytes(byteArrayOf(4, 5, 6))
                setLastModified(100_000_000L - 60_000L)
            }

            val createdNames = mutableListOf<String>()
            var seq = 0
            repeat(2) {
                val outcome = TasteDnaShareCard.shareBitmapDetailed(
                    context = ctx,
                    filePrefix = "distortion_taste_dna",
                    chooserTitle = "Taste DNA",
                    render = { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888) },
                    ioDispatcher = Dispatchers.Unconfined,
                    cacheDirProvider = { tempRoot },
                    compressPng = { _, out -> out.write(byteArrayOf(1, 2, 3, 4)); true },
                    uriForFile = {
                        createdNames += it.name
                        Uri.parse("content://test/${it.name}")
                    },
                    launchChooser = {},
                    clockMs = { 100_000_000L + seq },
                    uniqueSuffix = { "id${++seq}" },
                )
                assertEquals(TasteDnaShareCard.ShareOutcome.Launched, outcome)
            }

            assertEquals(2, createdNames.size)
            assertNotEquals("Each share must use an isolated temporary filename", createdNames[0], createdNames[1])
            assertFalse("Stale poster older than maxAgeMs must be cleaned up", staleFile.exists())
            assertTrue("Recent in-flight poster must be preserved", recentFile.exists())

            // CancellationException must propagate, never be swallowed as Failed.
            var caughtCancel = false
            try {
                TasteDnaShareCard.shareBitmapDetailed(
                    context = ctx,
                    filePrefix = "distortion_taste_dna",
                    chooserTitle = "Taste DNA",
                    render = { throw CancellationException("User navigated away") },
                    ioDispatcher = Dispatchers.Unconfined,
                    cacheDirProvider = { tempRoot },
                )
            } catch (_: CancellationException) {
                caughtCancel = true
            }
            assertTrue("CancellationException must propagate without false failure", caughtCancel)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
