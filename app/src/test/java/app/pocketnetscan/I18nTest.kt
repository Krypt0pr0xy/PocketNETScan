package app.pocketnetscan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Fails when a UI text has no English translation (run tools/i18n_build.py after adding texts). */
class I18nTest {
    @Test fun everyTextTranslated() {
        val p = ProcessBuilder("python3", "../tools/i18n_extract.py").redirectErrorStream(true).start()
        val keys = p.inputStream.bufferedReader().readLines()
        p.waitFor()
        val have = File("src/main/assets/i18n_en.txt").readLines().filter { "\t" in it }.map { it.substringBefore('\t') }.toSet()
        val missing = keys.filter { it !in have }
        assertTrue("${keys.size} keys", keys.size > 500)
        assertEquals("missing English texts (tools/i18n_build.py): $missing", emptyList<String>(), missing)
    }

    @Test fun placeholdersKept() {
        for (l in File("src/main/assets/i18n_en.txt").readLines().filter { "\t" in it && !it.startsWith("#") }) {
            val (de, en) = l.split('\t', limit = 2)
            val ph = Regex("\\{\\d}")
            assertEquals("placeholders in: $l", ph.findAll(de).map { it.value }.toSet(), ph.findAll(en).map { it.value }.toSet())
        }
    }
}
