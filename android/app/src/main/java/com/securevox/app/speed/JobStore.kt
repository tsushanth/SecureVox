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

/** Thrown when a worker finds that a newer request has replaced its job: it must stop without touching the row or the transcript. */
class SupersededException : RuntimeException("this transcription request was replaced by a newer one")

/** Pure rules for request generations (see [TranscriptionJob.generation]). */
object Generations {
    /** Marks an input that carries no generation (a request queued by an app version before this field existed). */
    const val NONE = -1L

    /** A generation higher than any before it, even if the clock went backwards or two requests land in the same millisecond. */
    fun next(previous: Long?, nowMs: Long): Long = maxOf(nowMs, (previous ?: 0L) + 1)

    /**
     * True when a worker started by request [requestGeneration] must stand down: the row is gone, or belongs to another request.
     * A request without a generation adopts the row it finds ([NONE]).
     */
    fun isSuperseded(rowGeneration: Long?, requestGeneration: Long): Boolean =
        rowGeneration == null || (requestGeneration != NONE && rowGeneration != requestGeneration)
}

/** The queue and checkpoint table (see [TranscriptionJob]). All writes are small; the chunk commit is one transaction. */
class JobStore(private val db: SecureVoxDatabase) {
    constructor(context: Context) : this(SecureVoxDatabase.getInstance(context.applicationContext))

    private val dao = db.transcriptionJobDao()
    private val segments = db.transcriptSegmentDao()

    suspend fun get(recordingId: String): TranscriptionJob? = dao.get(recordingId)

    /** Replaces any earlier job of the same recording (a newer request wins): its old checkpoint is gone. */
    suspend fun upsert(job: TranscriptionJob) = dao.upsert(job)

    suspend fun all(): List<TranscriptionJob> = dao.getAll()

    suspend fun anyRunning(): Boolean = dao.runningCount() > 0

    /** The user cancelled, or the recording is going away: removes the job whoever owns it. */
    suspend fun delete(recordingId: String) = dao.delete(recordingId)

    /** A worker is done with its own request. False when a newer request owns the row (nothing was deleted). */
    suspend fun finish(recordingId: String, generation: Long): Boolean = dao.deleteGeneration(recordingId, generation) > 0

    suspend fun setState(recordingId: String, generation: Long, state: JobState, pause: PauseReason? = null): Boolean =
        dao.setState(recordingId, generation, state.name, pause?.name, System.currentTimeMillis()) > 0

    suspend fun pause(recordingId: String, generation: Long, reason: PauseReason): Boolean =
        dao.pause(recordingId, generation, reason.name, System.currentTimeMillis()) > 0

    suspend fun setModeAndSettings(recordingId: String, generation: Long, mode: TranscriptionMode, retriesOff: Boolean, expectedRtf: Double) =
        dao.setModeAndSettings(recordingId, generation, mode.code, retriesOff, expectedRtf, System.currentTimeMillis())

    suspend fun setExpectedRtf(recordingId: String, generation: Long, rtf: Double) = dao.setExpectedRtf(recordingId, generation, rtf)

    /**
     * Saves one chunk and moves the checkpoint past it in a single transaction, so a kill at any instant leaves either
     * "chunk not saved, checkpoint before it" or "chunk saved, checkpoint after it", never a mix. The checkpoint update names the
     * worker's generation and runs first: if a newer request replaced the job it changes no row and the whole transaction is
     * abandoned with [SupersededException], so an old request can never save a chunk into a newer job. A recording deleted
     * meanwhile makes the insert fail on its foreign key; the caller handles that as before (RecordingGone).
     */
    suspend fun commitChunk(
        recordingId: String, generation: Long, newSegments: List<TranscriptSegment>, nextChunk: Int, nextSegmentIndex: Int, activeMs: Long
    ) {
        db.withTransaction {
            if (dao.checkpoint(recordingId, generation, nextChunk, nextSegmentIndex, activeMs, System.currentTimeMillis()) == 0) throw SupersededException()
            if (newSegments.isNotEmpty()) segments.insertSegments(newSegments)
        }
    }

    /** Starts over: drops the saved transcript and the checkpoint together (only for the worker's own generation). */
    suspend fun restartFromBeginning(recordingId: String, generation: Long) {
        db.withTransaction {
            if (dao.resetCheckpoint(recordingId, generation, System.currentTimeMillis()) == 0) throw SupersededException()
            segments.deleteSegmentsForRecording(recordingId)
        }
    }

    /** Continues from a checkpoint: drops rows beyond it (a crashed run may have saved some) and keeps the rest. */
    suspend fun trimToCheckpoint(recordingId: String, generation: Long, nextSegmentIndex: Int) {
        db.withTransaction {
            if (dao.get(recordingId)?.generation != generation) throw SupersededException()
            dao.deleteSegmentsFrom(recordingId, nextSegmentIndex)
        }
    }

    /** Called once at start-up (see SecureVoxApp): jobs a dead process left RUNNING become PAUSED. */
    suspend fun recoverAfterProcessDeath(processStartMs: Long): Int = dao.pauseOrphans(processStartMs)
}
