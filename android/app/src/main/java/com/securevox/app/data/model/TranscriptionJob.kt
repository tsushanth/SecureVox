package com.securevox.app.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One unfinished transcription: the queue entry AND its checkpoint, in one row. A row exists only while the job is
 * unfinished (queued, running or paused); it is deleted when the job is done or cancelled, and the recording's own
 * status carries the outcome. Deleting the recording deletes its job (cascade).
 *
 * [nextChunk] and [nextSegmentIndex] are written in the same transaction as the segments of the chunk they follow, so
 * after any crash or kill the saved transcript and the checkpoint agree.
 */
@Entity(
    tableName = "transcription_jobs",
    foreignKeys = [
        ForeignKey(
            entity = Recording::class,
            parentColumns = ["id"],
            childColumns = ["recordingId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("state")]
)
data class TranscriptionJob(
    @PrimaryKey
    val recordingId: String,
    /** [com.securevox.app.speed.JobState] name. */
    val state: String,
    /** [com.securevox.app.speed.TranscriptionMode] code. */
    val mode: String,
    val enqueuedAtMs: Long,
    val modelFile: String,
    val language: String,
    val chunkSamples: Int,
    val retriesOff: Boolean,
    val audioSizeBytes: Long,
    val audioModifiedMs: Long,
    val audioMs: Long,
    val totalChunks: Int,
    val nextChunk: Int,
    val nextSegmentIndex: Int,
    /** [com.securevox.app.speed.PauseReason] name, or null. */
    val pause: String?,
    val onlyWhileCharging: Boolean,
    /** Real-time factor promised to the user (0 = none), so the estimate survives a restart. */
    @ColumnInfo(defaultValue = "0")
    val expectedRtf: Double,
    /** Processing time spent so far on finished chunks (excludes time paused): lets a resumed run keep honest estimates. */
    @ColumnInfo(defaultValue = "0")
    val activeMs: Long,
    /**
     * Which request this row belongs to. Every new request for a recording (a re-transcribe, a retry after cancel) replaces the
     * row with a higher generation; a worker started by an older request sees the mismatch and stops without touching anything,
     * and every write a worker makes is conditional on its own generation, so an old request can never save into, pause or
     * delete the row of a newer one.
     */
    @ColumnInfo(defaultValue = "0")
    val generation: Long,
    /** How many times in a row the job paused without making progress (drives the resume delay); reset by a checkpoint. */
    @ColumnInfo(defaultValue = "0")
    val pauseCount: Int,
    val updatedAtMs: Long
)
