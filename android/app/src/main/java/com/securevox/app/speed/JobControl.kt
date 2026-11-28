package com.securevox.app.speed

import android.content.Context
import com.securevox.app.data.local.SecureVoxDatabase
import com.securevox.app.data.model.TranscriptionStatus
import com.securevox.app.whisper.WhisperLib
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Cancel handling for transcription jobs, shared by the notification's Cancel button, the delete buttons and the worker.
 *
 * Why not just cancel the WorkManager work: background jobs are chained in one unique queue, and cancelling a link of a
 * chain also cancels everything queued behind it. So a cancel here only marks the job and stops the native decoder; the
 * worker for it then ends normally ("success") and the queue moves on.
 */
object JobControl {
    private val cancelled: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val running = ConcurrentHashMap<String, WhisperLib>()

    // A cancel belongs to ONE request (its generation): a retry queued right after a cancel is a new generation and is never
    // caught by the old cancel while the old worker is still winding down.
    private fun key(recordingId: String, generation: Long) = "$recordingId#$generation"

    fun register(recordingId: String, lib: WhisperLib) { running[recordingId] = lib }
    fun unregister(recordingId: String, lib: WhisperLib) { running.remove(recordingId, lib) }

    fun isCancelled(recordingId: String, generation: Long): Boolean = key(recordingId, generation) in cancelled
    fun clear(recordingId: String, generation: Long) { cancelled.remove(key(recordingId, generation)) }

    /** Stops whatever a running worker is decoding for this recording (a newer request replaced it). Touches no row. */
    fun abortRunning(recordingId: String) { running[recordingId]?.requestAbort() }

    /**
     * Cancels the job of [recordingId]: removes its queue row, tells a running decoder to stop within a fraction of a
     * second, and marks the recording so the list shows a retry button. Safe when no job exists. Keeps the partial
     * transcript that was already saved.
     */
    suspend fun cancel(context: Context, recordingId: String) = withContext(Dispatchers.IO) {
        val db = SecureVoxDatabase.getInstance(context.applicationContext)
        val job = db.transcriptionJobDao().get(recordingId)
        if (job != null) cancelled.add(key(recordingId, job.generation))
        running[recordingId]?.requestAbort()
        db.transcriptionJobDao().delete(recordingId)
        val rec = db.recordingDao().getRecordingById(recordingId)
        if (rec != null && rec.transcriptionStatus != TranscriptionStatus.COMPLETED && job != null) {
            db.recordingDao().updateTranscriptionStatus(recordingId, TranscriptionStatus.FAILED, rec.transcriptionProgress)
        }
    }
}
