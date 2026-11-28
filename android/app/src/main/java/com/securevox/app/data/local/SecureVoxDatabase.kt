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
    exportSchema = false
)
abstract class SecureVoxDatabase : RoomDatabase() {

    abstract fun recordingDao(): RecordingDao
    abstract fun transcriptSegmentDao(): TranscriptSegmentDao
    abstract fun transcriptionJobDao(): TranscriptionJobDao

    companion object {
        private const val DATABASE_NAME = "securevox.db"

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
         * Must stay registered in [buildDatabase]: without it fallbackToDestructiveMigration
         * would wipe every user's recordings on update.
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
         * in any released build. Must stay registered in [buildDatabase] or
         * fallbackToDestructiveMigration would wipe every user's recordings on update.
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
         * table: no existing recording or transcript is touched. Must stay registered in [buildDatabase] or
         * fallbackToDestructiveMigration would wipe every user's recordings on update.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                CREATE_JOBS_TABLE_SQL.forEach { db.execSQL(it) }
            }
        }

        @Volatile
        private var INSTANCE: SecureVoxDatabase? = null

        fun getInstance(context: Context): SecureVoxDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(context: Context): SecureVoxDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                SecureVoxDatabase::class.java,
                DATABASE_NAME
            )
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .fallbackToDestructiveMigration()
                .build()
        }
    }
}
