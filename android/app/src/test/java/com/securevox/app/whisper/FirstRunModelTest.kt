package com.securevox.app.whisper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstRunModelTest {

    private val PLENTY = 8_000_000_000L

    private fun suggested(l: WhisperLanguage) = FirstRunModel.offerFor(l, PLENTY).suggested

    @Test
    fun englishStaysOnTinyWithNoExtraOffer() {
        val o = FirstRunModel.offerFor(WhisperLanguage.ENGLISH, PLENTY)
        assertEquals(WhisperModel.TINY, o.suggested)
        assertFalse(o.offersAlternative)
        assertEquals(QualityTier.GOOD, o.tinyTier)
    }

    @Test
    fun suggestionsFollowTheBenchmarkTiers() {
        // tools/lang-bench/results.md: Tiny is GOOD for English only; Base reaches GOOD for es and ko.
        assertEquals(WhisperModel.BASE, suggested(WhisperLanguage.SPANISH))
        assertEquals(WhisperModel.BASE, suggested(WhisperLanguage.KOREAN))
        assertEquals(WhisperModel.BASE, suggested(WhisperLanguage.AUTO)) // Tiny misjudged the language 5 of 140 times
        // French, German, Italian, Portuguese, Russian, Japanese only reach GOOD with Small.
        for (l in listOf(
            WhisperLanguage.FRENCH, WhisperLanguage.GERMAN, WhisperLanguage.ITALIAN,
            WhisperLanguage.PORTUGUESE, WhisperLanguage.RUSSIAN, WhisperLanguage.JAPANESE
        )) {
            assertEquals(l.code, WhisperModel.SMALL, suggested(l))
        }
        // Small is only FAIR for these, but still clearly the best measured; Hindi is POOR everywhere.
        for (l in listOf(
            WhisperLanguage.DUTCH, WhisperLanguage.POLISH, WhisperLanguage.CHINESE,
            WhisperLanguage.ARABIC, WhisperLanguage.HINDI
        )) {
            assertEquals(l.code, WhisperModel.SMALL, suggested(l))
        }
    }

    @Test
    fun everyNonEnglishLanguageOffersTinyAsTheQuickAlternative() {
        for (l in WhisperLanguage.entries) {
            val o = FirstRunModel.offerFor(l, PLENTY)
            assertEquals(l.code, l != WhisperLanguage.ENGLISH, o.offersAlternative)
        }
    }

    @Test
    fun suggestionIsNeverWorseThanTiny() {
        for (l in WhisperLanguage.entries) {
            val o = FirstRunModel.offerFor(l, PLENTY)
            assertTrue(l.code, o.suggestedTier <= o.tinyTier) // GOOD < FAIR < POOR
        }
    }

    @Test
    fun largeDownloadsAlwaysAskFirstTinyDoesNot() {
        assertFalse(FirstRunModel.needsSizeConfirmation(WhisperModel.TINY))
        assertTrue(FirstRunModel.needsSizeConfirmation(WhisperModel.BASE))
        assertTrue(FirstRunModel.needsSizeConfirmation(WhisperModel.SMALL))
    }

    @Test
    fun wifiIsSuggestedOnlyForBigDownloadsOnMeteredData() {
        assertTrue(FirstRunModel.suggestWifi(WhisperModel.SMALL, NetworkState.METERED))
        assertFalse(FirstRunModel.suggestWifi(WhisperModel.SMALL, NetworkState.UNMETERED))
        assertFalse(FirstRunModel.suggestWifi(WhisperModel.SMALL, NetworkState.UNKNOWN))
        assertFalse(FirstRunModel.suggestWifi(WhisperModel.TINY, NetworkState.METERED))
    }

    @Test
    fun savedModelWinsWhenInstalled() {
        val installed = setOf(WhisperModel.TINY, WhisperModel.SMALL)
        assertEquals(WhisperModel.TINY, ModelSelection.effective(WhisperModel.TINY, installed, WhisperLanguage.FRENCH))
    }

    @Test
    fun missingSavedModelFallsBackToTheBestInstalledForTheLanguage() {
        // Setup downloaded only Small; the default saved choice (Tiny) is not on the phone.
        assertEquals(
            WhisperModel.SMALL,
            ModelSelection.effective(WhisperModel.TINY, setOf(WhisperModel.SMALL), WhisperLanguage.FRENCH)
        )
        assertEquals(
            WhisperModel.BASE,
            ModelSelection.effective(null, setOf(WhisperModel.BASE, WhisperModel.SMALL), WhisperLanguage.SPANISH)
        )
        // Equal tier: the smaller file wins.
        assertEquals(
            WhisperModel.TINY,
            ModelSelection.effective(WhisperModel.SMALL, setOf(WhisperModel.TINY), WhisperLanguage.ENGLISH)
        )
    }

    @Test
    fun noModelMeansNull() {
        assertNull(ModelSelection.effective(WhisperModel.TINY, emptySet(), WhisperLanguage.ENGLISH))
    }

    @Test
    fun setupBlocksOnlyUntilModelOrSkip() {
        assertTrue(SetupGate.needsSetup(anyModelInstalled = false, skipped = false))
        assertFalse(SetupGate.needsSetup(anyModelInstalled = false, skipped = true))
        assertFalse(SetupGate.needsSetup(anyModelInstalled = true, skipped = false))
        assertFalse(SetupGate.needsSetup(anyModelInstalled = true, skipped = true))
    }

    @Test
    fun canTranscribeOnlyWithAModel() {
        assertFalse(SetupGate.canTranscribe(false))
        assertTrue(SetupGate.canTranscribe(true))
    }

    // ---- Preselection never exceeds what the phone can run (follow-up to the #33 language defaults) ----

    private val allPoorNonHindi = listOf(
        WhisperLanguage.BENGALI, WhisperLanguage.TELUGU, WhisperLanguage.MARATHI,
        WhisperLanguage.TAMIL, WhisperLanguage.URDU
    )

    @Test
    fun noMemoryFigureNeverPreselectsSmall() {
        for (l in WhisperLanguage.entries) {
            assertTrue(l.code, FirstRunModel.offerFor(l).suggested != WhisperModel.SMALL)
        }
        for (l in allPoorNonHindi + WhisperLanguage.HINDI) {
            assertEquals(l.code, WhisperModel.BASE, FirstRunModel.offerFor(l).suggested)
        }
    }

    @Test
    fun smallPhonesAreNotPreselectedTheBigDownload() {
        // A "3 GB" phone reports about 2.7e9 bytes: Small is "likely to fail" there (MemoryPolicy), Base is fine.
        val threeGb = 2_700_000_000L
        for (l in allPoorNonHindi + WhisperLanguage.HINDI + WhisperLanguage.FRENCH) {
            assertEquals(l.code, WhisperModel.BASE, FirstRunModel.offerFor(l, threeGb).suggested)
        }
        // A "2 GB" phone (1.8e9): not even Base is recommended, so the quick Tiny stays the default.
        val twoGb = 1_800_000_000L
        for (l in allPoorNonHindi + WhisperLanguage.HINDI) {
            val o = FirstRunModel.offerFor(l, twoGb)
            assertEquals(l.code, WhisperModel.TINY, o.suggested)
            assertFalse(l.code, o.offersAlternative)
        }
    }

    @Test
    fun capablePhonesKeepTheLanguageBenchmarkPick() {
        // From 3.0e9 bytes Small may be suggested (with its size confirmation); Hindi behaves as before on such phones.
        for (ram in listOf(3_000_000_000L, 3_800_000_000L, 5_700_000_000L, 12_000_000_000L)) {
            assertEquals(WhisperModel.SMALL, FirstRunModel.offerFor(WhisperLanguage.HINDI, ram).suggested)
            assertEquals(WhisperModel.SMALL, FirstRunModel.offerFor(WhisperLanguage.FRENCH, ram).suggested)
            assertEquals(WhisperModel.BASE, FirstRunModel.offerFor(WhisperLanguage.HINGLISH, ram).suggested)
            assertEquals(WhisperModel.TINY, FirstRunModel.offerFor(WhisperLanguage.ENGLISH, ram).suggested)
        }
    }

    @Test
    fun theSuggestionIsNeverBiggerThanThePhoneCanRun() {
        for (l in WhisperLanguage.entries) {
            for (ram in listOf(1_000_000_000L, 1_800_000_000L, 2_700_000_000L, 3_800_000_000L, 8_000_000_000L)) {
                val m = FirstRunModel.offerFor(l, ram).suggested
                val advice = com.securevox.app.util.MemoryPolicy.modelAdvice(m, ram).advice
                assertTrue("${l.code} on $ram", advice != com.securevox.app.util.MemoryPolicy.ModelAdvice.LIKELY_TO_FAIL)
                if (m == WhisperModel.BASE) {
                    assertTrue("${l.code} on $ram", ram >= com.securevox.app.util.MemoryPolicy.BASE_MIN_TOTAL_BYTES)
                }
            }
        }
    }
}
