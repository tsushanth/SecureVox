package com.securevox.app.whisper

/**
 * The language a transcription runs in: the user's saved choice (Auto-detect included), else the device / app language,
 * which is Auto-detect when the app cannot transcribe it. The first transcription and Re-transcribe both use this, so
 * Re-transcribe runs in the same language the first run did and never falls back to English on its own.
 */
object TranscriptionLanguage {
    fun code(saved: String?, deviceDefault: WhisperLanguage = WhisperLanguage.fromDeviceLocale()): String =
        saved?.let { WhisperLanguage.fromCode(it).code } ?: deviceDefault.code
}
