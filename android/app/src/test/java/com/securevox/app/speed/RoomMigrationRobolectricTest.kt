package com.securevox.app.speed

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.securevox.app.data.local.SecureVoxDatabase
import com.securevox.app.data.model.TranscriptionJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The version 5 to 6 migration on a real database file. Room validates the migrated schema against the entities when it opens
 * the file, so a column, default, key or index that does not match the entity makes the open throw: this is the failure that would
 * hit every user at the first launch after the update (the destructive fallback does not cover a failed validation).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomMigrationRobolectricTest {
    private lateinit var context: Context
    private val name = "migration-test.db"

    // The version 5 schema exactly as Room generated it for the shipped app (recordings and transcript_segments).
    private val v5 = listOf(
        "CREATE TABLE IF NOT EXISTS `recordings` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `audioFilePath` TEXT NOT NULL, `duration` INTEGER NOT NULL, `fileSize` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `transcriptionStatus` TEXT NOT NULL, `transcriptionProgress` INTEGER NOT NULL, `language` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        "CREATE TABLE IF NOT EXISTS `transcript_segments` (`id` TEXT NOT NULL, `recordingId` TEXT NOT NULL, `text` TEXT NOT NULL, `startTimeMs` INTEGER NOT NULL, `endTimeMs` INTEGER NOT NULL, `segmentIndex` INTEGER NOT NULL, `speaker` INTEGER NOT NULL DEFAULT -1, `words` TEXT NOT NULL DEFAULT '', `speakerSplit` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`), FOREIGN KEY(`recordingId`) REFERENCES `recordings`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_transcript_segments_recordingId` ON `transcript_segments` (`recordingId`)"
    )

    @Before
    fun createVersion5() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(name)
        val file: File = context.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        v5.forEach(db::execSQL)
        db.execSQL("INSERT INTO recordings VALUES ('r1','Meeting','/a.wav',60000,100,1,'COMPLETED',100,'hi',0)")
        db.execSQL("INSERT INTO transcript_segments VALUES ('s1','r1','namaste',0,900,0,-1,'',0)")
        db.execSQL("INSERT INTO transcript_segments VALUES ('s2','r1','duniya',1000,1900,1,-1,'',0)")
        db.version = 5
        db.close()
    }

    @After
    fun cleanup() { context.deleteDatabase(name) }

    private fun open(): SecureVoxDatabase = Room.databaseBuilder(context, SecureVoxDatabase::class.java, name)
        .addMigrations(
            SecureVoxDatabase.MIGRATION_2_3, SecureVoxDatabase.MIGRATION_3_4, SecureVoxDatabase.MIGRATION_4_5, SecureVoxDatabase.MIGRATION_5_6
        )
        .allowMainThreadQueries().build()   // no destructive fallback: a failed migration must fail the test

    @Test
    fun existingRecordingsAndTranscriptsSurviveAndTheJobsTableWorks() = runBlocking {
        val db = open()
        try {
            val rec = db.recordingDao().getRecordingById("r1")
            assertNotNull("the recording must survive", rec)
            assertEquals("Meeting", rec!!.title)
            assertEquals(listOf("namaste", "duniya"), db.transcriptSegmentDao().getSegmentsForRecordingSync("r1").map { it.text })

            // The new table is usable with every column, and its foreign key cascades.
            val store = JobStore(db)
            store.upsert(
                TranscriptionJob(
                    recordingId = "r1", state = JobState.QUEUED.name, mode = TranscriptionMode.BACKGROUND.code, enqueuedAtMs = 1,
                    modelFile = "ggml-tiny.bin", language = "hi", chunkSamples = 480_000, retriesOff = true, audioSizeBytes = 1, audioModifiedMs = 2,
                    audioMs = 60_000, totalChunks = 2, nextChunk = 0, nextSegmentIndex = 0, pause = null, onlyWhileCharging = true,
                    expectedRtf = 1.1, activeMs = 0, generation = 7, pauseCount = 0, updatedAtMs = 3
                )
            )
            assertEquals(7L, store.get("r1")!!.generation)
            db.recordingDao().deleteRecordingById("r1")
            assertNull("deleting the recording deletes its job", store.get("r1"))
        } finally {
            db.close()
        }
    }

    @Test
    fun theOnlyChangeIsTheNewTable() {
        val db = open()
        try {
            val tables = mutableListOf<String>()
            db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%' AND name != 'room_master_table'").use { c ->
                while (c.moveToNext()) tables += c.getString(0)
            }
            assertEquals(listOf("recordings", "transcript_segments", "transcription_jobs"), tables.sorted())
        } finally {
            db.close()
        }
    }
}
