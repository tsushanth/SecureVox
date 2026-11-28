package com.securevox.app.whisper

import com.securevox.app.BuildConfig

/**
 * Models that are in the catalogue but not part of the stock three. Each entry is data (file, size, digest, host URL,
 * licence text) plus an on/off switch that comes from build configuration, so switching the compact Hindi model on later
 * is a configuration change, not a code change:
 *
 *     ./gradlew ... -PcompactHindiEnabled=true -PcompactHindiUrl=https://models.example.org/ggml-tiny-hi-q5_1.bin
 *
 * (or the same two keys in ~/.gradle/gradle.properties). With the defaults (off, no URL) the entry is invisible: it is
 * not listed, not downloaded, not recommended and its licence text is not shown. The model file itself is never in the
 * repository or the APK; it is downloaded like any other model, from the configured URL, and checked against the
 * pinned size and SHA-256 before it is used.
 */
object ModelCatalogue {

    /** Build-time switches. A class (not constants) so tests can supply their own. */
    data class Config(val compactHindiEnabled: Boolean, val compactHindiUrl: String) {
        /** On only when asked for AND a secure URL is configured: an enabled entry with no host would fail every download. */
        val compactHindiActive: Boolean get() = compactHindiEnabled && compactHindiUrl.startsWith("https://") && compactHindiUrl.length > "https://".length
    }

    private val buildConfig = Config(BuildConfig.COMPACT_HINDI_ENABLED, BuildConfig.COMPACT_HINDI_URL)

    /** The active configuration. Tests replace it with [override] and restore it with [reset]. */
    @Volatile
    var config: Config = buildConfig
        private set

    fun override(c: Config) { config = c }
    fun reset() { config = buildConfig }

    private const val STOCK_BASE_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main"

    fun isEnabled(model: WhisperModel): Boolean = when (model) {
        WhisperModel.TINY_HI -> config.compactHindiActive
        else -> true
    }

    /** Where [model] is downloaded from. Stock models come from the same host as always. */
    fun downloadUrl(model: WhisperModel): String = when (model) {
        WhisperModel.TINY_HI -> config.compactHindiUrl
        else -> "$STOCK_BASE_URL/${model.fileName}"
    }

    /**
     * Quality tier of the compact Hindi model for Hindi. A PLACEHOLDER: the accuracy agent's report (hindi-eval/REPORT.md)
     * was not finished when this was written. The upstream model card gives FLEURS Hindi WER 10.1% (Whisper-normalised) /
     * 18.9% (Indic-normalised), which would be GOOD / FAIR; FAIR is the cautious choice until it is measured with this
     * app's decoder settings. Change this one line from the report.
     */
    val HINDI_COMPACT_TIER: QualityTier = QualityTier.FAIR

    /** Phones with less RAM than this are offered the compact model first (Small's measured peak is about 1.3 GB). */
    const val LOW_RAM_BELOW_BYTES = MemoryPolicyLimits.SMALL_RISKY_TOTAL_BYTES

    /**
     * The compact model to offer for [language] on a phone with [totalRamBytes], or null. Only for Devanagari Hindi, only
     * on low-RAM phones, and only when the entry is switched on.
     */
    fun compactOfferFor(language: WhisperLanguage, totalRamBytes: Long): WhisperModel? =
        if (isEnabled(WhisperModel.TINY_HI) && language == WhisperLanguage.HINDI && totalRamBytes < LOW_RAM_BELOW_BYTES) WhisperModel.TINY_HI
        else null

    /** The model setup should suggest: the compact one where it applies, else the language benchmark's pick. */
    fun recommended(language: WhisperLanguage, totalRamBytes: Long): WhisperModel =
        compactOfferFor(language, totalRamBytes) ?: language.recommendedModel

    /** Whether a model belongs in the picker for [language]: the Hindi-only model is not listed for other languages. */
    fun listedFor(model: WhisperModel, language: WhisperLanguage): Boolean =
        isEnabled(model) && (model != WhisperModel.TINY_HI || language == WhisperLanguage.HINDI || language == WhisperLanguage.AUTO)

    /**
     * Licence text for the Licences screen: shown only when the entry is switched on. CC BY 4.0 needs the creator, the
     * licence, a link to it, and a note that the model was changed.
     */
    fun attributionBlocks(): String = if (!isEnabled(WhisperModel.TINY_HI)) "" else """

=== Hindi compact speech model ===

"Whisper Tiny Hindi" (collabora/whisper-tiny-hindi) by Collabora Ltd. is licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/). It is a fine-tune of OpenAI Whisper tiny (MIT licence). Changes made: converted to the ggml format and quantised to 5-bit (q5_1) for use on the phone. Source: https://huggingface.co/collabora/whisper-tiny-hindi. The licence of the original Whisper model is included above.
"""
}

/** The one number [ModelCatalogue] shares with MemoryPolicy, kept here so the catalogue has no dependency on Android classes. */
internal object MemoryPolicyLimits {
    const val SMALL_RISKY_TOTAL_BYTES = 3_000_000_000L
}
