package com.securevox.app.whisper

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The language a transcription is run in, for the first run and for Re-transcribe alike. Re-transcribe with Base or
 * Small used to turn a German recording into English: with no language chosen (or Auto-detect chosen) it fell back to
 * the recording's `language` field, which is never written and is always "en".
 */
class TranscriptionLanguageTest {
    @Test
    fun noChoiceUsesTheDeviceLanguageNotEnglish() {
        assertEquals("de", TranscriptionLanguage.code(saved = null, deviceDefault = WhisperLanguage.fromCode("de")))
    }

    @Test
    fun noChoiceOnAnUnsupportedDeviceLanguageAutoDetects() {
        assertEquals("auto", TranscriptionLanguage.code(saved = null, deviceDefault = WhisperLanguage.AUTO))
    }

    @Test
    fun autoDetectChosenStaysAutoDetect() {
        assertEquals("auto", TranscriptionLanguage.code(saved = "auto", deviceDefault = WhisperLanguage.ENGLISH))
    }

    @Test
    fun anExplicitChoiceIsKept() {
        assertEquals("ja", TranscriptionLanguage.code(saved = "ja", deviceDefault = WhisperLanguage.fromCode("de")))
        assertEquals("en", TranscriptionLanguage.code(saved = "en", deviceDefault = WhisperLanguage.fromCode("de")))
    }
}
