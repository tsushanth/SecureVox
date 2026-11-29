package com.securevox.app.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The wording of the one live captions switch, the line shown when Automatic turned it off, and the progress text. Every locale
 * carries the same keys with the same placeholders as English, no screen names the old modes, and the strings that were replaced
 * are gone everywhere.
 */
class SpeedChoiceWordingTest {
    private val changedKeys = listOf("live_captions", "live_captions_subtitle", "speed_slow_note", "speed_slow_eta", "speed_turn_on", "speed_title")
    private val removedKeys = listOf(
        "speed_mode_auto", "speed_mode_auto_desc", "speed_mode_instant", "speed_mode_instant_desc", "speed_mode_background",
        "speed_mode_background_desc", "speed_either_way", "speed_card_slow_title", "speed_card_slow_body",
        "speed_card_title", "speed_card_fast", "speed_card_background", "speed_mode_background_eta"
    )

    private fun res(): File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private fun strings(file: File): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(file.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    private fun placeholders(s: String): List<String> = Regex("""%\d\$[ds]""").findAll(s).map { it.value }.sorted().toList()

    private fun locales(): List<File> =
        res().listFiles { f -> f.isDirectory && f.name.startsWith("values-") && File(f, "strings.xml").exists() }!!.sortedBy { it.name }

    private val en get() = strings(File(res(), "values/strings.xml"))

    @Test
    fun everyLocaleHasTheChangedKeysWithTheEnglishPlaceholders() {
        val english = en
        val folders = locales()
        assertTrue("expected 29 locale folders, found ${folders.size}", folders.size >= 29)
        for (dir in folders) {
            val t = strings(File(dir, "strings.xml"))
            for (key in changedKeys) {
                val value = t[key]
                assertTrue("${dir.name} is missing $key", !value.isNullOrBlank())
                assertEquals("${dir.name} $key placeholders", placeholders(english.getValue(key)), placeholders(value!!))
                assertFalse("${dir.name} $key carries a percent sign", value.contains('%') && placeholders(value).isEmpty())
                assertFalse("${dir.name} $key has an unescaped apostrophe or quote", Regex("""(?<!\\)['"]""").containsMatchIn(value))
            }
            for (key in removedKeys) assertFalse("${dir.name} still has the removed string $key", t.containsKey(key))
        }
        for (key in removedKeys) assertFalse("English still has $key", english.containsKey(key))
    }

    @Test
    fun theSwitchTheNoteAndTheLineSayWhatTheyAreMeantToSay() {
        val e = en
        assertEquals("Show live captions while recording", e["live_captions"])
        assertEquals("The saved transcript is made when you stop.", e["live_captions_subtitle"])
        assertEquals("We turned live captions off because this phone cannot keep up; you can turn them on.", e["speed_slow_note"])
        assertEquals("10 minutes of audio takes about %1\$d minutes on this phone.", e["speed_slow_eta"])
        assertEquals(listOf("%1\$d"), placeholders(e.getValue("speed_slow_eta")))
    }

    @Test
    fun noLocaleClaimsBatteryUseThatWasNeverMeasured() {
        // The switch note keeps only what the code proves (LiveTranscriber: the saved transcript comes from the full pass when recording stops).
        val english = en.getValue("live_captions_subtitle")
        assertFalse(english.contains("battery", ignoreCase = true))
        for (dir in locales()) {
            val t = strings(File(dir, "strings.xml")).getValue("live_captions_subtitle")
            assertTrue("${dir.name} should be one sentence like English", t.count { it in ".。।" } <= 1)
        }
    }

    @Test
    fun noUserVisibleStringNamesAnOldModeOrUsesJargon() {
        val banned = Regex(
            """instant|probe|\brtf\b|dot-?product|foreground|battery-friendly|automatic \(recommended\)|fast on this phone""",
            RegexOption.IGNORE_CASE
        )
        for ((k, v) in en) assertFalse("$k uses an old mode name or jargon: $v", banned.containsMatchIn(v))
        for ((k, v) in en) assertFalse("$k is still a mode label: $v", v == "With live captions" || v == "Without live captions")
        for (key in changedKeys) assertFalse("$key says real time: ${en.getValue(key)}", en.getValue(key).contains("real time", ignoreCase = true))
    }

    @Test
    fun theBatterySaverTermStillAppearsWhereTheSystemFeatureIsNamed() {
        // zh and th once lost it to a search and replace of a label that was the same word. The strings that name it are not edited by this change.
        val terms = mapOf(
            "values-zh-rCN" to "省电模式", "values-zh-rTW" to "省電模式", "values-zh-rHK" to "省電模式",
            "values-b+zh+Hant" to "省電模式", "values-th" to "โหมดประหยัดแบตเตอรี่"
        )
        for ((folder, term) in terms) {
            val t = strings(File(res(), "$folder/strings.xml"))
            for (key in listOf("speed_test_saver", "notif_bg_paused_saver")) {
                assertTrue("$folder $key lost the battery saver term $term", t.getValue(key).contains(term))
            }
        }
    }

    @Test
    fun theSwitchTitleAndNoteAreTranslatedInEveryLocale() {
        val english = en
        for (dir in locales()) {
            val t = strings(File(dir, "strings.xml"))
            for (key in listOf("live_captions", "speed_slow_note")) {
                assertTrue("${dir.name} $key is still the English text", t.getValue(key) != english.getValue(key))
            }
        }
    }
}
