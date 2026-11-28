package com.securevox.app.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JobMachineTest {

    private val config = JobConfig("ggml-tiny.bin", "hi", 480_000, true, 1_000_000L, 111L)

    private fun job(
        id: String = "a", state: JobState = JobState.QUEUED, at: Long = 1L, total: Int = 4, next: Int = 0, seg: Int = 0,
        cfg: JobConfig = config, mode: TranscriptionMode = TranscriptionMode.BACKGROUND
    ) = Job(id, state, mode, at, cfg, total, next, seg)

    private fun run(j: Job, vararg events: JobEvent) = events.fold(j) { acc, e -> JobMachine.reduce(acc, e) }

    @Test
    fun happyPath() {
        val j = run(job(), JobEvent.Start, JobEvent.ChunkDone(0, 3), JobEvent.ChunkDone(1, 2), JobEvent.ChunkDone(2, 4), JobEvent.ChunkDone(3, 1), JobEvent.Finished)
        assertEquals(JobState.DONE, j.state)
        assertEquals(4, j.nextChunk)
        assertEquals(10, j.nextSegmentIndex)
        assertEquals(100, j.progressPercent)
    }

    @Test
    fun progressStaysBelowHundredUntilFinished() {
        val j = run(job(), JobEvent.Start, JobEvent.ChunkDone(0, 1), JobEvent.ChunkDone(1, 1), JobEvent.ChunkDone(2, 1), JobEvent.ChunkDone(3, 1))
        assertEquals(JobState.RUNNING, j.state)
        assertEquals(99, j.progressPercent)
    }

    @Test
    fun checkpointOnlyAdvancesInOrder() {
        val started = run(job(), JobEvent.Start)
        assertEquals(started, JobMachine.reduce(started, JobEvent.ChunkDone(2, 5))) // skipped chunk 0: ignored
        val one = JobMachine.reduce(started, JobEvent.ChunkDone(0, 2))
        assertEquals(one, JobMachine.reduce(one, JobEvent.ChunkDone(0, 2))) // duplicate: ignored
        assertEquals(1, one.nextChunk)
    }

    @Test
    fun chunkDoneOnlyCountsWhileRunning() {
        assertEquals(0, JobMachine.reduce(job(), JobEvent.ChunkDone(0, 2)).nextChunk)
        val paused = run(job(), JobEvent.Start, JobEvent.Pause(PauseReason.LOW_BATTERY))
        assertEquals(0, JobMachine.reduce(paused, JobEvent.ChunkDone(0, 2)).nextChunk)
    }

    @Test
    fun pauseKeepsTheCheckpointAndResumeRequeues() {
        val p = run(job(), JobEvent.Start, JobEvent.ChunkDone(0, 3), JobEvent.ChunkDone(1, 2), JobEvent.Pause(PauseReason.POWER_SAVER))
        assertEquals(JobState.PAUSED, p.state)
        assertEquals(PauseReason.POWER_SAVER, p.pause)
        assertEquals(2, p.nextChunk)
        assertEquals(5, p.nextSegmentIndex)
        val r = JobMachine.reduce(p, JobEvent.Resume)
        assertEquals(JobState.QUEUED, r.state)
        assertNull(r.pause)
        assertEquals(2, r.nextChunk)
        assertEquals(JobState.RUNNING, JobMachine.reduce(r, JobEvent.Start).state)
    }

    @Test
    fun aKilledProcessBecomesAPausedJobThatResumes() {
        val running = run(job(), JobEvent.Start, JobEvent.ChunkDone(0, 3))
        val died = JobMachine.reduce(running, JobEvent.ProcessDied)
        assertEquals(JobState.PAUSED, died.state)
        assertEquals(PauseReason.SYSTEM_STOP, died.pause)
        assertEquals(1, died.nextChunk)
        // ProcessDied only touches a job that was RUNNING
        assertEquals(JobState.QUEUED, JobMachine.reduce(job(), JobEvent.ProcessDied).state)
    }

    @Test
    fun finishedJobsNeverChange() {
        for (end in listOf(JobEvent.Cancel, JobEvent.Fail(JobFailure.OTHER), JobEvent.Finished)) {
            val j = run(job(), JobEvent.Start, end)
            if (end == JobEvent.Finished) assertEquals(JobState.DONE, j.state)
            assertEquals(j, JobMachine.reduce(j, JobEvent.Start))
            assertEquals(j, JobMachine.reduce(j, JobEvent.Resume))
            assertEquals(j, JobMachine.reduce(j, JobEvent.Pause(PauseReason.LOW_BATTERY)))
            assertEquals(j, JobMachine.reduce(j, JobEvent.Cancel))
        }
    }

    @Test
    fun cancelWorksFromEveryUnfinishedState() {
        assertEquals(JobState.CANCELLED, JobMachine.reduce(job(), JobEvent.Cancel).state)
        assertEquals(JobState.CANCELLED, run(job(), JobEvent.Start, JobEvent.Cancel).state)
        assertEquals(JobState.CANCELLED, run(job(), JobEvent.Start, JobEvent.Pause(PauseReason.NOT_CHARGING), JobEvent.Cancel).state)
    }

    @Test
    fun failuresKeepTheirReason() {
        val f = run(job(), JobEvent.Start, JobEvent.Fail(JobFailure.STORAGE_FULL))
        assertEquals(JobState.FAILED, f.state)
        assertEquals(JobFailure.STORAGE_FULL, f.failure)
    }

    @Test
    fun finishedNeedsRunning() {
        assertEquals(JobState.QUEUED, JobMachine.reduce(job(), JobEvent.Finished).state)
    }

    @Test
    fun switchingModeKeepsEverythingElse() {
        val j = run(job(mode = TranscriptionMode.INSTANT), JobEvent.Start, JobEvent.ChunkDone(0, 3), JobEvent.SwitchMode(TranscriptionMode.BACKGROUND))
        assertEquals(TranscriptionMode.BACKGROUND, j.mode)
        assertEquals(JobState.RUNNING, j.state)
        assertEquals(1, j.nextChunk)
    }

    // ---- Queue order -----------------------------------------------------------------------------------------------

    @Test
    fun oneAtATimeOldestFirst() {
        val jobs = listOf(job("c", at = 30), job("a", at = 10), job("b", at = 20))
        assertEquals("a", JobMachine.nextToRun(jobs)!!.recordingId)
    }

    @Test
    fun aRunningJobBlocksOthers() {
        val jobs = listOf(job("a", at = 10), job("b", at = 20, state = JobState.RUNNING))
        assertEquals("b", JobMachine.nextToRun(jobs)!!.recordingId)
    }

    @Test
    fun pausedAndFinishedJobsAreNotPicked() {
        val jobs = listOf(
            job("p", state = JobState.PAUSED, at = 1), job("d", state = JobState.DONE, at = 2),
            job("x", state = JobState.CANCELLED, at = 3), job("q", at = 9)
        )
        assertEquals("q", JobMachine.nextToRun(jobs)!!.recordingId)
        assertNull(JobMachine.nextToRun(jobs.filter { it.recordingId != "q" }))
    }

    // ---- Checkpoint / resume ---------------------------------------------------------------------------------------

    @Test
    fun resumeContinuesAtTheCheckpoint() {
        val j = job(next = 2, seg = 7)
        val r = JobMachine.resumePoint(j, config)
        assertEquals(2, r.startChunk)
        assertEquals(7, r.startSegmentIndex)
        assertFalse(r.restarted)
    }

    @Test
    fun aJobThatNeverStartedIsNotARestart() {
        val r = JobMachine.resumePoint(job(next = 0), config)
        assertEquals(0, r.startChunk)
        assertFalse(r.restarted)
    }

    @Test
    fun resumeRestartsWhenAnythingItDependsOnChanged() {
        val j = job(next = 2, seg = 7)
        val changes = mapOf(
            "model" to config.copy(modelFile = "ggml-base.bin"),
            "language" to config.copy(language = "en"),
            "chunk" to config.copy(chunkSamples = 240_000),
            "decoder" to config.copy(retriesOff = false),
            "size" to config.copy(audioSizeBytes = 5),
            "modified" to config.copy(audioModifiedMs = 222L)
        )
        for ((name, cfg) in changes) {
            val r = JobMachine.resumePoint(j, cfg)
            assertEquals(name, 0, r.startChunk)
            assertEquals(name, 0, r.startSegmentIndex)
            assertTrue(name, r.restarted)
            assertTrue(name, r.why != null)
        }
    }

    @Test
    fun resumeAfterTheLastChunkStartsNothingNew() {
        val r = JobMachine.resumePoint(job(total = 4, next = 4, seg = 12), config)
        assertEquals(4, r.startChunk)
        assertEquals(12, r.startSegmentIndex)
    }

    // ---- Pausing conditions ----------------------------------------------------------------------------------------

    private fun c(charging: Boolean = false, low: Boolean = false, saver: Boolean = false, storage: Boolean = false, only: Boolean = false) =
        JobMachine.Conditions(charging, low, saver, storage, only)

    @Test
    fun onlyWhileChargingPausesWhenUnplugged() {
        assertEquals(PauseReason.NOT_CHARGING, JobMachine.pauseReason(c(only = true)))
        assertNull(JobMachine.pauseReason(c(only = true, charging = true)))
        assertNull(JobMachine.pauseReason(c()))
    }

    @Test
    fun lowBatteryAndPowerSaverPauseUnlessCharging() {
        assertEquals(PauseReason.LOW_BATTERY, JobMachine.pauseReason(c(low = true)))
        assertEquals(PauseReason.POWER_SAVER, JobMachine.pauseReason(c(saver = true)))
        assertNull(JobMachine.pauseReason(c(low = true, saver = true, charging = true)))
    }

    @Test
    fun lowStoragePausesEvenWhenCharging() {
        assertEquals(PauseReason.STORAGE_LOW, JobMachine.pauseReason(c(storage = true, charging = true)))
    }

    @Test
    fun stateAndReasonCodesRoundTrip() {
        for (s in JobState.entries) assertEquals(s, JobState.fromCode(s.name))
        for (r in PauseReason.entries) assertEquals(r, PauseReason.fromCode(r.name))
        for (f in JobFailure.entries) assertEquals(f, JobFailure.fromCode(f.name))
        assertEquals(JobState.QUEUED, JobState.fromCode("nonsense"))
        assertNull(PauseReason.fromCode(null))
    }

    // ---- Kill and resume, end to end on the pure parts ------------------------------------------------------------------

    /** A stand-in for the jobs table plus the segments table, with the same "one transaction per chunk" rule as JobStore. */
    private class FakeDb(var job: Job, val segments: MutableList<Int> = mutableListOf()) {
        fun commit(chunk: Int, added: List<Int>) {
            segments.addAll(added)
            job = JobMachine.reduce(job, JobEvent.ChunkDone(chunk, added.size))
        }
    }

    /** The worker's loop with the audio replaced by numbers: chunk k yields (k % 3) + 1 segments. Stops after [killAfter] chunks. */
    private fun runLoop(db: FakeDb, now: JobConfig, killAfter: Int = Int.MAX_VALUE): Boolean {
        val resume = JobMachine.resumePoint(db.job, now)
        if (resume.startChunk == 0) { db.segments.clear(); db.job = db.job.copy(nextChunk = 0, nextSegmentIndex = 0) }
        else db.segments.removeAll { it >= resume.startSegmentIndex }
        db.job = JobMachine.reduce(db.job, JobEvent.Start)
        var next = resume.startSegmentIndex
        var done = 0
        for (chunk in resume.startChunk until db.job.totalChunks) {
            if (done == killAfter) { db.job = JobMachine.reduce(db.job, JobEvent.ProcessDied); return false }
            val added = (0 until (chunk % 3) + 1).map { next++ }
            db.commit(chunk, added)
            done++
        }
        db.job = JobMachine.reduce(db.job, JobEvent.Finished)
        return true
    }

    @Test
    fun aJobKilledAtAnyChunkResumesToTheSameTranscript() {
        val reference = FakeDb(job(total = 9)).also { runLoop(it, config) }
        assertEquals(JobState.DONE, reference.job.state)
        for (kill in 1..8) {
            val db = FakeDb(job(total = 9))
            assertFalse(runLoop(db, config, killAfter = kill))
            assertEquals(JobState.PAUSED, db.job.state)
            assertEquals(kill, db.job.nextChunk)
            // Resumed by WorkManager (paused jobs go back to the queue first).
            db.job = JobMachine.reduce(db.job, JobEvent.Resume)
            assertTrue(runLoop(db, config))
            assertEquals("kill after $kill", reference.segments, db.segments)
            assertEquals(JobState.DONE, db.job.state)
        }
    }

    @Test
    fun killedTwiceStillResumesCleanly() {
        val reference = FakeDb(job(total = 9)).also { runLoop(it, config) }
        val db = FakeDb(job(total = 9))
        runLoop(db, config, killAfter = 2)
        db.job = JobMachine.reduce(db.job, JobEvent.Resume)
        runLoop(db, config, killAfter = 3)
        db.job = JobMachine.reduce(db.job, JobEvent.Resume)
        assertTrue(runLoop(db, config))
        assertEquals(reference.segments, db.segments)
    }

    @Test
    fun rowsSavedBeyondTheCheckpointAreDroppedOnResume() {
        // A crash between "segments saved" and "checkpoint moved" cannot happen with one transaction, but a restored backup
        // or an older build could leave extra rows: they are trimmed, never duplicated.
        val db = FakeDb(job(total = 4, next = 2, seg = 3, state = JobState.PAUSED), segments = mutableListOf(0, 1, 2, 3, 4))
        db.job = JobMachine.reduce(db.job, JobEvent.Resume)
        assertTrue(runLoop(db, config))
        assertEquals(db.segments.distinct(), db.segments)
        assertEquals(db.segments.sorted(), db.segments)
    }

    @Test
    fun changedAudioMeansStartingOverNotResumingIntoAWrongTranscript() {
        val db = FakeDb(job(total = 4, next = 2, seg = 3, state = JobState.PAUSED), segments = mutableListOf(0, 1, 2))
        db.job = JobMachine.reduce(db.job, JobEvent.Resume)
        assertTrue(runLoop(db, config.copy(audioSizeBytes = 42)))
        val fresh = FakeDb(job(total = 4)).also { runLoop(it, config) }
        assertEquals(fresh.segments, db.segments)
    }
}
