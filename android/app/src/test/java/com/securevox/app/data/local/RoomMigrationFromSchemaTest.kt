package com.securevox.app.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.securevox.app.data.model.TranscriptionStatus
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Real migrations on real SQLite files (Robolectric), seeded from the COMMITTED schema JSON of each shipped version
 * (app/schemas/.../N.json, the schema Room generated for that version), then opened with the PRODUCTION builder
 * (every migration, no destructive fallback). Every seeded recording and transcript segment must come back with every
 * original column unchanged, and the columns added since must hold their documented defaults.
 *
 * This is the JVM twin of the instrumented SecureVoxMigrationTest (androidTest, MigrationTestHelper), which needs a
 * device. Robolectric's SQLite is not the phone's SQLite build, so the instrumented test is still worth running
 * before a release that bumps the version. Rules: docs/room-migrations.md.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomMigrationFromSchemaTest {
    private lateinit var context: Context
    private val name = "migration-from-schema-test.db"

    private val schemaDir = File(
        System.getProperty("securevox.projectDir") ?: "app",
        "schemas/com.securevox.app.data.local.SecureVoxDatabase"
    )

    @Before
    fun clean() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(name)
    }

    @After
    fun cleanup() { context.deleteDatabase(name) }

    // What a column added by a later version holds for a row that existed before it (the migration's DEFAULT).
    private val addedColumnDefaults = mapOf("speaker" to "-1", "words" to "", "speakerSplit" to "0")

    private fun recordingRows(): List<Map<String, String>> = listOf(
        mapOf(
            "id" to "rec-1", "title" to "Weekly sync", "audioFilePath" to "/data/user/0/com.securevox.app/files/recordings/a.wav",
            "duration" to "7200000", "fileSize" to "345678901", "createdAt" to "1760000000000",
            "transcriptionStatus" to "COMPLETED", "transcriptionProgress" to "100", "language" to "en", "isFavorite" to "0"
        ),
        mapOf(
            "id" to "rec-2", "title" to "会議メモ – café ☕", "audioFilePath" to "/x/b.m4a",
            "duration" to "93500", "fileSize" to "1048576", "createdAt" to "1760000100000",
            "transcriptionStatus" to "FAILED", "transcriptionProgress" to "37", "language" to "ja", "isFavorite" to "1"
        ),
        mapOf(
            "id" to "rec-3", "title" to "No transcript yet", "audioFilePath" to "/x/c.wav",
            "duration" to "0", "fileSize" to "0", "createdAt" to "1760000200000",
            "transcriptionStatus" to "IN_PROGRESS", "transcriptionProgress" to "5", "language" to "hi", "isFavorite" to "0"
        )
    )

    private fun segmentRows(): List<Map<String, String>> {
        val rows = mutableListOf<Map<String, String>>()
        for (i in 0 until 5) {
            rows += mapOf(
                "id" to "seg-1-$i", "recordingId" to "rec-1", "text" to "line $i of the sync: नमस्ते \"quoted\" 'single'",
                "startTimeMs" to "${i * 1000}", "endTimeMs" to "${i * 1000 + 900}", "segmentIndex" to "$i",
                // Columns that only exist from a later version carry real data, so a migration that resets them is caught.
                "speaker" to "${i % 2}", "words" to """[{"w":"line","s":${i * 1000},"e":${i * 1000 + 300}}]""",
                "speakerSplit" to if (i == 3) "1" else "0"
            )
        }
        for (i in 0 until 2) {
            rows += mapOf(
                "id" to "seg-2-$i", "recordingId" to "rec-2", "text" to "こんにちは $i",
                "startTimeMs" to "${i * 500}", "endTimeMs" to "${i * 500 + 400}", "segmentIndex" to "$i",
                "speaker" to "-1", "words" to "", "speakerSplit" to "0"
            )
        }
        return rows
    }

    /** Creates the database file exactly as Room did at [version], from that version's committed schema JSON. */
    private fun createAtVersion(version: Int): Map<String, List<String>> {
        val json = JSONObject(File(schemaDir, "$version.json").readText()).getJSONObject("database")
        assertEquals(version, json.getInt("version"))
        val file = context.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        val columnsByTable = linkedMapOf<String, List<String>>()
        val entities = json.getJSONArray("entities")
        for (e in 0 until entities.length()) {
            val entity = entities.getJSONObject(e)
            val table = entity.getString("tableName")
            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
            val indices = entity.getJSONArray("indices")
            for (i in 0 until indices.length()) {
                db.execSQL(indices.getJSONObject(i).getString("createSql").replace("\${TABLE_NAME}", table))
            }
            val fields = entity.getJSONArray("fields")
            columnsByTable[table] = (0 until fields.length()).map { fields.getJSONObject(it).getString("columnName") }
        }
        val setup = json.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))

        fun insert(table: String, rows: List<Map<String, String>>) {
            val cols = columnsByTable.getValue(table)
            for (row in rows) {
                val present = row.filterKeys { it in cols }
                db.execSQL(
                    "INSERT INTO $table (${present.keys.joinToString(",")}) VALUES (${present.keys.joinToString(",") { "?" }})",
                    present.values.map { value -> value.toLongOrNull() ?: value }.toTypedArray()
                )
            }
        }
        insert("recordings", recordingRows())
        insert("transcript_segments", segmentRows())
        db.version = version
        db.close()
        return columnsByTable
    }

    private fun readAll(db: SupportSQLiteDatabase, table: String): List<Map<String, String>> =
        db.query("SELECT * FROM $table ORDER BY id").use { c ->
            buildList {
                while (c.moveToNext()) add(c.columnNames.associateWith { col -> c.getString(c.getColumnIndexOrThrow(col)) ?: "<null>" })
            }
        }

    private fun open(): SecureVoxDatabase = SecureVoxDatabase.databaseBuilder(context, name).allowMainThreadQueries().build()

    private fun migrateFrom(version: Int) = runBlocking {
        val oldColumns = createAtVersion(version)
        val oldSegmentColumns = oldColumns.getValue("transcript_segments")
        // Schema 1 has no isFavorite column: every recording comes out not-favourite (the migration's DEFAULT 0).
        val expectedRecordings = recordingRows().map { row ->
            if ("isFavorite" in oldColumns.getValue("recordings")) row else row + ("isFavorite" to "0")
        }

        val db = open()
        try {
            db.openHelper.writableDatabase  // runs every migration from `version` to the current version
            val raw = db.openHelper.readableDatabase

            // Every original row, every original column, byte for byte; newer columns hold their defaults.
            val recordings = readAll(raw, "recordings")
            assertEquals("recordings lost or changed in the $version -> current migration", expectedRecordings, recordings)
            val expectedSegments = segmentRows().map { row ->
                row.filterKeys { it in oldSegmentColumns } +
                    addedColumnDefaults.filterKeys { it !in oldSegmentColumns }
            }
            assertEquals(
                "transcript_segments lost or changed in the $version -> current migration",
                expectedSegments.map { it.toSortedMap() }.sortedBy { it["id"] },
                readAll(raw, "transcript_segments").map { it.toSortedMap() }.sortedBy { it["id"] }
            )

            // The same data through the app's own DAOs (type converters, defaults, ordering).
            val rec = db.recordingDao().getRecordingById("rec-2")
            assertNotNull(rec)
            assertEquals("会議メモ – café ☕", rec!!.title)
            assertEquals(TranscriptionStatus.FAILED, rec.transcriptionStatus)
            assertEquals("isFavorite after $version -> current", version >= 2, rec.isFavorite)
            assertEquals(
                listOf("line 0", "line 1", "line 2", "line 3", "line 4"),
                db.transcriptSegmentDao().getSegmentsForRecordingSync("rec-1").map { it.text.substringBefore(" of the sync") }
            )
            assertEquals(5, db.transcriptSegmentDao().getSegmentsForRecordingSync("rec-1").size)
            assertEquals(0, db.transcriptSegmentDao().getSegmentsForRecordingSync("rec-3").size)

            // The new table exists, is empty (no job existed before it) and the database is consistent.
            assertEquals(0, count(raw, "transcription_jobs"))
            raw.query("PRAGMA foreign_key_check").use { assertFalse("foreign key violations after migration", it.moveToFirst()) }
            raw.query("PRAGMA integrity_check").use { c -> c.moveToFirst(); assertEquals("ok", c.getString(0)) }
        } finally {
            db.close()
        }
        // And the migrated file reopens cleanly at the current version without running anything again.
        val again = open()
        try {
            assertEquals(3, count(again.openHelper.readableDatabase, "recordings"))
        } finally {
            again.close()
        }
    }

    private fun count(db: SupportSQLiteDatabase, table: String): Int =
        db.query("SELECT COUNT(*) FROM $table").use { c -> c.moveToFirst(); c.getInt(0) }

    @Test fun version1ShippedAsVersionCode1SurvivesTheWholeChainWithFavouriteDefaultedOff() = migrateFrom(1)

    @Test fun version2WithRecordingsAndTranscriptsSurvivesTheWholeChain() = migrateFrom(2)

    @Test fun version3WithSpeakerLabelsSurvives() = migrateFrom(3)

    @Test fun version5ShippedInReleases1_5_0To1_6_1SurvivesTheJobsTableMigration() = migrateFrom(5)

    @Test
    fun aVersionWithNoMigrationPathThrowsOnOpenAndLeavesTheFileIntact() {
        createAtVersion(3)
        val file = context.getDatabasePath(name)
        // The production list with one step removed (3 -> 4): no path from a version 3 file to the current version.
        val gappedList = SecureVoxDatabase.ALL_MIGRATIONS.filterNot { it.startVersion == 3 }.toTypedArray()
        val room = Room.databaseBuilder(context, SecureVoxDatabase::class.java, name)
            .addMigrations(*gappedList).allowMainThreadQueries().build()
        try {
            room.openHelper.writableDatabase
            fail("Room must refuse to open a database with no migration path instead of deleting it")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty(), expected.message.orEmpty().contains("migration"))
        } finally {
            room.close()
        }
        assertUntouched(file, version = 3)
    }

    @Test
    fun aDowngradeThrowsOnOpenAndLeavesTheFileIntact() {
        createAtVersion(5)
        val file = context.getDatabasePath(name)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = 99 }  // as if a newer build had written it
        val room = open()
        try {
            room.openHelper.writableDatabase
            fail("Room must refuse to open a newer database with an older app instead of deleting it")
        } catch (expected: IllegalStateException) {
            // expected
        } finally {
            room.close()
        }
        assertUntouched(file, version = 99)
    }

    private fun assertUntouched(file: File, version: Int) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals("user_version changed", version, db.version)
            db.rawQuery("SELECT COUNT(*) FROM recordings", null).use { c ->
                assertTrue(c.moveToFirst())
                assertTrue("recordings were deleted", c.getInt(0) >= 1)
            }
        }
    }
}
