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

    @Query("UPDATE transcription_jobs SET state = :state, pause = :pause, updatedAtMs = :now WHERE recordingId = :recordingId")
    suspend fun setState(recordingId: String, state: String, pause: String?, now: Long)

    /** The checkpoint: call in the same transaction that saves the chunk's segments. */
    @Query("UPDATE transcription_jobs SET nextChunk = :nextChunk, nextSegmentIndex = :nextSegmentIndex, activeMs = :activeMs, updatedAtMs = :now WHERE recordingId = :recordingId")
    suspend fun checkpoint(recordingId: String, nextChunk: Int, nextSegmentIndex: Int, activeMs: Long, now: Long)

    /** Restarting from the beginning (inputs changed): clears the checkpoint. */
    @Query("UPDATE transcription_jobs SET nextChunk = 0, nextSegmentIndex = 0, activeMs = 0, updatedAtMs = :now WHERE recordingId = :recordingId")
    suspend fun resetCheckpoint(recordingId: String, now: Long)

    @Query("UPDATE transcription_jobs SET mode = :mode, retriesOff = :retriesOff, expectedRtf = :expectedRtf, updatedAtMs = :now WHERE recordingId = :recordingId")
    suspend fun setModeAndSettings(recordingId: String, mode: String, retriesOff: Boolean, expectedRtf: Double, now: Long)

    @Query("UPDATE transcription_jobs SET expectedRtf = :expectedRtf WHERE recordingId = :recordingId")
    suspend fun setExpectedRtf(recordingId: String, expectedRtf: Double)

    /** Drops transcript rows at or after [fromIndex]: anything a stopped run saved beyond its last checkpoint. */
    @Query("DELETE FROM transcript_segments WHERE recordingId = :recordingId AND segmentIndex >= :fromIndex")
    suspend fun deleteSegmentsFrom(recordingId: String, fromIndex: Int)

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
