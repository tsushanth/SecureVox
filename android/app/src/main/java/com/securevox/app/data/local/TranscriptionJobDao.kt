package com.securevox.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.securevox.app.data.model.TranscriptionJob
import kotlinx.coroutines.flow.Flow

@Dao
interface TranscriptionJobDao {

    /** Replaces any earlier job of the same recording: a new request (another model, a retry) starts from the beginning. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: TranscriptionJob)

    @Query("SELECT * FROM transcription_jobs WHERE recordingId = :recordingId")
    suspend fun get(recordingId: String): TranscriptionJob?

    @Query("SELECT * FROM transcription_jobs ORDER BY enqueuedAtMs ASC")
    suspend fun getAll(): List<TranscriptionJob>

    @Query("SELECT * FROM transcription_jobs ORDER BY enqueuedAtMs ASC")
    fun observeAll(): Flow<List<TranscriptionJob>>

    @Query("SELECT COUNT(*) FROM transcription_jobs WHERE state = 'RUNNING'")
    suspend fun runningCount(): Int

    // Every write a worker makes names its generation: 0 rows changed means a newer request replaced the job.

    @Query("UPDATE transcription_jobs SET state = :state, pause = :pause, updatedAtMs = :now WHERE recordingId = :recordingId AND generation = :generation")
    suspend fun setState(recordingId: String, generation: Long, state: String, pause: String?, now: Long): Int

    /** A pause that waited without progress: counts it, for the resume delay. */
    @Query("UPDATE transcription_jobs SET state = 'PAUSED', pause = :pause, pauseCount = pauseCount + 1, updatedAtMs = :now WHERE recordingId = :recordingId AND generation = :generation")
    suspend fun pause(recordingId: String, generation: Long, pause: String, now: Long): Int

    /** The checkpoint: call in the same transaction that saves the chunk's segments. Also clears the pause count (progress was made). */
    @Query("UPDATE transcription_jobs SET nextChunk = :nextChunk, nextSegmentIndex = :nextSegmentIndex, activeMs = :activeMs, pauseCount = 0, updatedAtMs = :now WHERE recordingId = :recordingId AND generation = :generation")
    suspend fun checkpoint(recordingId: String, generation: Long, nextChunk: Int, nextSegmentIndex: Int, activeMs: Long, now: Long): Int

    /** Restarting from the beginning (inputs changed): clears the checkpoint. */
    @Query("UPDATE transcription_jobs SET nextChunk = 0, nextSegmentIndex = 0, activeMs = 0, updatedAtMs = :now WHERE recordingId = :recordingId AND generation = :generation")
    suspend fun resetCheckpoint(recordingId: String, generation: Long, now: Long): Int

    @Query("UPDATE transcription_jobs SET mode = :mode, retriesOff = :retriesOff, expectedRtf = :expectedRtf, updatedAtMs = :now WHERE recordingId = :recordingId AND generation = :generation")
    suspend fun setModeAndSettings(recordingId: String, generation: Long, mode: String, retriesOff: Boolean, expectedRtf: Double, now: Long): Int

    @Query("UPDATE transcription_jobs SET expectedRtf = :expectedRtf WHERE recordingId = :recordingId AND generation = :generation")
    suspend fun setExpectedRtf(recordingId: String, generation: Long, expectedRtf: Double): Int

    /** Drops transcript rows at or after [fromIndex]: anything a stopped run saved beyond its last checkpoint. */
    @Query("DELETE FROM transcript_segments WHERE recordingId = :recordingId AND segmentIndex >= :fromIndex")
    suspend fun deleteSegmentsFrom(recordingId: String, fromIndex: Int)

    /** The job's own worker is done: removes the row only if it is still the worker's own generation. */
    @Query("DELETE FROM transcription_jobs WHERE recordingId = :recordingId AND generation = :generation")
    suspend fun deleteGeneration(recordingId: String, generation: Long): Int

    /** Removes the job whatever its generation (a cancel from the user, or the recording being deleted). */
    @Query("DELETE FROM transcription_jobs WHERE recordingId = :recordingId")
    suspend fun delete(recordingId: String)

    /**
     * Jobs left "RUNNING" by a process that is gone become paused, so the list does not claim work is happening. Only
     * rows last touched before this process started are changed: a worker that WorkManager already started in this
     * process has written a newer timestamp.
     */
    @Query("UPDATE transcription_jobs SET state = 'PAUSED', pause = 'SYSTEM_STOP' WHERE state = 'RUNNING' AND updatedAtMs < :processStartMs")
    suspend fun pauseOrphans(processStartMs: Long): Int
}
