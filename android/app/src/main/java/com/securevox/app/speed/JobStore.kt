package com.securevox.app.speed

import android.content.Context
import androidx.room.withTransaction
import com.securevox.app.data.local.SecureVoxDatabase
import com.securevox.app.data.model.TranscriptSegment
import com.securevox.app.data.model.TranscriptionJob

/** The pure [Job] view of a row. */
fun TranscriptionJob.toJob(): Job = Job(
    recordingId = recordingId,
    state = JobState.fromCode(state),
    mode = TranscriptionMode.fromCode(mode) ?: TranscriptionMode.INSTANT,
    enqueuedAtMs = enqueuedAtMs,
    config = JobConfig(modelFile, language, chunkSamples, retriesOff, audioSizeBytes, audioModifiedMs),
    totalChunks = totalChunks,
    nextChunk = nextChunk,
    nextSegmentIndex = nextSegmentIndex,
    pause = PauseReason.fromCode(pause)
)

/** The queue and checkpoint table (see [TranscriptionJob]). All writes are small; the chunk commit is one transaction. */
class JobStore(context: Context) {
    private val db = SecureVoxDatabase.getInstance(context.applicationContext)
    private val dao = db.transcriptionJobDao()
    private val segments = db.transcriptSegmentDao()

    suspend fun get(recordingId: String): TranscriptionJob? = dao.get(recordingId)

    suspend fun upsert(job: TranscriptionJob) = dao.upsert(job)

    suspend fun all(): List<TranscriptionJob> = dao.getAll()

    suspend fun anyRunning(): Boolean = dao.runningCount() > 0

    suspend fun delete(recordingId: String) = dao.delete(recordingId)

    suspend fun setState(recordingId: String, state: JobState, pause: PauseReason? = null) =
        dao.setState(recordingId, state.name, pause?.name, System.currentTimeMillis())

    suspend fun setModeAndSettings(recordingId: String, mode: TranscriptionMode, retriesOff: Boolean, expectedRtf: Double) =
        dao.setModeAndSettings(recordingId, mode.code, retriesOff, expectedRtf, System.currentTimeMillis())

    suspend fun setExpectedRtf(recordingId: String, rtf: Double) = dao.setExpectedRtf(recordingId, rtf)

    /**
     * Saves one chunk and moves the checkpoint past it in a single transaction, so a kill at any instant leaves either
     * "chunk not saved, checkpoint before it" or "chunk saved, checkpoint after it", never a mix. A recording deleted
     * meanwhile makes the insert fail on its foreign key; the caller handles that as before (RecordingGone).
     */
    suspend fun commitChunk(recordingId: String, newSegments: List<TranscriptSegment>, nextChunk: Int, nextSegmentIndex: Int, activeMs: Long) {
        db.withTransaction {
            if (newSegments.isNotEmpty()) segments.insertSegments(newSegments)
            dao.checkpoint(recordingId, nextChunk, nextSegmentIndex, activeMs, System.currentTimeMillis())
        }
    }

    /** Starts over: drops the saved transcript and the checkpoint together. */
    suspend fun restartFromBeginning(recordingId: String) {
        db.withTransaction {
            segments.deleteSegmentsForRecording(recordingId)
            dao.resetCheckpoint(recordingId, System.currentTimeMillis())
        }
    }

    /** Continues from a checkpoint: drops rows beyond it (a crashed run may have saved some) and keeps the rest. */
    suspend fun trimToCheckpoint(recordingId: String, nextSegmentIndex: Int) = dao.deleteSegmentsFrom(recordingId, nextSegmentIndex)

    /** Called once at start-up (see SecureVoxApp): jobs a dead process left RUNNING become PAUSED. */
    suspend fun recoverAfterProcessDeath(processStartMs: Long): Int = dao.pauseOrphans(processStartMs)
}
