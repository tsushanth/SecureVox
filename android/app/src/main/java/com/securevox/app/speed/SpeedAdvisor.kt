package com.securevox.app.speed

import android.content.Context
import com.securevox.app.service.TranscriptionSpeedStore
import com.securevox.app.whisper.WhisperLanguage
import com.securevox.app.whisper.WhisperModel

/**
 * Answers "how fast is this phone for this model and language?" from what has been measured: a real finished run first,
 * else a probe (scaled from another model's probe when this model has none yet). Pure arithmetic lives in [SpeedPolicy].
 *
 * Note the probe is taken with retries off, the setting a Background job uses. An Instant job keeps retries on, which can
 * be slower on hard audio; that is what the pace monitor in the worker is for.
 */
object SpeedAdvisor {

    private fun threads() = ThreadPolicy.threads(Runtime.getRuntime().availableProcessors())

    fun probeRecord(context: Context, model: WhisperModel, language: WhisperLanguage): ProbeRecord? {
        NativeLoader.ensureLoaded(context)
        return SpeedProbeStore.get(context, SpeedProbe.keyFor(context, model, ProbeClip.idFor(language), threads()))
    }

    /** Projected real-time factor for [model] and [language] from a probe, or null when none exists. */
    fun probedRtf(context: Context, model: WhisperModel, language: WhisperLanguage): Double? {
        probeRecord(context, model, language)?.effectiveRtf?.let { return it }
        // Another model was probed on this phone: scale by the cost ratios, with the extra margin.
        for (other in WhisperModel.available) {
            if (other == model) continue
            val rtf = probeRecord(context, other, language)?.effectiveRtf ?: continue
            return SpeedPolicy.scaledRtf(rtf, other, model)
        }
        return null
    }

    /**
     * The mode a new note will run in: the user's choice, else the probe. With no result (never measured, or the result was lost)
     * Automatic keeps the app's old behaviour and a silent probe fills the gap; only a measurement can choose Background.
     */
    fun modeFor(context: Context, model: WhisperModel, language: WhisperLanguage): TranscriptionMode {
        val lowRam = SpeedProbe.isLowRamDevice(context)
        val rtf = probedRtf(context, model, language)
        val choice = SpeedPrefs.choice(context)
        return if (choice == ModeChoice.AUTO) SpeedPolicy.autoMode(rtf, lowRam) else SpeedPolicy.decide(rtf, lowRam, choice)
    }

    /** Whether live captions should start for a recording in [language] with the caption [model]. Reads storage: call off the main thread. */
    fun liveCaptionsAllowed(context: Context, model: WhisperModel, language: WhisperLanguage): Boolean =
        LiveCaptionPolicy.allowed(
            SpeedPrefs.choice(context), probedRtf(context, model, language), SpeedProbe.isLowRamDevice(context), ModelGate.isHeld
        )

    /** What to promise for a Background job of [audioMs]: a real finished run of this model if there is one, else the probe. */
    fun expectedRtf(context: Context, model: WhisperModel, language: WhisperLanguage): Double? =
        TranscriptionSpeedStore.get(context, model.fileName)?.toDouble() ?: probedRtf(context, model, language)?.let {
            SpeedPolicy.withRetryCost(
                it, language == WhisperLanguage.HINDI || language == WhisperLanguage.HINGLISH,
                SpeedPrefs.decodeFor(context, TranscriptionMode.BACKGROUND).retriesOff
            )
        }

    /** Whole minutes to show ("about N min") for a note of [audioMs], or null when nothing has been measured. */
    fun etaMinutes(context: Context, model: WhisperModel, language: WhisperLanguage, audioMs: Long): Int? {
        val rtf = expectedRtf(context, model, language) ?: return null
        return SpeedPolicy.etaMinutes(rtf, audioMs)
    }
}
