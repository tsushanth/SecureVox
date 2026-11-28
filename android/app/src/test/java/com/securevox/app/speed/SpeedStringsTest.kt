package com.securevox.app.speed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Strings that are shown with stringResource(id) are NOT run through String.format, so a doubled percent sign shows up as "%%"
 * on screen. Only strings that are formatted with arguments (getString(id, args)) escape the percent sign.
 */
class SpeedStringsTest {
    private fun res(): File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private val shownWithoutFormatting = listOf("speed_short_chunks_sub")

    @Test
    fun unformattedStringsNeverCarryADoubledPercentInAnyLocale() {
        val folders = res().listFiles { f -> f.isDirectory && f.name.startsWith("values") && File(f, "strings.xml").exists() }!!
        assertTrue("expected 30 value folders", folders.size >= 30)
        for (dir in folders) {
            val text = File(dir, "strings.xml").readText()
            for (key in shownWithoutFormatting) {
                val m = Regex("""<string name="$key"([^>]*)>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).find(text)
                assertTrue("${dir.name} lacks $key", m != null)
                assertFalse("${dir.name} $key shows a literal %%", m!!.groupValues[2].contains("%%"))
                assertTrue("${dir.name} $key must be marked formatted=\"false\"", m.groupValues[1].contains("formatted=\"false\""))
            }
        }
    }

    @Test
    fun formattedNotificationStringsKeepTheirDoubledPercent() {
        val en = File(res(), "values/strings.xml").readText()
        // Used with getString(id, args): String.format turns %% into one percent sign.
        assertTrue(en.contains("""<string name="notif_bg_text">%1${'$'}d%% done"""))
    }
}
