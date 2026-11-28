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

    fun register(recordingId: String, lib: WhisperLib) { running[recordingId] = lib }
    fun unregister(recordingId: String) { running.remove(recordingId) }

    fun isCancelled(recordingId: String): Boolean = recordingId in cancelled
    fun clear(recordingId: String) { cancelled.remove(recordingId) }

    /**
     * Cancels the job of [recordingId]: removes its queue row, tells a running decoder to stop within a fraction of a
     * second, and marks the recording so the list shows a retry button. Safe when no job exists. Keeps the partial
     * transcript that was already saved.
     */
    suspend fun cancel(context: Context, recordingId: String) = withContext(Dispatchers.IO) {
        cancelled.add(recordingId)
        running[recordingId]?.requestAbort()
        val db = SecureVoxDatabase.getInstance(context.applicationContext)
        val hadJob = db.transcriptionJobDao().get(recordingId) != null
        db.transcriptionJobDao().delete(recordingId)
        val rec = db.recordingDao().getRecordingById(recordingId)
        if (rec != null && rec.transcriptionStatus != TranscriptionStatus.COMPLETED && hadJob) {
            db.recordingDao().updateTranscriptionStatus(recordingId, TranscriptionStatus.FAILED, rec.transcriptionProgress)
        }
        if (!hadJob) cancelled.remove(recordingId) // nothing was queued: do not leave a stale flag behind
    }
}
