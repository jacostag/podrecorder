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
    val chaptersPath: String? = null,
    val title: String = "",
    val description: String = "",
    val season: Int? = null,
    val episode: Int? = null,
    val author: String = "",
    val coverPath: String? = null,
    val summaryDraft: String? = null,
    val uploadStatus: String = "NONE",
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun getById(id: Long): RecordingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(recording: RecordingEntity): Long

    @Delete
    suspend fun delete(recording: RecordingEntity)
}

@Database(entities = [RecordingEntity::class], version = 2, exportSchema = false)
abstract class RecordingDatabase : RoomDatabase() {
    abstract fun recordingDao(): RecordingDao

    companion object {
        const val SQL_ADD_SUMMARY_DRAFT = "ALTER TABLE recordings ADD COLUMN summaryDraft TEXT"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SQL_ADD_SUMMARY_DRAFT)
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
                ).addMigrations(MIGRATION_1_2).build().also { instance = it }
            }
    }
}
