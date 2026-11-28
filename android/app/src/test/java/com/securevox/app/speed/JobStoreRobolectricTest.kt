package com.securevox.app.speed

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.securevox.app.data.local.SecureVoxDatabase
import com.securevox.app.data.model.Recording
import com.securevox.app.data.model.TranscriptSegment
import com.securevox.app.data.model.TranscriptionJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The race the review found: re-transcribing a recording that already has a queued or running job. Real SQLite (Robolectric),
 * so the generation checks in the SQL are what is tested, not a model of them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JobStoreRobolectricTest {
    private lateinit var db: SecureVoxDatabase
    private lateinit var store: JobStore

    @Before
    fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, SecureVoxDatabase::class.java).allowMainThreadQueries().build()
        store = JobStore(db)
        runBlocking { db.recordingDao().insertRecording(Recording(id = "r1", title = "t", audioFilePath = "/x.wav")) }
    }

    @After
    fun close() = db.close()

    private fun job(generation: Long, model: String = "ggml-tiny.bin", language: String = "en") = TranscriptionJob(
        recordingId = "r1", state = JobState.QUEUED.name, mode = TranscriptionMode.BACKGROUND.code, enqueuedAtMs = generation,
        modelFile = model, language = language, chunkSamples = 480_000, retriesOff = true, audioSizeBytes = 10, audioModifiedMs = 20,
        audioMs = 120_000, totalChunks = 4, nextChunk = 0, nextSegmentIndex = 0, pause = null, onlyWhileCharging = false,
        expectedRtf = 0.0, activeMs = 0, generation = generation, pauseCount = 0, updatedAtMs = generation
    )

    private fun segment(index: Int, text: String) = TranscriptSegment(recordingId = "r1", text = text, startTimeMs = index * 1000L, endTimeMs = index * 1000L + 900, segmentIndex = index)

    private fun segments() = runBlocking { db.transcriptSegmentDao().getSegmentsForRecordingSync("r1") }

    @Test
    fun theOwnWorkerCommitsAndCheckpoints() = runBlocking {
        store.upsert(job(1))
        store.commitChunk("r1", 1, listOf(segment(0, "a"), segment(1, "b")), nextChunk = 1, nextSegmentIndex = 2, activeMs = 500)
        val row = store.get("r1")!!
        assertEquals(1, row.nextChunk); assertEquals(2, row.nextSegmentIndex); assertEquals(500L, row.activeMs)
        assertEquals(listOf("a", "b"), segments().map { it.text })
    }

    @Test
    fun anOldRequestCannotSaveIntoANewerJob() = runBlocking {
        store.upsert(job(1, model = "ggml-tiny.bin", language = "en"))
        // The user re-transcribes in Hindi with another model while the first request is still queued or running.
        store.upsert(job(2, model = "ggml-base.bin", language = "hi"))
        try {
            store.commitChunk("r1", 1, listOf(segment(0, "old")), nextChunk = 1, nextSegmentIndex = 1, activeMs = 100)
            fail("the old request must be refused")
        } catch (_: SupersededException) { }
        val row = store.get("r1")!!
        assertEquals(2L, row.generation); assertEquals("hi", row.language); assertEquals(0, row.nextChunk)
        assertTrue("nothing of the old request may be saved", segments().isEmpty())
    }

    @Test
    fun anOldRequestCannotDeleteTheNewRow() = runBlocking {
        store.upsert(job(1)); store.upsert(job(2))
        assertFalse(store.finish("r1", 1))
        assertNotNull(store.get("r1"))
        assertEquals(2L, store.get("r1")!!.generation)
        assertTrue(store.finish("r1", 2))
        assertNull(store.get("r1"))
    }

    @Test
    fun anOldRequestCannotPauseOrChangeTheNewJob() = runBlocking {
        store.upsert(job(1)); store.upsert(job(2))
        assertFalse(store.setState("r1", 1, JobState.PAUSED, PauseReason.SYSTEM_STOP))
        assertFalse(store.pause("r1", 1, PauseReason.LOW_BATTERY))
        assertEquals(JobState.QUEUED.name, store.get("r1")!!.state)
        assertTrue(store.setState("r1", 2, JobState.RUNNING))
        assertEquals(JobState.RUNNING.name, store.get("r1")!!.state)
    }

    @Test
    fun anOldRequestCannotWipeOrTrimTheNewTranscript() = runBlocking {
        store.upsert(job(2))
        store.commitChunk("r1", 2, listOf(segment(0, "new0"), segment(1, "new1")), 1, 2, 10)
        try { store.restartFromBeginning("r1", 1); fail() } catch (_: SupersededException) { }
        try { store.trimToCheckpoint("r1", 1, 0); fail() } catch (_: SupersededException) { }
        assertEquals(listOf("new0", "new1"), segments().map { it.text })
        assertEquals(1, store.get("r1")!!.nextChunk)
    }

    @Test
    fun aFailedCommitLeavesNeitherSegmentsNorCheckpointBehind() = runBlocking {
        store.upsert(job(1)); store.upsert(job(2))
        try { store.commitChunk("r1", 1, listOf(segment(0, "x")), 1, 1, 1) } catch (_: SupersededException) { }
        assertTrue(segments().isEmpty())
        assertEquals(0, store.get("r1")!!.nextSegmentIndex)
    }

    @Test
    fun cancelThenRetryYieldsANewJobTheOldWorkerCannotTouch() = runBlocking {
        store.upsert(job(1))
        store.delete("r1")                                 // Cancel (removes the row, whoever owns it)
        store.upsert(job(Generations.next(null, 5)))       // Retry straight away: a new generation
        // The old worker, still winding down, tries to flip the new row to paused and to finish it.
        assertFalse(store.setState("r1", 1, JobState.PAUSED, PauseReason.SYSTEM_STOP))
        assertFalse(store.finish("r1", 1))
        assertEquals(JobState.QUEUED.name, store.get("r1")!!.state)
    }

    @Test
    fun pausingCountsAndProgressResetsTheCount() = runBlocking {
        store.upsert(job(1))
        store.pause("r1", 1, PauseReason.POWER_SAVER); store.pause("r1", 1, PauseReason.POWER_SAVER)
        assertEquals(2, store.get("r1")!!.pauseCount)
        store.commitChunk("r1", 1, emptyList(), 1, 0, 5)
        assertEquals(0, store.get("r1")!!.pauseCount)
    }

    @Test
    fun deletingTheRecordingRemovesItsJob() = runBlocking {
        store.upsert(job(1))
        db.recordingDao().deleteRecordingById("r1")
        assertNull(store.get("r1"))
    }
}
