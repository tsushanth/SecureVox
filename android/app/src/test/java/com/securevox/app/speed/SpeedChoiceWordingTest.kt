package com.securevox.app.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The wording of the transcription choice (Settings > Transcription, the card on the recordings screen, the progress
 * notification). Every locale carries the same keys with the same placeholders as English, nothing shown to the user uses
 * the internal names, and the strings that were replaced are gone everywhere.
 */
class SpeedChoiceWordingTest {
    private val changedKeys = listOf(
        "speed_title", "speed_mode_instant", "speed_mode_background", "speed_mode_auto_desc", "speed_mode_instant_desc",
        "speed_mode_background_desc", "speed_either_way", "speed_card_slow_title", "speed_card_slow_body", "speed_options_title",
        "speed_result", "speed_only_charging_sub", "notif_bg_title", "notif_bg_switched"
    )
    private val removedKeys = listOf("speed_card_title", "speed_card_fast", "speed_card_background", "speed_mode_background_eta")

    private fun res(): File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private fun strings(file: File): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(file.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    private fun placeholders(s: String): List<String> = Regex("""%\d\$[ds]""").findAll(s).map { it.value }.sorted().toList()

    private fun locales(): List<File> =
        res().listFiles { f -> f.isDirectory && f.name.startsWith("values-") && File(f, "strings.xml").exists() }!!.sortedBy { it.name }

    @Test
    fun everyLocaleHasTheChangedKeysWithTheEnglishPlaceholders() {
        val english = strings(File(res(), "values/strings.xml"))
        val folders = locales()
        assertTrue("expected 29 locale folders, found ${folders.size}", folders.size >= 29)
        for (dir in folders) {
            val t = strings(File(dir, "strings.xml"))
            for (key in changedKeys) {
                val value = t[key]
                assertTrue("${dir.name} is missing $key", !value.isNullOrBlank())
                assertEquals("${dir.name} $key placeholders", placeholders(english.getValue(key)), placeholders(value!!))
                // None of these goes through a percent-bearing format except as an argument: a stray or doubled % would show on screen.
                assertFalse("${dir.name} $key carries a percent sign", value.contains('%') && placeholders(value).isEmpty())
                assertFalse("${dir.name} $key has an unescaped apostrophe or quote", Regex("""(?<!\\)['"]""").containsMatchIn(value))
                assertFalse("${dir.name} $key still holds an English template marker", value.contains("{B}") || value.contains("{L}"))
            }
            for (key in removedKeys) assertFalse("${dir.name} still has the replaced string $key", t.containsKey(key))
        }
    }

    @Test
    fun theCardTitleCarriesTheMinutesAndTheResultCarriesNumberAndModel() {
        val en = strings(File(res(), "values/strings.xml"))
        assertEquals(listOf("%1\$d"), placeholders(en.getValue("speed_card_slow_title")))
        assertEquals(listOf("%1\$s", "%2\$s"), placeholders(en.getValue("speed_result")))
        for (key in removedKeys) assertFalse("English still has $key", en.containsKey(key))
    }

    @Test
    fun englishChoiceTextUsesNoInternalNamesOrJargon() {
        val en = strings(File(res(), "values/strings.xml"))
        val banned = Regex("""instant|probe|\brtf\b|real[ -]time|dot-?product|foreground|in the background""", RegexOption.IGNORE_CASE)
        for (key in changedKeys) {
            assertFalse("$key uses internal wording: ${en.getValue(key)}", banned.containsMatchIn(en.getValue(key)))
        }
    }

    @Test
    fun noUserVisibleStringStillUsesTheOldBatteryFriendlyName() {
        // "Battery-friendly" read as the system's battery saver and promised a saving nobody measured.
        val files = listOf(File(res(), "values/strings.xml")) + locales().map { File(it, "strings.xml") }
        for (f in files) {
            val t = strings(f)
            for (key in changedKeys) assertFalse("${f.parentFile.name} $key", t.getValue(key).contains("Battery-friendly", ignoreCase = true))
        }
        val en = strings(File(res(), "values/strings.xml"))
        assertFalse(en.values.any { it.contains("battery-friendly", ignoreCase = true) })
    }

    @Test
    fun theTwoLabelsDifferInEveryLocale() {
        for (dir in locales()) {
            val t = strings(File(dir, "strings.xml"))
            assertTrue("${dir.name} labels", t.getValue("speed_mode_instant") != t.getValue("speed_mode_background"))
        }
    }

    @Test
    fun theNoCaptionsOptionSaysItDoesNotPauseWhileCharging() {
        // JobMachine.pauseReason: low battery and battery saver pause only when the phone is not charging.
        val en = strings(File(res(), "values/strings.xml"))
        assertTrue(en.getValue("speed_mode_background_desc").contains("(not while the phone is charging)"))
    }

    @Test
    fun theTwoOptionsAreNamedForTheirConsequenceNotForSpeed() {
        val en = strings(File(res(), "values/strings.xml"))
        assertEquals("With live captions", en["speed_mode_instant"])
        assertEquals("Without live captions", en["speed_mode_background"])
        val labels = listOf("speed_mode_instant", "speed_mode_background", "speed_mode_auto").map { en.getValue(it).lowercase() }
        for (l in labels) assertFalse("a label implies a speed advantage: $l", Regex("fast|quick|slow|instant").containsMatchIn(l))
    }

    @Test
    fun theNewLabelAppearsOnlyAsTheSwitchTargetNeverInPlaceOfTheSystemsBatterySaver() {
        // Renaming a mode whose old label was the same word as the system's battery saver (zh, th) also replaced the
        // "battery saver is on" phrase: "...or you switch on \"Without live captions\"". The label may appear in the live-captions
        // option text exactly once, as the option it switches to.
        for (dir in locales()) {
            val t = strings(File(dir, "strings.xml"))
            val label = t.getValue("speed_mode_background").replace("\\'", "'")
            val desc = t.getValue("speed_mode_instant_desc").replace("\\'", "'")
            assertEquals("${dir.name} speed_mode_instant_desc names the other option once", 1, desc.windowed(label.length).count { it == label })
        }
    }

    @Test
    fun theBatterySaverTermStillAppearsInTheSentencesThatMentionIt() {
        // The terms the system itself uses in this language, taken from the strings that were never renamed.
        val terms = mapOf(
            "values-zh-rCN" to "省电模式", "values-zh-rTW" to "省電模式", "values-zh-rHK" to "省電模式",
            "values-b+zh+Hant" to "省電模式", "values-th" to "โหมดประหยัดแบตเตอรี่"
        )
        for ((folder, term) in terms) {
            val t = strings(File(res(), "$folder/strings.xml"))
            assertTrue("$folder test string lost its term", t.getValue("speed_test_saver").contains(term))
            for (key in listOf("speed_mode_instant_desc", "speed_mode_background_desc")) {
                assertTrue("$folder $key lost the battery saver term $term", t.getValue(key).contains(term))
            }
        }
    }
}
