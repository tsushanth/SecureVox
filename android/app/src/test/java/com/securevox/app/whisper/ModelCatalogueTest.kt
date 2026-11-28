package com.securevox.app.whisper

import com.securevox.app.util.MemoryPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The compact Hindi model is a catalogue entry that is off by default and switched on by configuration alone. */
class ModelCatalogueTest {
    private val url = "https://models.example.org/ggml-tiny-hi-q5_1.bin"

    @After
    fun restore() = ModelCatalogue.reset()

    @Test
    fun offByDefaultAndInvisible() {
        ModelCatalogue.override(ModelCatalogue.Config(false, ""))
        assertFalse(ModelCatalogue.isEnabled(WhisperModel.TINY_HI))
        assertEquals(listOf(WhisperModel.TINY, WhisperModel.BASE, WhisperModel.SMALL), WhisperModel.available)
        assertNull(ModelCatalogue.compactOfferFor(WhisperLanguage.HINDI, 1_800_000_000L))
        assertEquals("", ModelCatalogue.attributionBlocks())
    }

    @Test
    fun theShippedBuildConfigurationIsOff() {
        // No -P flags in the normal build: the entry must be off there too.
        ModelCatalogue.reset()
        assertFalse(ModelCatalogue.config.compactHindiActive)
        assertFalse(WhisperModel.TINY_HI in WhisperModel.available)
    }

    @Test
    fun enabledNeedsASecureUrl() {
        assertFalse(ModelCatalogue.Config(true, "").compactHindiActive)
        assertFalse(ModelCatalogue.Config(true, "http://insecure.example.org/m.bin").compactHindiActive)
        assertFalse(ModelCatalogue.Config(true, "https://").compactHindiActive)
        assertFalse(ModelCatalogue.Config(false, url).compactHindiActive)
        assertTrue(ModelCatalogue.Config(true, url).compactHindiActive)
    }

    @Test
    fun enablingIsAConfigChange() {
        ModelCatalogue.override(ModelCatalogue.Config(true, url))
        assertTrue(WhisperModel.TINY_HI in WhisperModel.available)
        assertEquals(url, ModelCatalogue.downloadUrl(WhisperModel.TINY_HI))
        assertTrue(ModelCatalogue.attributionBlocks().contains("CC BY 4.0"))
        assertTrue(ModelCatalogue.attributionBlocks().contains("Collabora"))
        assertTrue(ModelCatalogue.attributionBlocks().contains("https://creativecommons.org/licenses/by/4.0/"))
    }

    @Test
    fun stockModelsKeepTheirHostAndNeverTheCatalogueOne() {
        ModelCatalogue.override(ModelCatalogue.Config(true, url))
        assertEquals("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.bin", ModelCatalogue.downloadUrl(WhisperModel.TINY))
        assertEquals("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin", ModelCatalogue.downloadUrl(WhisperModel.SMALL))
    }

    @Test
    fun offeredOnlyToDevanagariHindiOnLowRamPhones() {
        ModelCatalogue.override(ModelCatalogue.Config(true, url))
        assertEquals(WhisperModel.TINY_HI, ModelCatalogue.compactOfferFor(WhisperLanguage.HINDI, 1_800_000_000L))
        assertEquals(WhisperModel.TINY_HI, ModelCatalogue.compactOfferFor(WhisperLanguage.HINDI, 2_900_000_000L))
        assertNull(ModelCatalogue.compactOfferFor(WhisperLanguage.HINDI, 3_000_000_000L))
        assertNull(ModelCatalogue.compactOfferFor(WhisperLanguage.HINDI, 7_000_000_000L))
        for (other in listOf(WhisperLanguage.ENGLISH, WhisperLanguage.HINGLISH, WhisperLanguage.AUTO, WhisperLanguage.SPANISH)) {
            assertNull(other.name, ModelCatalogue.compactOfferFor(other, 1_800_000_000L))
        }
    }

    @Test
    fun setupSuggestsTheCompactModelInsteadOfSmallOnALowRamPhone() {
        ModelCatalogue.override(ModelCatalogue.Config(true, url))
        val low = FirstRunModel.offerFor(WhisperLanguage.HINDI, 1_800_000_000L)
        assertEquals(WhisperModel.TINY_HI, low.suggested)
        val big = FirstRunModel.offerFor(WhisperLanguage.HINDI, 8_000_000_000L)
        assertEquals(WhisperModel.SMALL, big.suggested)
        ModelCatalogue.override(ModelCatalogue.Config(false, ""))
        // Off: no compact model, and Small would likely run out of memory on 1.8e9 bytes, so the quick Tiny stays preselected.
        assertEquals(WhisperModel.TINY, FirstRunModel.offerFor(WhisperLanguage.HINDI, 1_800_000_000L).suggested)
        assertEquals(WhisperModel.SMALL, FirstRunModel.offerFor(WhisperLanguage.HINDI, 8_000_000_000L).suggested)
    }

    @Test
    fun theLanguageBenchmarkPicksIgnoreTheCatalogueEntry() {
        ModelCatalogue.override(ModelCatalogue.Config(true, url))
        // Still Small for Hindi (all stock tiers are POOR), still Base for Hinglish, still Tiny for English.
        assertEquals(WhisperModel.SMALL, WhisperLanguage.HINDI.recommendedModel)
        assertEquals(WhisperModel.BASE, WhisperLanguage.HINGLISH.recommendedModel)
        assertEquals(WhisperModel.TINY, WhisperLanguage.ENGLISH.recommendedModel)
    }

    @Test
    fun theHindiOnlyModelIsUselessForOtherLanguages() {
        assertEquals(QualityTier.POOR, WhisperLanguage.ENGLISH.tierFor(WhisperModel.TINY_HI))
        assertEquals(QualityTier.POOR, WhisperLanguage.SPANISH.tierFor(WhisperModel.TINY_HI))
        assertEquals(ModelCatalogue.HINDI_COMPACT_TIER, WhisperLanguage.HINDI.tierFor(WhisperModel.TINY_HI))
    }

    @Test
    fun pickerListsItForHindiAndAutoOnly() {
        ModelCatalogue.override(ModelCatalogue.Config(true, url))
        assertTrue(ModelCatalogue.listedFor(WhisperModel.TINY_HI, WhisperLanguage.HINDI))
        assertTrue(ModelCatalogue.listedFor(WhisperModel.TINY_HI, WhisperLanguage.AUTO))
        assertFalse(ModelCatalogue.listedFor(WhisperModel.TINY_HI, WhisperLanguage.ENGLISH))
        assertTrue(ModelCatalogue.listedFor(WhisperModel.TINY, WhisperLanguage.ENGLISH))
        ModelCatalogue.override(ModelCatalogue.Config(false, ""))
        assertFalse(ModelCatalogue.listedFor(WhisperModel.TINY_HI, WhisperLanguage.HINDI))
    }

    @Test
    fun entryMetadataIsPinned() {
        val m = WhisperModel.TINY_HI
        assertEquals("ggml-tiny-hi-q5_1.bin", m.fileName)
        assertEquals(32_152_690L, m.sizeBytes)
        assertEquals("ddd08df3d88366cf7659154ecf91a498771e7e981693ac1525b2e71a64fcde40", m.sha256)
        assertEquals(64, m.sha256.length)
        assertFalse(m.stock)
        assertTrue(WhisperModel.TINY.stock && WhisperModel.BASE.stock && WhisperModel.SMALL.stock)
        assertEquals(32, m.sizeMB)
    }

    @Test
    fun noMemoryWarningForTheCompactModelOnAnyPhone() {
        for (ram in listOf(1_800_000_000L, 2_700_000_000L, 8_000_000_000L)) {
            assertEquals(MemoryPolicy.ModelAdvice.RECOMMENDED, MemoryPolicy.modelAdvice(WhisperModel.TINY_HI, ram).advice)
        }
    }
}
