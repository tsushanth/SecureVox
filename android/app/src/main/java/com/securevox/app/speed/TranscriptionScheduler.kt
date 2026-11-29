package com.securevox.app.speed

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.securevox.app.data.local.SecureVoxDatabase
import com.securevox.app.data.model.TranscriptionJob
import com.securevox.app.service.TranscriptionWorker
import com.securevox.app.service.WavReader
import com.securevox.app.util.funnel.Trigger
import com.securevox.app.whisper.WhisperLanguage
import com.securevox.app.whisper.WhisperModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** What [TranscriptionScheduler.enqueue] decided, for the screen to tell the user. */
data class Scheduled(
    val mode: TranscriptionMode,
    /** Whole minutes to promise, only when the note starts right away ([start] is IMMEDIATE); null otherwise. */
    val etaMinutes: Int?,
    val start: StartExpectation = StartExpectation.IMMEDIATE
)

/**
 * The one place a transcription is queued. Instant jobs go straight to WorkManager as they always did. Background jobs are
 * recorded in the jobs table and appended to ONE unique work chain, so only one runs at a time, in order, and each carries
 * the constraints the user asked for (battery not low, storage not low, and "only while charging" when switched on).
 *
 * The long-running (foreground service) form is used rather than expedited work on purpose: expedited work is for short
 * tasks and cannot carry battery or charging constraints (developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work).
 */
object TranscriptionScheduler {
    const val QUEUE_NAME = "securevox-background-queue"

    /** Base of WorkManager's own exponential retry, used only when the system stops a run; pauses use [PauseBackoff]. */
    private const val RETRY_BACKOFF_MINUTES = 1L

    /** Instant requests are unique per recording, so a newer one replaces an older one that has not finished. */
    fun instantName(recordingId: String) = "securevox-transcribe-$recordingId"

    suspend fun enqueue(
        context: Context,
        recordingId: String,
        modelName: String,
        language: String,
        trigger: String = Trigger.AUTO.code
    ): Scheduled = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        // The mode below comes from the one captions switch: make sure an earlier install's settings have been folded into it.
        LiveCaptionsSetting.ensureMigrated(app)
        val db = SecureVoxDatabase.getInstance(app)
        val recording = db.recordingDao().getRecordingById(recordingId)
        val model = WhisperModel.fromFileName(modelName) ?: WhisperModel.TINY
        val lang = WhisperLanguage.fromCode(language)
        val mode = SpeedAdvisor.modeFor(app, model, lang)
        val workManager = WorkManager.getInstance(app)
        val jobs = JobStore(app)

        val wav = recording?.let { WavReader.readWavInfo(it.audioFilePath) }
        if (recording == null || wav == null) {
            // Nothing to size a job from: hand it to the worker, which reports the problem the way it always has.
            workManager.enqueueUniqueWork(instantName(recordingId), ExistingWorkPolicy.REPLACE, TranscriptionWorker.createWorkRequest(recordingId, modelName, language, trigger))
            return@withContext Scheduled(mode, null)
        }

        val decode = SpeedPrefs.decodeFor(app, mode)
        val audioMs = wav.totalMonoSamples * 1000L / DecodeSettings.SAMPLE_RATE
        val totalChunks = (((wav.totalMonoSamples + decode.chunkSamples - 1) / decode.chunkSamples).coerceAtLeast(1)).toInt()
        val file = File(recording.audioFilePath)
        val onlyWhileCharging = mode == TranscriptionMode.BACKGROUND && SpeedPrefs.onlyWhileCharging(app)
        val rtf = SpeedAdvisor.expectedRtf(app, model, lang)
        // A request for a recording that already has one REPLACES it: the newer request gets a higher generation, the older
        // worker is told to stop decoding, and from this moment every write of the older worker is refused (conditional on its
        // own generation), so it can neither save into, pause nor delete the new job, and the new request is never dropped.
        val previous = jobs.get(recordingId)
        val queuedBehind = jobs.all().any { it.recordingId != recordingId }
        val generation = Generations.next(previous?.generation, System.currentTimeMillis())
        JobControl.abortRunning(recordingId)
        jobs.upsert(
            TranscriptionJob(
                recordingId = recordingId, state = JobState.QUEUED.name, mode = mode.code, enqueuedAtMs = System.currentTimeMillis(),
                modelFile = model.fileName, language = language, chunkSamples = decode.chunkSamples, retriesOff = decode.retriesOff,
                audioSizeBytes = file.length(), audioModifiedMs = file.lastModified(), audioMs = audioMs, totalChunks = totalChunks,
                nextChunk = 0, nextSegmentIndex = 0, pause = null, onlyWhileCharging = onlyWhileCharging,
                expectedRtf = rtf ?: 0.0, activeMs = 0L, generation = generation, pauseCount = 0, updatedAtMs = System.currentTimeMillis()
            )
        )

        if (mode == TranscriptionMode.BACKGROUND) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .setRequiresCharging(onlyWhileCharging)
                .build()
            val request = TranscriptionWorker.createWorkRequest(
                recordingId, modelName, language, trigger, mode, constraints, RETRY_BACKOFF_MINUTES, generation
            )
            // An older Instant request for this recording (unique by recording) is withdrawn; an older Background request
            // stays in the chain and stands down by itself when it starts (its generation no longer matches the row).
            workManager.cancelUniqueWork(instantName(recordingId))
            workManager.beginUniqueWork(QUEUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request).enqueue()
        } else {
            workManager.enqueueUniqueWork(
                instantName(recordingId), ExistingWorkPolicy.REPLACE,
                TranscriptionWorker.createWorkRequest(recordingId, modelName, language, trigger, mode, generation = generation)
            )
        }
        val start = StartExpectations.of(mode, DeviceConditions.read(app, onlyWhileCharging), queuedBehind)
        // The estimate assumes one continuous run. It is promised only for a note that starts now (from this screen); a deferred
        // start gets the reason, because it begins in the background and may run in slices.
        Scheduled(
            mode,
            if (mode == TranscriptionMode.BACKGROUND && start == StartExpectation.IMMEDIATE) rtf?.let { SpeedPolicy.etaMinutes(it, audioMs) } else null,
            start
        )
    }

    /**
     * Puts a paused background job back in the queue to be tried again after [PauseBackoff] (grows to a cap, resets with progress),
     * with the same generation, settings and constraints. WorkManager's constraints wake it sooner for charger, battery and storage.
     */
    fun reschedulePaused(context: Context, row: TranscriptionJob, trigger: String) {
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .setRequiresCharging(row.onlyWhileCharging)
            .build()
        val request = TranscriptionWorker.createWorkRequest(
            row.recordingId, row.modelFile, row.language, trigger, TranscriptionMode.BACKGROUND, constraints, RETRY_BACKOFF_MINUTES,
            row.generation, initialDelayMs = PauseBackoff.delayMs(row.pauseCount)
        )
        WorkManager.getInstance(context.applicationContext).beginUniqueWork(QUEUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request).enqueue()
    }

    /**
     * Stops transcription work for a recording that is being deleted. Background jobs are cancelled softly (see
     * [JobControl]) so the rest of the queue is untouched; anything else is cancelled by tag as before.
     */
    suspend fun cancelForRecording(context: Context, recordingId: String) {
        val app = context.applicationContext
        val queued = JobStore(app).get(recordingId)?.mode == TranscriptionMode.BACKGROUND.code
        JobControl.cancel(app, recordingId)
        // Cancelling a link of the background chain would cancel everything queued behind it: those stop softly instead.
        if (!queued) WorkManager.getInstance(app).cancelAllWorkByTag("${TranscriptionWorker.TAG_RECORDING_PREFIX}$recordingId")
    }
}
