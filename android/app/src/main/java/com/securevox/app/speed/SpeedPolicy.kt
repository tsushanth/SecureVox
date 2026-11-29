package com.securevox.app.speed

import com.securevox.app.whisper.WhisperModel

/** How a note is transcribed: right away, or queued as a background job. */
enum class TranscriptionMode(val code: String) {
    /** Fast enough to follow along: runs straight away, as the app always has. */
    INSTANT("instant"),
    /** Too slow to watch: queued, one at a time, checkpointed after every chunk, with a notification. */
    BACKGROUND("background");

    companion object {
        fun fromCode(code: String?): TranscriptionMode? = entries.firstOrNull { it.code == code }
    }
}

/** What the user chose in Settings. [AUTO] follows the speed probe. */
enum class ModeChoice(val code: String) {
    AUTO("auto"), INSTANT("instant"), BACKGROUND("background");

    companion object {
        fun fromCode(code: String?): ModeChoice = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

/** Android's thermal status, reduced to what the policy needs (PowerManager.THERMAL_STATUS_*: 0 none ... 6 shutdown). */
object Thermal {
    const val NONE = 0
    const val LIGHT = 1
    const val MODERATE = 2
    const val SEVERE = 3

    /** At or above this a probe would measure a throttled phone, so it is not run (and is retried later). */
    const val PROBE_BLOCKED_FROM = MODERATE
}

/**
 * Pure decisions for the speed probe, the Instant / Background choice, the time estimate and the pace monitor.
 * Every threshold is a named constant so the tests pin it.
 *
 * What the numbers rest on (hindi-eval/lowend-performance.md, Pixel 9 Pro, four little cores): Hindi Tiny with
 * retries off ran at about 1.1x real time, English Tiny at about 0.4x. There is NO data from a real low-end phone
 * yet: the thresholds below are starting points to be tuned from probes on real handsets.
 */
object SpeedPolicy {

    /**
     * Instant only when a short clip decodes at no more than 0.7x real time. A probe is a burst on a cool
     * phone; a long note on a warm one runs slower, and 0.7 leaves about 40% headroom before it falls behind
     * real time. NOT validated on real low-end hardware.
     */
    const val INSTANT_MAX_RTF = 0.7

    /** Phones flagged as low-RAM (Android Go class) must clear a stricter bar: less memory also means more page-cache misses. */
    const val INSTANT_MAX_RTF_LOW_RAM = 0.5

    /** Shown time = measured time x this: a probe is a burst and a long run throttles and competes with other apps. */
    const val ETA_MARGIN = 1.3

    /** Extra margin when the speed was scaled from a different model than the one probed (the ratios are rough). */
    const val SCALED_ESTIMATE_MARGIN = 1.25

    /** An Instant job that falls behind real time for this many chunks in a row moves itself to Background. */
    const val SWITCH_CHUNKS = 2
    const val SWITCH_RTF = 1.0

    /** A chunk this much slower than the estimate, [UPDATE_CHUNKS] times in a row, makes the on-screen estimate follow reality. */
    const val ESTIMATE_TOLERANCE = 1.3
    const val UPDATE_CHUNKS = 2

    /** Chunks with less audio than this say nothing about speed (the last chunk is usually short). */
    const val MIN_CHUNK_AUDIO_MS = 8_000L

    /** The probe gives up after this long and records "too slow" (the decision is Background anyway). */
    const val PROBE_TIMEOUT_MS = 40_000L

    /** Probe clips are at most this long. */
    const val PROBE_MAX_CLIP_MS = 8_000L

    /** A saved probe is trusted this long unless the key changes; a re-test is only suggested after it. */
    const val REPROBE_AFTER_MS = 30L * 24 * 3600 * 1000

    /** The memory-drop re-test only fires if the last probe is older than this (so it cannot repeat on every launch). */
    const val MEMORY_REPROBE_MIN_AGE_MS = 24L * 3600 * 1000

    /** Re-test when available memory is now below this share of what it was at probe time. */
    const val MEMORY_DROP_SHARE = 0.5

    /**
     * Relative decode cost of the models, from the measured English ratios Tiny 0.40 : Base 0.79 : Small 2.89
     * (about 1 : 2 : 7). The compact Hindi model is a Whisper-tiny architecture, so it costs the same as Tiny.
     */
    fun costRatio(model: WhisperModel): Double = when (model) {
        WhisperModel.TINY -> 1.0
        WhisperModel.BASE -> 2.0
        WhisperModel.SMALL -> 7.0
        WhisperModel.TINY_HI -> 1.0
    }

    /** Whisper stops a 30 s window after about this many decoded tokens and starts the next window (n_text_ctx / 2 - 4). */
    const val WINDOW_TOKEN_LIMIT = 220

    /**
     * Real-time factor of a real chunk of [chunkMs] projected from a short clip. Whisper always encodes a whole 30 s window,
     * however short the audio, so timing a 4 s clip and dividing by 4 s would overstate the cost of a long note about
     * two- to three-fold. Instead the probe measures the two things a chunk is made of: the encoder (a fixed cost per
     * window) and the decoder (a cost that grows with the amount of speech), and this rebuilds a chunk from them:
     *   - decoder time of a chunk = the clip's decoder time per second of audio x the chunk length;
     *   - tokens in a chunk = the clip's tokens per second x the chunk length;
     *   - windows = tokens / [WINDOW_TOKEN_LIMIT] rounded up, plus one when the chunk is a full 30 s window, because
     *     whisper restarts the next window at the last complete segment (measured: 30 s English needed 2 windows, 30 s
     *     Hindi 3 where the formula gives 4, so it errs a little slow).
     * Check against the Pixel measurements (hindi-eval/lowend-performance.md, four little cores): encoder 4.3 s/window;
     * Hindi decoder 0.62 s per second of audio, 15 tokens/s gives 1.19 (measured 1.08 to 1.17); English decoder 0.12 s per
     * second of audio, 5.6 tokens/s gives 0.40 (measured 0.39 to 0.41). The decoder time of the clip is its wall time minus
     * one encoder run (a clip under 30 s is one window).
     */
    fun projectedRtf(m: ProbeMeasurement, chunkMs: Long = 30_000L): Double? {
        if (m.clipAudioMs <= 0 || m.encodeMsPerWindow <= 0.0 || m.decodeMs < 0.0 || m.tokens < 0) return null
        val scale = chunkMs.toDouble() / m.clipAudioMs
        val chunkTokens = m.tokens * scale
        val windows = Math.ceil(chunkTokens / WINDOW_TOKEN_LIMIT).coerceAtLeast(1.0) + if (chunkMs >= 25_000L) 1 else 0
        val chunkMsEstimate = windows * m.encodeMsPerWindow + m.decodeMs * scale
        return chunkMsEstimate / chunkMs
    }

    /** Real-time factor: processing time divided by audio time. Null when it cannot be computed. */
    fun rtf(processingMs: Long, audioMs: Long): Double? {
        if (processingMs <= 0L || audioMs <= 0L) return null
        return processingMs.toDouble() / audioMs
    }

    /**
     * The mode for Automatic when a result may or may not exist. No result at all (never measured, or the saved result was
     * lost: a new phone, cleared data, a changed native build) is NOT slowness: it keeps the app's long-standing behaviour
     * (Instant, which the pace monitor still protects) while a silent probe fills the gap. Only a real measurement, including
     * a timed-out one, can send a note to Background.
     */
    fun autoMode(measuredRtf: Double?, isLowRamDevice: Boolean): TranscriptionMode =
        if (measuredRtf == null) TranscriptionMode.INSTANT else decide(measuredRtf, isLowRamDevice, ModeChoice.AUTO)

    /**
     * Instant or Background for a probe result. [rtf] null (the probe could not run or was inconclusive) means
     * Background: when in doubt, do not promise real time. A user choice other than AUTO always wins.
     */
    fun decide(rtf: Double?, isLowRamDevice: Boolean, choice: ModeChoice = ModeChoice.AUTO): TranscriptionMode {
        when (choice) {
            ModeChoice.INSTANT -> return TranscriptionMode.INSTANT
            ModeChoice.BACKGROUND -> return TranscriptionMode.BACKGROUND
            ModeChoice.AUTO -> Unit
        }
        if (rtf == null) return TranscriptionMode.BACKGROUND
        val limit = if (isLowRamDevice) INSTANT_MAX_RTF_LOW_RAM else INSTANT_MAX_RTF
        return if (rtf <= limit) TranscriptionMode.INSTANT else TranscriptionMode.BACKGROUND
    }

    /** Speed of [target] estimated from a probe of [probed]: scaled by the cost ratio, with the extra margin when they differ. */
    fun scaledRtf(probedRtf: Double, probed: WhisperModel, target: WhisperModel): Double {
        if (probed == target) return probedRtf
        return probedRtf * costRatio(target) / costRatio(probed) * SCALED_ESTIMATE_MARGIN
    }

    /** Estimated wall time for [audioMs] of audio at [rtf], with [margin]. */
    fun etaMs(rtf: Double, audioMs: Long, margin: Double = ETA_MARGIN): Long =
        Math.round(rtf * audioMs * margin)

    /**
     * The probe clip is short and clean, so it almost never triggers the decoder's retries (temperature fallback); long Hindi notes do,
     * about twice per 30 s chunk on the compact Hindi model. Measured on a Mac with the same decoder (tools/lang-bench): total CPU time
     * with retries on is 2.3 times the time with them off for 8.7 minutes of Hindi. The Pixel report saw about 3.9 times on one 30 s clip.
     * Not measured on a phone. English showed no extra cost on clean audio (fallbacks 0 to 3 in 40 clips).
     */
    const val HINDI_RETRY_COST_FACTOR = 2.3

    /** A probe-based real-time factor, raised for what retries cost Hindi on long notes. A real finished run needs no such correction. */
    fun withRetryCost(probedRtf: Double, isHindiFamily: Boolean, retriesOff: Boolean): Double =
        if (isHindiFamily && !retriesOff) probedRtf * HINDI_RETRY_COST_FACTOR else probedRtf

    /** Whole minutes, rounded up, at least 1. Seconds are rounded first so float noise does not read as an extra minute. */
    fun etaMinutes(rtf: Double, audioMs: Long, margin: Double = ETA_MARGIN): Int =
        Math.ceil(Math.round(etaMs(rtf, audioMs, margin) / 1000.0) / 60.0).toInt().coerceAtLeast(1)
}

/** The cheap guard that runs BEFORE a model is loaded for the probe. It never decides the mode; it only avoids loading a model that cannot fit. */
object ProbeGuard {

    enum class Verdict { OK, TOO_LITTLE_MEMORY, TOO_HOT, BATTERY_SAVER }

    /**
     * Memory a model needs while running inside the app (native peak plus JVM, JNI copy and UI). Tiny and Base are
     * the figures MemoryPolicy already uses; the native peaks measured on the Pixel were Tiny-hi q5_1 196 MB,
     * Base q5_1 286 MB, Small q5_1 484 MB (f16 files, which the app ships, are larger).
     */
    fun peakBytes(model: WhisperModel): Long = when (model) {
        WhisperModel.TINY -> 300_000_000L
        WhisperModel.BASE -> 600_000_000L
        WhisperModel.SMALL -> 1_300_000_000L
        WhisperModel.TINY_HI -> 300_000_000L
    }

    /** Free memory (above the point where Android starts killing background apps) wanted, as a multiple of the peak. */
    const val SAFETY = 1.5

    fun check(
        model: WhisperModel,
        availBytes: Long,
        thresholdBytes: Long,
        lowMemoryNow: Boolean,
        thermalStatus: Int,
        /** Battery saver lowers the CPU limits on many phones: a probe taken under it would be cached as the phone's normal speed. */
        powerSave: Boolean = false
    ): Verdict {
        if (thermalStatus >= Thermal.PROBE_BLOCKED_FROM) return Verdict.TOO_HOT
        if (powerSave) return Verdict.BATTERY_SAVER
        val free = availBytes - thresholdBytes
        if (lowMemoryNow || free < (peakBytes(model) * SAFETY).toLong()) return Verdict.TOO_LITTLE_MEMORY
        return Verdict.OK
    }
}

/** Raw numbers from one probe pass: the clip, the native timers, the token count. */
data class ProbeMeasurement(
    val clipAudioMs: Long,
    /** Average time of one encoder run (one 30 s window), from whisper's own timers. */
    val encodeMsPerWindow: Double,
    /** Decoder time of the clip: its wall time minus one encoder run. */
    val decodeMs: Double,
    /** Tokens in the clip's result (segments' tokens, including timestamp tokens). */
    val tokens: Int,
    /** Wall time of the whole pass (model load excluded). */
    val wallMs: Long
)

/** When the recordings-screen card that explains the choice is shown. Pure. */
object ChoiceCardPolicy {
    /**
     * The card tells the user what Automatic chose, so it is only shown while the setting IS Automatic: a user who picked
     * either option in Settings made the choice already and must not be told "we chose" something else. Even then it stays
     * hidden on a phone whose speed test says it keeps up (nothing to decide); with no result yet it shows the checking or
     * skipped text.
     */
    fun visible(choice: ModeChoice, hasResult: Boolean, testRunning: Boolean, recommended: TranscriptionMode): Boolean =
        choice == ModeChoice.AUTO && !(hasResult && !testRunning && recommended == TranscriptionMode.INSTANT)
}

/** Whether live captions are worth starting for a recording. Pure; the app supplies what it knows. */
object LiveCaptionPolicy {
    /**
     * Captions re-run the model every couple of seconds, so they only make sense on a phone that keeps up with real time, and not
     * next to a running note's model.
     *  - a speech model is already loaded by a note or the probe: no
     *  - the user chose "Runs in the background" (because the phone is slow): no. This was inverted before: only Automatic was gated.
     *  - the user chose "Fast on this phone": yes, their call
     *  - Automatic: the measurement decides; with no measurement (lost result, first run) captions stay on, as they always were
     */
    fun allowed(choice: ModeChoice, measuredRtf: Double?, isLowRamDevice: Boolean, modelHeld: Boolean): Boolean = when {
        modelHeld -> false
        choice == ModeChoice.BACKGROUND -> false
        choice == ModeChoice.INSTANT -> true
        else -> SpeedPolicy.autoMode(measuredRtf, isLowRamDevice) == TranscriptionMode.INSTANT
    }
}

/** What a probe saw, stored per [ProbeKey]. */
data class ProbeRecord(
    /** Projected real-time factor of a 30 s chunk ([SpeedPolicy.projectedRtf]). Null when the probe timed out (then [timedOut] is true and [rtfAtLeast] holds the lower bound). */
    val rtf: Double?,
    val timedOut: Boolean,
    val rtfAtLeast: Double?,
    val measuredAtMs: Long,
    val availBytesAtProbe: Long,
    val thermalAtProbe: Int,
    val clipAudioMs: Long,
    val processingMs: Long,
    val encodeMsPerWindow: Double = 0.0,
    val decodeMs: Double = 0.0,
    val tokens: Int = 0
) {
    /** The number to decide on: the measurement, else the lower bound from a timeout. */
    val effectiveRtf: Double? get() = rtf ?: rtfAtLeast
}

/**
 * Key a probe result is cached under: it changes when anything that changes speed changes.
 * [deviceModel] and [soc] identify the phone, [abi] and [dotprod] the native build that runs, [model] and [modelSha]
 * the weights, [clip] the clip language, [threads] the thread count, [engine] the native variant and whisper.cpp version,
 * [retriesOff] the decoder setting measured. The app version is deliberately NOT part of the key: an app update must not
 * orphan every saved result (the probe measures the phone and the native build, and the key already holds the native build).
 */
data class ProbeKey(
    val deviceModel: String,
    val soc: String,
    val abi: String,
    val dotprod: Boolean,
    val model: String,
    val modelSha: String,
    val clip: String,
    val threads: Int,
    val engine: String,
    val retriesOff: Boolean
) {
    /** Stable string form used as the storage key (no characters that need escaping in a preferences key). */
    fun id(): String = listOf(
        deviceModel, soc, abi, if (dotprod) "dp1" else "dp0", model, modelSha.take(8), clip,
        "t$threads", engine, if (retriesOff) "nr" else "r"
    ).joinToString("|") { it.replace('|', '_').replace(Regex("\\s+"), "_") }
}

/** When a saved probe should be run again (the key already guards model, engine, app, device and threads). */
object ReprobePolicy {

    enum class Reason { NONE, NEVER_RUN, EXPIRED, MEMORY_DROP }

    fun reason(record: ProbeRecord?, nowMs: Long, availBytesNow: Long): Reason {
        if (record == null) return Reason.NEVER_RUN
        val age = nowMs - record.measuredAtMs
        if (age >= SpeedPolicy.REPROBE_AFTER_MS) return Reason.EXPIRED
        if (age >= SpeedPolicy.MEMORY_REPROBE_MIN_AGE_MS && record.availBytesAtProbe > 0 &&
            availBytesNow < record.availBytesAtProbe * SpeedPolicy.MEMORY_DROP_SHARE
        ) return Reason.MEMORY_DROP
        return Reason.NONE
    }

    /**
     * A probe taken while the phone was already hot or short of memory is not a clean measurement: it is kept (it still
     * decides Background) but a fresh probe is allowed as soon as conditions are normal.
     */
    fun isCleanMeasurement(record: ProbeRecord): Boolean = record.thermalAtProbe < Thermal.PROBE_BLOCKED_FROM && !record.timedOut
}

/** What the pace monitor wants done after a chunk. */
sealed interface PaceEvent {
    data object None : PaceEvent
    /** The estimate was off by more than the tolerance twice in a row: show this real-time factor from now on. */
    data class UpdateEstimate(val rtf: Double) : PaceEvent
    /** An Instant job fell behind real time twice in a row: continue as a Background job and tell the user. */
    data object SwitchToBackground : PaceEvent
}

/**
 * Times each chunk of a real job. Pure: feed it (audio ms, wall ms) per chunk. Not thread-safe (one job, one thread).
 */
class PaceMonitor(
    private val mode: TranscriptionMode,
    /** The real-time factor the user was told, or null when nothing was promised. */
    private var expectedRtf: Double?
) {
    private val recent = ArrayDeque<Double>()

    /** Latest real-time factor to show estimates with, or the expected one before any chunk has run. */
    var currentRtf: Double? = expectedRtf
        private set

    fun onChunk(audioMs: Long, wallMs: Long): PaceEvent {
        if (audioMs < SpeedPolicy.MIN_CHUNK_AUDIO_MS) return PaceEvent.None
        val ratio = SpeedPolicy.rtf(wallMs, audioMs) ?: return PaceEvent.None
        recent.addLast(ratio)
        while (recent.size > SpeedPolicy.SWITCH_CHUNKS.coerceAtLeast(SpeedPolicy.UPDATE_CHUNKS)) recent.removeFirst()

        if (mode == TranscriptionMode.INSTANT && recent.size >= SpeedPolicy.SWITCH_CHUNKS &&
            recent.takeLast(SpeedPolicy.SWITCH_CHUNKS).all { it > SpeedPolicy.SWITCH_RTF }
        ) {
            return PaceEvent.SwitchToBackground
        }

        val expected = expectedRtf
        if (expected != null && recent.size >= SpeedPolicy.UPDATE_CHUNKS &&
            recent.takeLast(SpeedPolicy.UPDATE_CHUNKS).all { it > expected * SpeedPolicy.ESTIMATE_TOLERANCE }
        ) {
            val observed = recent.takeLast(SpeedPolicy.UPDATE_CHUNKS).average()
            expectedRtf = observed
            currentRtf = observed
            recent.clear()
            return PaceEvent.UpdateEstimate(observed)
        }
        if (expected == null) currentRtf = recent.average()
        return PaceEvent.None
    }
}

/** How many decoder threads a job and the speed probe use. One place, so a probe measures what a real job will run. */
object ThreadPolicy {
    const val MAX_THREADS = 4

    /**
     * The same rule the native code always used: all cores, at most four. hindi-eval/lowend-performance.md section 4.6
     * suggests counting only the fast cores on big.LITTLE chips; that was not testable without such a phone, so it is
     * left as a documented follow-up rather than changed blind.
     */
    fun threads(cores: Int): Int = cores.coerceIn(1, MAX_THREADS)
}

/** Decoder and chunk settings for a batch job, from Settings. Defaults are the speed-first ones. */
data class DecodeSettings(
    /**
     * True: no retry at a higher temperature. Saves CPU time (retries cost Hindi 2.3x for the compact model and 1.6x for base, see
     * [SpeedPolicy.HINDI_RETRY_COST_FACTOR]) but is measured less accurate on long audio: Hindi tiny 18.2 WER points worse, base 7.3,
     * English unchanged (tools/lang-bench/background-decoding-results.md).
     */
    val retriesOff: Boolean,
    /**
     * 15 s chunks instead of 30 s. Off by default: measured 7 to 12 WER points worse for English on stitched audio; Hindi is not
     * distinguishable (wide intervals). The speed gain (about 20% for Hindi on one phone's little cores) comes from a single device
     * test, not from the accuracy measurements.
     */
    val shortChunks: Boolean
) {
    val chunkSamples: Int get() = (if (shortChunks) SHORT_CHUNK_SECONDS else DEFAULT_CHUNK_SECONDS) * SAMPLE_RATE

    companion object {
        const val SAMPLE_RATE = 16_000
        const val DEFAULT_CHUNK_SECONDS = 30
        const val SHORT_CHUNK_SECONDS = 15

        /**
         * Background jobs: retries ON (measured: switching them off costs Hindi accuracy on long audio), 30 s chunks (15 s chunks cost
         * 7 to 12 WER points in English on stitched audio). Both are Settings switches.
         */
        val BACKGROUND_DEFAULT = DecodeSettings(retriesOff = false, shortChunks = false)

        /** Instant jobs keep what the app always did: retries on, 30 s chunks. */
        val INSTANT = DecodeSettings(retriesOff = false, shortChunks = false)
    }
}
