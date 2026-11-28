package com.securevox.app.speed

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.securevox.app.util.MemoryPolicy
import com.securevox.app.SecureVoxApp
import com.securevox.app.whisper.WhisperLanguage
import com.securevox.app.whisper.WhisperLib
import com.securevox.app.whisper.WhisperModel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why a probe did not run. None of these is an error: the app just keeps (or chooses) Background and retries later. */
enum class ProbeSkip { MODEL_MISSING, BUSY, TOO_HOT, LOW_MEMORY, BATTERY_SAVER, BACKGROUNDED, NO_CLIP, FAILED }

sealed interface ProbeOutcome {
    data class Done(val key: ProbeKey, val record: ProbeRecord, val fromCache: Boolean) : ProbeOutcome
    data class Skipped(val reason: ProbeSkip) : ProbeOutcome
}

/**
 * The device speed probe. Runs at first use of a model for a language (and on request in Settings), never at install and
 * never on the main thread. It transcribes one bundled clip of 5 s or less with the SAME engine, thread count and decoder
 * settings (retries off) a Background job uses, reads whisper's own encoder and decoder timers, and projects the cost of a
 * real 30 s chunk from them ([SpeedPolicy.projectedRtf]). The guard in front only avoids loading a model that cannot fit
 * or timing a hot phone; it never decides the mode.
 */
class SpeedProbe(context: Context) {
    private val app = context.applicationContext

    companion object {
        /** The decoder setting a background job runs with: the probe measures with the same one (it is part of the key). */
        fun retriesOffFor(context: Context): Boolean = SpeedPrefs.decodeFor(context, TranscriptionMode.BACKGROUND).retriesOff

        fun keyFor(context: Context, model: WhisperModel, clipId: String, threads: Int, retriesOff: Boolean = retriesOffFor(context)): ProbeKey {
            val app = context.applicationContext
            val soc = if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL.isNotBlank() && Build.SOC_MODEL != "unknown") Build.SOC_MODEL else Build.HARDWARE
            val variant = NativeLoader.variant ?: NativeVariant.BASELINE
            return ProbeKey(
                deviceModel = Build.MODEL, soc = soc, abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
                dotprod = variant == NativeVariant.DOTPROD,
                model = model.fileName, modelSha = model.sha256, clip = clipId, threads = threads,
                engine = NativeLoader.engineId(), retriesOff = retriesOff
            )
        }

        fun isLowRamDevice(context: Context): Boolean =
            (context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice
    }

    /**
     * Returns the cached result when it is still valid (and [force] is false), else measures. Safe to call from any
     * coroutine; the work runs on [Dispatchers.Default] / [Dispatchers.IO].
     */
    suspend fun run(model: WhisperModel, language: WhisperLanguage, force: Boolean = false): ProbeOutcome = withContext(Dispatchers.Default) {
        NativeLoader.ensureLoaded(app) // so the cache key knows which native build will run
        val clipId = ProbeClip.idFor(language)
        val threads = ThreadPolicy.threads(Runtime.getRuntime().availableProcessors())
        val key = keyFor(app, model, clipId, threads)
        val mem = MemoryPolicy.read(app)

        if (!force) {
            val cached = SpeedProbeStore.get(app, key)
            if (cached != null && ReprobePolicy.reason(cached, System.currentTimeMillis(), mem.availBytes) == ReprobePolicy.Reason.NONE &&
                (ReprobePolicy.isCleanMeasurement(cached) || cached.timedOut)
            ) return@withContext ProbeOutcome.Done(key, cached, fromCache = true)
        }

        val modelManager = SecureVoxApp.instance.modelManager
        if (!modelManager.isModelDownloaded(model)) return@withContext ProbeOutcome.Skipped(ProbeSkip.MODEL_MISSING)
        // One speech model in memory at a time on small phones: not while a job runs, and not twice at once.
        // Measured only while the app is on screen: the system gives a background process fewer and slower cores.
        if (!AppForeground.isForeground) return@withContext ProbeOutcome.Skipped(ProbeSkip.BACKGROUNDED)
        if (!ModelGate.tryLock(this@SpeedProbe)) return@withContext ProbeOutcome.Skipped(ProbeSkip.BUSY)
        try {
            val thermal = DeviceConditions.thermalStatus(app)
            val powerSave = (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode
            when (ProbeGuard.check(model, mem.availBytes, mem.thresholdBytes, mem.lowMemory, thermal, powerSave)) {
                ProbeGuard.Verdict.TOO_HOT -> return@withContext ProbeOutcome.Skipped(ProbeSkip.TOO_HOT)
                ProbeGuard.Verdict.BATTERY_SAVER -> return@withContext ProbeOutcome.Skipped(ProbeSkip.BATTERY_SAVER)
                ProbeGuard.Verdict.TOO_LITTLE_MEMORY -> return@withContext ProbeOutcome.Skipped(ProbeSkip.LOW_MEMORY)
                ProbeGuard.Verdict.OK -> Unit
            }
            val samples = try {
                app.assets.open(ProbeClip.assetFor(clipId)).use { ProbeClip.decodeWav(it.readBytes()) }
            } catch (e: Exception) { null } ?: return@withContext ProbeOutcome.Skipped(ProbeSkip.NO_CLIP)
            val clipMs = samples.size * 1000L / DecodeSettings.SAMPLE_RATE

            val lib = WhisperLib(app)
            try {
                if (!lib.initialize(modelManager.getModelPath(model))) return@withContext ProbeOutcome.Skipped(ProbeSkip.FAILED)
                val record = when (val m = measure(lib, samples, clipMs, ProbeClip.decoderLanguage(clipId), threads, mem.availBytes, thermal)) {
                    is Measured.Record -> m.record
                    Measured.Backgrounded -> return@withContext ProbeOutcome.Skipped(ProbeSkip.BACKGROUNDED) // not remembered
                    Measured.Failed -> return@withContext ProbeOutcome.Skipped(ProbeSkip.FAILED)
                }
                SpeedProbeStore.put(app, key, record)
                ProbeOutcome.Done(key, record, fromCache = false)
            } finally {
                lib.release()
            }
        } finally {
            ModelGate.unlock(this@SpeedProbe)
        }
    }

    private sealed interface Measured {
        data class Record(val record: ProbeRecord) : Measured
        /** The app left the screen during the pass: the reading is discarded, not stored. */
        data object Backgrounded : Measured
        data object Failed : Measured
    }

    private suspend fun measure(
        lib: WhisperLib, samples: FloatArray, clipMs: Long, decoderLanguage: String, threads: Int, availBytes: Long, thermal: Int
    ): Measured = coroutineScope {
        val t0 = SystemClock.elapsedRealtime()
        val leftScreen = java.util.concurrent.atomic.AtomicBoolean(false)
        // A watchdog stops a hopelessly slow phone instead of making the user wait (its answer is "Background"), and a pass the user
        // walked away from, which the system would have slowed down.
        val watchdog: Job = launch {
            while (true) {
                delay(250)
                if (!AppForeground.isForeground) { leftScreen.set(true); lib.requestAbort(); break }
                if (SystemClock.elapsedRealtime() - t0 >= SpeedPolicy.PROBE_TIMEOUT_MS) { lib.requestAbort(); break }
            }
        }
        try {
            lib.transcribe(samples, decoderLanguage, retriesOff = retriesOffFor(app), threads = threads)
        } catch (e: WhisperLib.AbortedException) {
            if (leftScreen.get()) return@coroutineScope Measured.Backgrounded
            val wall = SystemClock.elapsedRealtime() - t0
            return@coroutineScope Measured.Record(ProbeRecord(
                rtf = null, timedOut = true, rtfAtLeast = (wall.toDouble() / clipMs).coerceAtLeast(SpeedPolicy.INSTANT_MAX_RTF + 0.01),
                measuredAtMs = System.currentTimeMillis(), availBytesAtProbe = availBytes, thermalAtProbe = thermal,
                clipAudioMs = clipMs, processingMs = wall
            ))
        } finally {
            watchdog.cancel()
        }
        if (leftScreen.get() || !AppForeground.isForeground) return@coroutineScope Measured.Backgrounded
        val wall = SystemClock.elapsedRealtime() - t0
        val timings = lib.lastTimings() ?: return@coroutineScope Measured.Failed
        val decodeMs = (wall - timings.encodeMsPerWindow).coerceAtLeast(0.0)
        val measurement = ProbeMeasurement(clipMs, timings.encodeMsPerWindow, decodeMs, timings.tokens, wall)
        val rtf = SpeedPolicy.projectedRtf(measurement) ?: return@coroutineScope Measured.Failed
        Measured.Record(ProbeRecord(
            rtf = rtf, timedOut = false, rtfAtLeast = null, measuredAtMs = System.currentTimeMillis(),
            availBytesAtProbe = availBytes, thermalAtProbe = thermal, clipAudioMs = clipMs, processingMs = wall,
            encodeMsPerWindow = timings.encodeMsPerWindow, decodeMs = decodeMs, tokens = timings.tokens
        ))
    }
}
