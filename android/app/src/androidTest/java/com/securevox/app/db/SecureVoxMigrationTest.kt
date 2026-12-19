package com.securevox.app.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.securevox.app.data.local.SecureVoxDatabase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-SQLite migration tests on the phone's own SQLite build. NEEDS A DEVICE OR EMULATOR
 * (`./gradlew :app:connectedDebugAndroidTest`); it cannot run on the JVM. Rules and how to add a test:
 * docs/room-migrations.md. The JVM twin that runs in :app:testDebugUnitTest is RoomMigrationFromSchemaTest.
 *
 * The schema JSON in app/schemas is served to the helper as androidTest assets (see app/build.gradle.kts).
 */
@RunWith(AndroidJUnit4::class)
class SecureVoxMigrationTest {

    private val testDb = "securevox-migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        SecureVoxDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    /**
     * Seeds a database at [version] (created from that version's schema JSON) with recordings and transcript segments,
     * migrates it to the current version with the production migration list (validating the result against the
     * current schema JSON), then opens the same file with the PRODUCTION builder (no destructive fallback) and checks
     * every row and value survived. When you add version N+1, add a test calling `migrateFromVersion(N)`, bump
     * [CURRENT_VERSION] and extend [assertSeeded] if the migration transforms data.
     */
    private fun migrateFromVersion(version: Int) {
        helper.createDatabase(testDb, version).use { seed(it) }
        // Schema 1 has no isFavorite column, so its recordings come out not-favourite (the migration's DEFAULT 0).
        val expectedFavourite = if (version >= 2) 1 else 0

        helper.runMigrationsAndValidate(testDb, CURRENT_VERSION, true, *SecureVoxDatabase.ALL_MIGRATIONS).use { assertSeeded(it, expectedFavourite) }

        val room = SecureVoxDatabase.databaseBuilder(ApplicationProvider.getApplicationContext(), testDb).build()
        try {
            assertSeeded(room.openHelper.writableDatabase, expectedFavourite)
        } finally {
            room.close()
        }
    }

    private fun columns(db: SupportSQLiteDatabase, table: String): Set<String> =
        db.query("PRAGMA table_info($table)").use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
        }

    private fun insert(db: SupportSQLiteDatabase, table: String, row: Map<String, Any>) {
        val present = row.filterKeys { it in columns(db, table) }
        db.execSQL(
            "INSERT INTO $table (${present.keys.joinToString(",")}) VALUES (${present.keys.joinToString(",") { "?" }})",
            present.values.toTypedArray()
        )
    }

    private fun seed(db: SupportSQLiteDatabase) {
        for ((id, title, status, fav) in listOf(
            Quad("rec-1", "Weekly sync", "COMPLETED", 0L),
            Quad("rec-2", "会議メモ – café", "FAILED", 1L),
            Quad("rec-3", "No transcript yet", "IN_PROGRESS", 0L)
        )) {
            insert(
                db, "recordings",
                mapOf(
                    "id" to id, "title" to title, "audioFilePath" to "/x/$id.wav", "duration" to 7_200_000L, "fileSize" to 345_678_901L,
                    "createdAt" to 1_760_000_000_000L, "transcriptionStatus" to status, "transcriptionProgress" to 100L,
                    "language" to "en", "isFavorite" to fav
                )
            )
        }
        for (i in 0 until 5) {
            insert(
                db, "transcript_segments",
                mapOf(
                    "id" to "seg-1-$i", "recordingId" to "rec-1", "text" to "line $i", "startTimeMs" to i * 1000L,
                    "endTimeMs" to i * 1000L + 900L, "segmentIndex" to i.toLong(), "speaker" to (i % 2).toLong(),
                    "words" to "[{\"w\":\"line\"}]", "speakerSplit" to if (i == 3) 1L else 0L
                )
            )
        }
    }

    private fun assertSeeded(db: SupportSQLiteDatabase, expectedFavourite: Int) {
        assertEquals("recordings lost in migration", 3, count(db, "recordings"))
        assertEquals("transcript_segments lost in migration", 5, count(db, "transcript_segments"))
        db.query("SELECT title, isFavorite, transcriptionStatus, fileSize FROM recordings WHERE id = 'rec-2'").use { c ->
            c.moveToFirst()
            assertEquals("会議メモ – café", c.getString(0))
            assertEquals(expectedFavourite, c.getInt(1))
            assertEquals("FAILED", c.getString(2))
            assertEquals(345_678_901L, c.getLong(3))
        }
        db.query("SELECT text, startTimeMs, endTimeMs FROM transcript_segments WHERE id = 'seg-1-4'").use { c ->
            c.moveToFirst()
            assertEquals("line 4", c.getString(0))
            assertEquals(4000L, c.getLong(1))
            assertEquals(4900L, c.getLong(2))
        }
        // Columns added by a later migration exist on every row; where the seeded version already had them the data is kept.
        db.query("SELECT COUNT(*) FROM transcript_segments WHERE speaker IS NULL OR words IS NULL OR speakerSplit IS NULL").use { c ->
            c.moveToFirst()
            assertEquals(0, c.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM transcription_jobs").use { c ->
            c.moveToFirst()
            assertEquals(0, c.getInt(0))
        }
    }

    private fun count(db: SupportSQLiteDatabase, table: String): Int =
        db.query("SELECT COUNT(*) FROM $table").use { c -> c.moveToFirst(); c.getInt(0) }

    private data class Quad(val id: String, val title: String, val status: String, val favorite: Long)

    @Test fun version1OpensAtCurrentVersionWithoutDataLoss() = migrateFromVersion(1)

    @Test fun version2OpensAtCurrentVersionWithoutDataLoss() = migrateFromVersion(2)

    @Test fun version3OpensAtCurrentVersionWithoutDataLoss() = migrateFromVersion(3)

    @Test fun version5OpensAtCurrentVersionWithoutDataLoss() = migrateFromVersion(5)

    private companion object {
        /** Keep in step with @Database(version = ...). RoomSafetyNetTest guards the JSON side of this. */
        const val CURRENT_VERSION = 6
    }
}
