package com.securevox.app.whisper

import com.securevox.app.util.MemoryPolicy

/** What first-run setup should offer for a language. */
data class SetupOffer(
    /** The model the language benchmark says is the smallest that reaches the best quality tier. */
    val suggested: WhisperModel,
    /** True when [suggested] is bigger than the default Tiny, so Tiny is offered as the quick alternative. */
    val offersAlternative: Boolean,
    /** How Tiny does for this language; shown when Tiny is not GOOD. */
    val tinyTier: QualityTier,
    val suggestedTier: QualityTier
)

/**
 * First-run model choice. The data lives in [WhisperLanguage] (tools/lang-bench/results.md, FLEURS, Tiny/Base/Small):
 * Tiny is GOOD for English only; Base reaches GOOD for Spanish and Korean; most other languages need Small.
 */
object FirstRunModel {

    /** Anything at or above this is a download the user must be told the size of before it starts. */
    const val CONFIRM_OVER_BYTES = 100_000_000L

    /**
     * @param totalRamBytes the phone's total memory, or null when it is not known. The suggestion is never a model the
     * phone cannot run (see [preselectable]), so with no memory figure it is never the 488 MB Small.
     */
    fun offerFor(language: WhisperLanguage, totalRamBytes: Long? = null): SetupOffer {
        // The compact Hindi model replaces Small as the suggestion on low-RAM phones, when it is switched on (ModelCatalogue).
        val wanted = ModelCatalogue.recommended(language, totalRamBytes ?: Long.MAX_VALUE)
        val suggested = preselectable(wanted, totalRamBytes)
        return SetupOffer(
            suggested = suggested,
            offersAlternative = suggested != WhisperModel.TINY,
            tinyTier = language.tierFor(WhisperModel.TINY),
            suggestedTier = language.tierFor(suggested)
        )
    }

    /**
     * The model setup may preselect for a phone: [wanted] (the language benchmark's pick), stepped down to Base and then
     * Tiny while the phone's memory advice says it cannot run it (the same thresholds as the size warning, see
     * [MemoryPolicy.modelAdvice]). A bigger model is still on offer as an explicit choice, with its size warning.
     * With no memory figure the suggestion is never Small (Base instead), so a 488 MB download is never preselected blind.
     */
    fun preselectable(wanted: WhisperModel, totalRamBytes: Long?): WhisperModel = when (wanted) {
        WhisperModel.TINY, WhisperModel.TINY_HI -> wanted
        WhisperModel.BASE ->
            if (totalRamBytes != null && MemoryPolicy.modelAdvice(WhisperModel.BASE, totalRamBytes).advice == MemoryPolicy.ModelAdvice.NOT_RECOMMENDED) WhisperModel.TINY
            else WhisperModel.BASE
        WhisperModel.SMALL ->
            if (totalRamBytes == null || MemoryPolicy.modelAdvice(WhisperModel.SMALL, totalRamBytes).advice == MemoryPolicy.ModelAdvice.LIKELY_TO_FAIL)
                preselectable(WhisperModel.BASE, totalRamBytes)
            else WhisperModel.SMALL
    }

    /** A big model is never fetched without an explicit yes that states the size. */
    fun needsSizeConfirmation(model: WhisperModel): Boolean = model.sizeBytes >= CONFIRM_OVER_BYTES

    /** Whether to suggest Wi-Fi: only when the download is big and the connection is metered. */
    fun suggestWifi(model: WhisperModel, network: NetworkState): Boolean =
        network == NetworkState.METERED && model.sizeBytes >= CONFIRM_OVER_BYTES
}

/** Which model transcription should really use. */
object ModelSelection {

    /**
     * The saved choice if it is installed. Otherwise the installed model that is best for [language] (best tier,
     * then smaller file), so a phone that only has Small never fails with "model not downloaded". Null when no
     * model is installed at all.
     */
    fun effective(saved: WhisperModel?, installed: Set<WhisperModel>, language: WhisperLanguage): WhisperModel? {
        if (saved != null && saved in installed) return saved
        return installed.minWithOrNull(compareBy({ language.tierFor(it) }, { it.sizeBytes }))
    }
}

/** Whether the first-run setup screen should block the app. */
object SetupGate {
    /** The screen shows only until a model is installed or the user has chosen to continue without one. */
    fun needsSetup(anyModelInstalled: Boolean, skipped: Boolean): Boolean = !anyModelInstalled && !skipped

    /** Recording and in-app import need a model to transcribe with. */
    fun canTranscribe(anyModelInstalled: Boolean): Boolean = anyModelInstalled
}
