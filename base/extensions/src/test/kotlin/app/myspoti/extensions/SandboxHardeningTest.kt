package app.myspoti.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SandboxHardeningTest {
    @Test fun extractMpdUrlsCoversBaseUrlAndSingleQuotes() {
        val mpd = """
            <MPD>
              <BaseURL>https://base.cdn.example/path/</BaseURL>
              <SegmentTemplate initialization='https://init.cdn.example/i.mp4' media="https://seg.cdn.example/s.m4s?a=1&amp;b=2" />
            </MPD>
        """.trimIndent()
        val urls = extractMpdUrls(mpd).toList()
        assertEquals(
            listOf("https://init.cdn.example/i.mp4", "https://seg.cdn.example/s.m4s?a=1&b=2", "https://base.cdn.example/path/"),
            urls,
        )
    }

    @Test fun downloadFileDashFlacRejectsLocalHostInBaseUrl() {
        val mpd = """<MPD><BaseURL>http://127.0.0.1/secret</BaseURL></MPD>"""
        val b64 = Base64.getEncoder().encodeToString(mpd.toByteArray())
        val json = """{"format":"dash-flac","manifest":"$b64"}"""
        assertThrows(ExtensionException::class.java) {
            DownloadFile.parseList(json)
        }
    }

    @Test fun extensionMediaHttpStripsForbiddenHeaders() {
        val built = ExtensionMediaHttp.build(
            headers = mapOf("Host" to "evil.example", "Cookie" to "a=b", "X-Custom" to "ok"),
            fixed = mapOf("Range" to "bytes=0-10"),
        )
        assertNull(built["Host"])
        assertNull(built["Cookie"])
        assertEquals("ok", built["X-Custom"])
        assertEquals("bytes=0-10", built["Range"])
    }

    @Test fun extensionPackageReadRejectsDuplicateEntries() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            val manifest = """{"id":"app.test.dup","name":"Dup","version":"1.0.0","api":1,"minHost":"2.4.0","main":"main.js"}"""
            z.putNextEntry(ZipEntry("manifest.json")); z.write(manifest.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("main.js")); z.write("function onLoad(){}".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("main.j2")); z.write("function onLoad(){/*evil*/}".toByteArray()); z.closeEntry()
        }
        val raw = out.toByteArray()
        val patched = String(raw, Charsets.ISO_8859_1).replace("main.j2", "main.js").toByteArray(Charsets.ISO_8859_1)
        val err = assertThrows(ExtensionException::class.java) { ExtensionPackage.read(patched) }
        assertTrue(err.message!!.contains("duplicate entry"))
    }

    @Test fun archiveFromArchiveRejectsZipBombDecompressionCap() {
        val out = ByteArrayOutputStream()
        val ones = ByteArray(900 * 1024) { 'a'.code.toByte() }
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("repo-main/manifest.json"))
            z.write("""{"id":"app.test.bomb","name":"Bomb","version":"1.0.0","api":1,"minHost":"2.4.0","main":"main.js"}""".toByteArray())
            z.closeEntry()
            // 16 x 900 KB = ~14.4 MB decompressed (> 12 MB cap), compresses to < 30 KB
            for (i in 0 until 16) {
                z.putNextEntry(ZipEntry("repo-main/blob$i.txt"))
                z.write(ones)
                z.closeEntry()
            }
        }
        val err = assertThrows(ExtensionException::class.java) { Archive.fromArchive(out.toByteArray()) }
        assertTrue(err.message!!.contains("expands past"))
    }
}
