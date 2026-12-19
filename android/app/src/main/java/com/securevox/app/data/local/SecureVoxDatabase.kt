package com.securevox.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.securevox.app.data.model.Recording
import com.securevox.app.data.model.TranscriptSegment
import com.securevox.app.data.model.TranscriptionJob

@Database(
    entities = [Recording::class, TranscriptSegment::class, TranscriptionJob::class],
    version = 6,
    exportSchema = true
)
abstract class SecureVoxDatabase : RoomDatabase() {

    abstract fun recordingDao(): RecordingDao
    abstract fun transcriptSegmentDao(): TranscriptSegmentDao
    abstract fun transcriptionJobDao(): TranscriptionJobDao

    companion object {
        const val DATABASE_NAME = "securevox.db"

        /**
         * Oldest schema version a user can still have on a phone and that has a registered migration path to
         * the current version. Versions 3, 4 and 5 shipped and chain forward; version 2 shipped (versionCode 2 to 32)
         * and chains via [MIGRATION_2_3]; version 1 (versionCode 1, 1.0.0) chains via [MIGRATION_1_2].
         * See docs/room-migrations.md.
         */
        const val OLDEST_SUPPORTED_VERSION = 1

        /** SQL of [MIGRATION_1_2], exposed so a unit test can pin it. Matches `recordings.isFavorite` in schema 2. */
        const val ADD_IS_FAVORITE_COLUMN_SQL =
            "ALTER TABLE recordings ADD COLUMN isFavorite INTEGER NOT NULL DEFAULT 0"

        /**
         * Adds the per-recording favourite flag (version 1, 1.0.0, is the only schema without it; the committed
         * 1.json and 2.json differ by exactly this column). Existing recordings become not-favourite. Keeps every
         * recording and transcript. Must stay in [ALL_MIGRATIONS] or Room refuses to open a version 1 file.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(ADD_IS_FAVORITE_COLUMN_SQL)
            }
        }

        /** Adds the per-segment speaker label. Keeps every existing recording and transcript. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transcript_segments ADD COLUMN speaker INTEGER NOT NULL DEFAULT -1")
            }
        }

        /** SQL of [MIGRATION_3_4], exposed so a unit test can pin it. */
        const val ADD_WORDS_COLUMN_SQL =
            "ALTER TABLE transcript_segments ADD COLUMN words TEXT NOT NULL DEFAULT ''"

        /**
         * Adds the per-segment word timings. Keeps every existing recording and transcript; old
         * rows get '' (no words) and keep working at segment level.
         * Must stay in [ALL_MIGRATIONS]: without it Room refuses to open the database (and the guard tests fail).
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(ADD_WORDS_COLUMN_SQL)
            }
        }

        /** SQL of [MIGRATION_4_5], exposed so a unit test and tools/speaker-relabel/migration_dryrun.sh can pin it. */
        const val ADD_SPEAKER_SPLIT_COLUMN_SQL =
            "ALTER TABLE transcript_segments ADD COLUMN speakerSplit INTEGER NOT NULL DEFAULT 0"

        /**
         * Adds the "split by speaker" marker used to re-label a recording. Existing rows get 0 (an
         * original Whisper segment), which is correct: nothing was split before this column existed
         * in any released build. Must stay in [ALL_MIGRATIONS] or Room refuses to open the database.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(ADD_SPEAKER_SPLIT_COLUMN_SQL)
            }
        }

        /** SQL of [MIGRATION_5_6], exposed so a unit test can pin it. Must match what Room generates for [TranscriptionJob]. */
        val CREATE_JOBS_TABLE_SQL = listOf(
            "CREATE TABLE IF NOT EXISTS `transcription_jobs` (`recordingId` TEXT NOT NULL, `state` TEXT NOT NULL, " +
                "`mode` TEXT NOT NULL, `enqueuedAtMs` INTEGER NOT NULL, `modelFile` TEXT NOT NULL, `language` TEXT NOT NULL, " +
                "`chunkSamples` INTEGER NOT NULL, `retriesOff` INTEGER NOT NULL, `audioSizeBytes` INTEGER NOT NULL, " +
                "`audioModifiedMs` INTEGER NOT NULL, `audioMs` INTEGER NOT NULL, `totalChunks` INTEGER NOT NULL, " +
                "`nextChunk` INTEGER NOT NULL, `nextSegmentIndex` INTEGER NOT NULL, `pause` TEXT, " +
                "`onlyWhileCharging` INTEGER NOT NULL, `expectedRtf` REAL NOT NULL DEFAULT 0, `activeMs` INTEGER NOT NULL DEFAULT 0, `generation` INTEGER NOT NULL DEFAULT 0, " +
                "`pauseCount` INTEGER NOT NULL DEFAULT 0, `updatedAtMs` INTEGER NOT NULL, " +
                "PRIMARY KEY(`recordingId`), FOREIGN KEY(`recordingId`) REFERENCES `recordings`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_transcription_jobs_state` ON `transcription_jobs` (`state`)"
        )

        /**
         * Adds the background-transcription queue (one row per unfinished job, doubling as its checkpoint). Only a new
         * table: no existing recording or transcript is touched. Must stay in [ALL_MIGRATIONS] or Room refuses to open
         * the database.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                CREATE_JOBS_TABLE_SQL.forEach { db.execSQL(it) }
            }
        }

        /**
         * Every migration, one per version step. Any change to an entity, column, index or [Database.version] must add
         * the next MIGRATION_N_N+1 here, the committed schema JSON and a migration test in the same change
         * (docs/room-migrations.md). There is deliberately NO destructive fallback of any kind: a missing migration
         * makes Room throw on open and leaves the user's file untouched instead of deleting their recordings.
         */
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)

        @Volatile
        private var INSTANCE: SecureVoxDatabase? = null

        fun getInstance(context: Context): SecureVoxDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context).also { INSTANCE = it }
            }
        }

        /** The one production way to configure the database. Tests that exercise migrations use this too. */
        fun databaseBuilder(context: Context, name: String = DATABASE_NAME): RoomDatabase.Builder<SecureVoxDatabase> =
            Room.databaseBuilder(context.applicationContext, SecureVoxDatabase::class.java, name)
                .addMigrations(*ALL_MIGRATIONS)

        private fun buildDatabase(context: Context): SecureVoxDatabase = databaseBuilder(context).build()
    }
}
