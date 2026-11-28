package com.securevox.app.speed

/** Where a queued transcription job is. Stored as text in the jobs table, so never rename a value. */
enum class JobState {
    QUEUED, RUNNING,
    /** Stopped on purpose or by the system; it resumes from its checkpoint when the reason clears. */
    PAUSED,
    DONE, FAILED, CANCELLED;

    val isFinished: Boolean get() = this == DONE || this == FAILED || this == CANCELLED

    companion object {
        fun fromCode(code: String?): JobState = entries.firstOrNull { it.name == code } ?: QUEUED
    }
}

/** Why a job is paused. */
enum class PauseReason {
    LOW_BATTERY, POWER_SAVER, NOT_CHARGING, STORAGE_LOW,
    /** Android 15 stopped the foreground service (6 h of dataSync in 24 h); it continues when allowed again. */
    FGS_TIMEOUT,
    /** WorkManager or the system stopped it (constraint lost, app updated, process killed). */
    SYSTEM_STOP;

    companion object {
        fun fromCode(code: String?): PauseReason? = entries.firstOrNull { it.name == code }
    }
}

/** Why a job failed. */
enum class JobFailure {
    MODEL_MISSING, AUDIO_MISSING, STORAGE_FULL, OUT_OF_MEMORY, OTHER;

    companion object {
        fun fromCode(code: String?): JobFailure? = entries.firstOrNull { it.name == code }
    }
}

/**
 * How long a paused job waits before looking again. WorkManager's own constraints (charger, battery, storage) wake a job the moment
 * they clear; battery saver has no constraint, so a job paused for it re-checks on this schedule: 1, 2, 4, 8 minutes, then every
 * 15 minutes (a cap WorkManager's built-in backoff, which doubles up to 5 hours, cannot give). Progress resets the count.
 */
object PauseBackoff {
    const val BASE_MS = 60_000L
    const val CAP_MS = 15L * 60_000L

    fun delayMs(pauseCount: Int): Long {
        val shift = (pauseCount.coerceAtLeast(1) - 1).coerceAtMost(20)
        return minOf(BASE_MS shl shift, CAP_MS)
    }
}

/** What a job was started with. A checkpoint is only valid for the exact same settings and the same audio file. */
data class JobConfig(
    val modelFile: String,
    val language: String,
    val chunkSamples: Int,
    val retriesOff: Boolean,
    val audioSizeBytes: Long,
    val audioModifiedMs: Long
)

/** Pure view of one job row. [nextChunk] and [nextSegmentIndex] are the checkpoint: everything before them is saved. */
data class Job(
    val recordingId: String,
    val state: JobState,
    val mode: TranscriptionMode,
    val enqueuedAtMs: Long,
    val config: JobConfig,
    val totalChunks: Int,
    val nextChunk: Int,
    val nextSegmentIndex: Int,
    val pause: PauseReason? = null,
    val failure: JobFailure? = null
) {
    val chunksDone: Int get() = nextChunk.coerceIn(0, totalChunks.coerceAtLeast(0))

    /** 0..99 while unfinished, 100 when done. */
    val progressPercent: Int
        get() = when {
            state == JobState.DONE -> 100
            totalChunks <= 0 -> 0
            else -> (chunksDone * 100 / totalChunks).coerceIn(0, 99)
        }
}

/** Things that happen to a job. */
sealed interface JobEvent {
    data object Start : JobEvent
    /** Chunk [index] was transcribed and its segments saved; [segmentsAdded] new rows were written with it. */
    data class ChunkDone(val index: Int, val segmentsAdded: Int) : JobEvent
    data class Pause(val reason: PauseReason) : JobEvent
    data object Resume : JobEvent
    data object Cancel : JobEvent
    data class Fail(val failure: JobFailure) : JobEvent
    data object Finished : JobEvent
    /** A job found "running" when the app starts again: the process died, so it is paused to be resumed. */
    data object ProcessDied : JobEvent
    /** The mode was switched (an Instant job fell behind real time). */
    data class SwitchMode(val mode: TranscriptionMode) : JobEvent
}

/** The queue state machine. Pure; the worker and the DAO apply its result. */
object JobMachine {

    fun reduce(job: Job, event: JobEvent): Job {
        if (job.state.isFinished) return job // a finished job never changes (a late event must not revive it)
        return when (event) {
            JobEvent.Start -> when (job.state) {
                JobState.QUEUED, JobState.PAUSED -> job.copy(state = JobState.RUNNING, pause = null)
                else -> job
            }
            is JobEvent.ChunkDone -> {
                // Only the chunk the checkpoint expects advances it: a repeated or out-of-order event is ignored.
                if (job.state != JobState.RUNNING || event.index != job.nextChunk) job
                else job.copy(
                    nextChunk = job.nextChunk + 1,
                    nextSegmentIndex = job.nextSegmentIndex + event.segmentsAdded.coerceAtLeast(0)
                )
            }
            is JobEvent.Pause -> when (job.state) {
                JobState.RUNNING, JobState.QUEUED -> job.copy(state = JobState.PAUSED, pause = event.reason)
                else -> job
            }
            JobEvent.Resume -> if (job.state == JobState.PAUSED) job.copy(state = JobState.QUEUED, pause = null) else job
            JobEvent.Cancel -> job.copy(state = JobState.CANCELLED, pause = null)
            is JobEvent.Fail -> job.copy(state = JobState.FAILED, failure = event.failure, pause = null)
            JobEvent.Finished ->
                if (job.state == JobState.RUNNING) job.copy(state = JobState.DONE, nextChunk = job.totalChunks, pause = null) else job
            JobEvent.ProcessDied ->
                if (job.state == JobState.RUNNING) job.copy(state = JobState.PAUSED, pause = PauseReason.SYSTEM_STOP) else job
            is JobEvent.SwitchMode -> job.copy(mode = event.mode)
        }
    }

    /**
     * The job to run next: one at a time, oldest first. A job that is already RUNNING is returned first (so a second
     * runner never starts another). Paused jobs are skipped: they come back via [JobEvent.Resume] when their reason clears.
     */
    fun nextToRun(jobs: List<Job>): Job? {
        jobs.firstOrNull { it.state == JobState.RUNNING }?.let { return it }
        return jobs.filter { it.state == JobState.QUEUED }.minByOrNull { it.enqueuedAtMs }
    }

    /** How a job continues: from where it stopped, or from scratch when its inputs are no longer what the checkpoint was made with. */
    enum class RestartReason { MODEL_CHANGED, LANGUAGE_CHANGED, CHUNK_LENGTH_CHANGED, DECODER_SETTING_CHANGED, AUDIO_CHANGED }

    data class ResumePoint(val startChunk: Int, val startSegmentIndex: Int, val restarted: Boolean, val why: RestartReason?)

    fun resumePoint(job: Job, now: JobConfig): ResumePoint {
        val fresh = ResumePoint(0, 0, restarted = job.nextChunk > 0, why = null)
        if (job.nextChunk <= 0) return fresh
        val then = job.config
        val why = when {
            then.modelFile != now.modelFile -> RestartReason.MODEL_CHANGED
            then.language != now.language -> RestartReason.LANGUAGE_CHANGED
            then.chunkSamples != now.chunkSamples -> RestartReason.CHUNK_LENGTH_CHANGED
            then.retriesOff != now.retriesOff -> RestartReason.DECODER_SETTING_CHANGED
            then.audioSizeBytes != now.audioSizeBytes || then.audioModifiedMs != now.audioModifiedMs -> RestartReason.AUDIO_CHANGED
            else -> null
        }
        if (why != null) return fresh.copy(why = why)
        if (job.nextChunk >= job.totalChunks) return ResumePoint(job.totalChunks, job.nextSegmentIndex, restarted = false, why = null)
        return ResumePoint(job.nextChunk, job.nextSegmentIndex, restarted = false, why = null)
    }

    /** What a pause reason needs before the job may run again. */
    data class Conditions(
        val charging: Boolean,
        val batteryLow: Boolean,
        val powerSaver: Boolean,
        val storageLow: Boolean,
        val onlyWhileCharging: Boolean
    )

    /**
     * The reason to pause right now, or null to keep going. Checked between chunks (and by WorkManager constraints
     * before a run starts). Power saver and low battery do not pause a phone that is charging; "only while charging"
     * always pauses when unplugged.
     */
    fun pauseReason(c: Conditions): PauseReason? = when {
        c.onlyWhileCharging && !c.charging -> PauseReason.NOT_CHARGING
        c.storageLow -> PauseReason.STORAGE_LOW
        c.batteryLow && !c.charging -> PauseReason.LOW_BATTERY
        c.powerSaver && !c.charging -> PauseReason.POWER_SAVER
        else -> null
    }
}
