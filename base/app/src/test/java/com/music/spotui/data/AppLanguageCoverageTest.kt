package com.music.spotui.data

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AppLanguageCoverageTest {
    private fun loadTranslatableKeys(dir: File): Set<String> {
        val keys = HashSet<String>()
        val factory = DocumentBuilderFactory.newInstance()
        val files = dir.listFiles { f -> f.isFile && f.extension == "xml" } ?: return keys
        for (file in files) {
            val doc = factory.newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? org.w3c.dom.Element ?: continue
                if (el.getAttribute("translatable") == "false") continue
                val name = el.getAttribute("name")
                if (name.isNotBlank()) keys += name
            }
        }
        return keys
    }

    private fun resDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"), File("base/app/src/main/res"))
        return candidates.firstOrNull { File(it, "values/strings.xml").isFile }
            ?: error("Could not locate app/src/main/res from ${File(".").absolutePath}")
    }

    @Test fun everyListedAppLanguageMeetsEightyPercentCoverage() {
        val res = resDir()
        val baseKeys = loadTranslatableKeys(File(res, "values"))
        assertTrue("Expected base strings in res/values", baseKeys.size > 100)
        for (tag in AppLanguage.AVAILABLE) {
            if (tag == AppLanguage.SYSTEM || tag == "en") continue
            val qualifier = tag.replace("-", "-r")
            val localeDir = File(res, "values-$qualifier")
            assertTrue("Missing resource directory for $tag: ${localeDir.path}", localeDir.isDirectory)
            val translated = loadTranslatableKeys(localeDir).intersect(baseKeys)
            val coverage = translated.size.toDouble() / baseKeys.size
            assertTrue(
                "Locale $tag has only ${(coverage * 100).toInt()}% coverage (${translated.size}/${baseKeys.size}); must be >= 80%",
                coverage >= 0.80,
            )
        }
    }
}
