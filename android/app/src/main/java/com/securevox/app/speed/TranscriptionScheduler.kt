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
data class Scheduled(val mode: TranscriptionMode, val etaMinutes: Int?)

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

    /** Pause backoff: a job that paused itself (power saver) looks again after this long; WorkManager's own constraints wake it sooner for battery, charger and storage. */
    private const val RETRY_BACKOFF_MINUTES = 5L

    suspend fun enqueue(
        context: Context,
        recordingId: String,
        modelName: String,
        language: String,
        trigger: String = Trigger.AUTO.code
    ): Scheduled = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val db = SecureVoxDatabase.getInstance(app)
        val recording = db.recordingDao().getRecordingById(recordingId)
        val model = WhisperModel.fromFileName(modelName) ?: WhisperModel.TINY
        val lang = WhisperLanguage.fromCode(language)
        val mode = SpeedAdvisor.modeFor(app, model, lang)
        val workManager = WorkManager.getInstance(app)
        JobControl.clear(recordingId)

        val wav = recording?.let { WavReader.readWavInfo(it.audioFilePath) }
        if (recording == null || wav == null) {
            // Nothing to size a job from: hand it to the worker, which reports the problem the way it always has.
            workManager.enqueue(TranscriptionWorker.createWorkRequest(recordingId, modelName, language, trigger))
            return@withContext Scheduled(mode, null)
        }

        val decode = SpeedPrefs.decodeFor(app, mode)
        val audioMs = wav.totalMonoSamples * 1000L / DecodeSettings.SAMPLE_RATE
        val totalChunks = (((wav.totalMonoSamples + decode.chunkSamples - 1) / decode.chunkSamples).coerceAtLeast(1)).toInt()
        val file = File(recording.audioFilePath)
        val onlyWhileCharging = mode == TranscriptionMode.BACKGROUND && SpeedPrefs.onlyWhileCharging(app)
        val rtf = SpeedAdvisor.expectedRtf(app, model, lang)
        JobStore(app).upsert(
            TranscriptionJob(
                recordingId = recordingId, state = JobState.QUEUED.name, mode = mode.code, enqueuedAtMs = System.currentTimeMillis(),
                modelFile = model.fileName, language = language, chunkSamples = decode.chunkSamples, retriesOff = decode.retriesOff,
                audioSizeBytes = file.length(), audioModifiedMs = file.lastModified(), audioMs = audioMs, totalChunks = totalChunks,
                nextChunk = 0, nextSegmentIndex = 0, pause = null, onlyWhileCharging = onlyWhileCharging,
                expectedRtf = rtf ?: 0.0, activeMs = 0L, updatedAtMs = System.currentTimeMillis()
            )
        )

        if (mode == TranscriptionMode.BACKGROUND) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .setRequiresCharging(onlyWhileCharging)
                .build()
            val request = TranscriptionWorker.createWorkRequest(
                recordingId, modelName, language, trigger, mode, constraints, RETRY_BACKOFF_MINUTES
            )
            workManager.beginUniqueWork(QUEUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request).enqueue()
        } else {
            workManager.enqueue(TranscriptionWorker.createWorkRequest(recordingId, modelName, language, trigger, mode))
        }
        Scheduled(mode, if (mode == TranscriptionMode.BACKGROUND) rtf?.let { SpeedPolicy.etaMinutes(it, audioMs) } else null)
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
