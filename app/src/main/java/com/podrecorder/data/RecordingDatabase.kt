package com.podrecorder.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "recordings")
data class RecordingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val stem: String,
    val rawWavPath: String,
    val processedPath: String? = null,
    val exportFormat: String = "WAV",
    val bitrateKbps: Int? = null,
    val durationMs: Long = 0,
    val micLabel: String = "",
    val transcriptPath: String? = null,
    val title: String = "",
    val description: String = "",
    val season: Int? = null,
    val episode: Int? = null,
    val author: String = "",
    val coverPath: String? = null,
    val titleDraft: String? = null,
    val summaryDraft: String? = null,
    val uploadStatus: String = "NONE",
    val createdAtMs: Long = System.currentTimeMillis(),
    val audioSha256: String? = null,
    val uploadError: String? = null,
)

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings ORDER BY createdAtMs DESC")
    suspend fun getAll(): List<RecordingEntity>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun getById(id: Long): RecordingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(recording: RecordingEntity): Long

    @Delete
    suspend fun delete(recording: RecordingEntity)
}

@Database(entities = [RecordingEntity::class], version = 7, exportSchema = false)
abstract class RecordingDatabase : RoomDatabase() {
    abstract fun recordingDao(): RecordingDao

    companion object {
        const val SQL_ADD_SUMMARY_DRAFT = "ALTER TABLE recordings ADD COLUMN summaryDraft TEXT"
        const val SQL_ADD_EXPORTED_AT_MS = "ALTER TABLE recordings ADD COLUMN exportedAtMs INTEGER"
        const val SQL_ADD_AUDIO_SHA256 = "ALTER TABLE recordings ADD COLUMN audioSha256 TEXT"
        const val SQL_ADD_UPLOAD_ERROR = "ALTER TABLE recordings ADD COLUMN uploadError TEXT"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SQL_ADD_SUMMARY_DRAFT)
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SQL_ADD_EXPORTED_AT_MS)
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS recordings_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        stem TEXT NOT NULL,
                        rawWavPath TEXT NOT NULL,
                        processedPath TEXT,
                        exportFormat TEXT NOT NULL,
                        bitrateKbps INTEGER,
                        durationMs INTEGER NOT NULL,
                        micLabel TEXT NOT NULL,
                        transcriptPath TEXT,
                        title TEXT NOT NULL,
                        description TEXT NOT NULL,
                        season INTEGER,
                        episode INTEGER,
                        author TEXT NOT NULL,
                        coverPath TEXT,
                        titleDraft TEXT,
                        summaryDraft TEXT,
                        exportedAtMs INTEGER,
                        uploadStatus TEXT NOT NULL,
                        createdAtMs INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO recordings_new (
                        id, stem, rawWavPath, processedPath, exportFormat, bitrateKbps,
                        durationMs, micLabel, transcriptPath, title, description,
                        season, episode, author, coverPath, titleDraft, summaryDraft,
                        exportedAtMs, uploadStatus, createdAtMs
                    )
                    SELECT
                        id, stem, rawWavPath, processedPath, exportFormat, bitrateKbps,
                        durationMs, micLabel, transcriptPath, title, description,
                        season, episode, author, coverPath, NULL, summaryDraft,
                        exportedAtMs, uploadStatus, createdAtMs
                    FROM recordings
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE recordings")
                db.execSQL("ALTER TABLE recordings_new RENAME TO recordings")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS recordings_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        stem TEXT NOT NULL,
                        rawWavPath TEXT NOT NULL,
                        processedPath TEXT,
                        exportFormat TEXT NOT NULL,
                        bitrateKbps INTEGER,
                        durationMs INTEGER NOT NULL,
                        micLabel TEXT NOT NULL,
                        transcriptPath TEXT,
                        title TEXT NOT NULL,
                        description TEXT NOT NULL,
                        season INTEGER,
                        episode INTEGER,
                        author TEXT NOT NULL,
                        coverPath TEXT,
                        titleDraft TEXT,
                        summaryDraft TEXT,
                        uploadStatus TEXT NOT NULL,
                        createdAtMs INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO recordings_new (
                        id, stem, rawWavPath, processedPath, exportFormat, bitrateKbps,
                        durationMs, micLabel, transcriptPath, title, description,
                        season, episode, author, coverPath, titleDraft, summaryDraft,
                        uploadStatus, createdAtMs
                    )
                    SELECT
                        id, stem, rawWavPath, processedPath, exportFormat, bitrateKbps,
                        durationMs, micLabel, transcriptPath, title, description,
                        season, episode, author, coverPath, titleDraft, summaryDraft,
                        uploadStatus, createdAtMs
                    FROM recordings
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE recordings")
                db.execSQL("ALTER TABLE recordings_new RENAME TO recordings")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SQL_ADD_AUDIO_SHA256)
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SQL_ADD_UPLOAD_ERROR)
            }
        }

        @Volatile
        private var instance: RecordingDatabase? = null

        fun getInstance(context: Context): RecordingDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    RecordingDatabase::class.java,
                    "podrecorder.db",
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7).build().also { instance = it }
            }
    }
}
