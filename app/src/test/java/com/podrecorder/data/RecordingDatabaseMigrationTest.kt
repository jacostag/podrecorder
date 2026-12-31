package com.podrecorder.data

import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.lang.reflect.Proxy

class RecordingDatabaseMigrationTest {

    @Test
    fun migration1To2AddsNullableSummaryDraftColumn() {
        val executedSql = mutableListOf<String>()
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql += args[0] as String
            }
            null
        } as SupportSQLiteDatabase

        assertEquals(1, RecordingDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, RecordingDatabase.MIGRATION_1_2.endVersion)
        RecordingDatabase.MIGRATION_1_2.migrate(fakeDb)
        assertEquals(
            listOf("ALTER TABLE recordings ADD COLUMN summaryDraft TEXT"),
            executedSql,
        )

        val entity = RecordingEntity(stem = "ep", rawWavPath = "/tmp/ep.wav")
        assertNull(entity.summaryDraft)
    }

    @Test
    fun migration2To3AddsNullableExportedAtMsColumn() {
        val executedSql = mutableListOf<String>()
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql += args[0] as String
            }
            null
        } as SupportSQLiteDatabase

        assertEquals(2, RecordingDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, RecordingDatabase.MIGRATION_2_3.endVersion)
        RecordingDatabase.MIGRATION_2_3.migrate(fakeDb)
        assertEquals(
            listOf("ALTER TABLE recordings ADD COLUMN exportedAtMs INTEGER"),
            executedSql,
        )

        val entity = RecordingEntity(stem = "ep", rawWavPath = "/tmp/ep.wav")
        assertEquals("NONE", entity.uploadStatus)
    }

    @Test
    fun migration4To5RebuildsTableDroppingExportedAtMs() {
        val executedSql = mutableListOf<String>()
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql += args[0] as String
            }
            null
        } as SupportSQLiteDatabase

        assertEquals(4, RecordingDatabase.MIGRATION_4_5.startVersion)
        assertEquals(5, RecordingDatabase.MIGRATION_4_5.endVersion)
        RecordingDatabase.MIGRATION_4_5.migrate(fakeDb)
        assertEquals(4, executedSql.size)
        assertEquals(false, executedSql[0].contains("exportedAtMs"))
        assertEquals("DROP TABLE recordings", executedSql[2])
        assertEquals("ALTER TABLE recordings_new RENAME TO recordings", executedSql[3])
    }

    @Test
    fun migration3To4RebuildsTableDroppingChaptersAndAddingTitleDraft() {
        val executedSql = mutableListOf<String>()
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql += args[0] as String
            }
            null
        } as SupportSQLiteDatabase

        assertEquals(3, RecordingDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, RecordingDatabase.MIGRATION_3_4.endVersion)
        RecordingDatabase.MIGRATION_3_4.migrate(fakeDb)
        assertEquals(4, executedSql.size)
        assertEquals(false, executedSql[0].contains("chaptersPath"))
        assertEquals(true, executedSql[0].contains("titleDraft TEXT"))
        assertEquals("DROP TABLE recordings", executedSql[2])
        assertEquals("ALTER TABLE recordings_new RENAME TO recordings", executedSql[3])

        val entity = RecordingEntity(stem = "ep", rawWavPath = "/tmp/ep.wav")
        assertNull(entity.titleDraft)
    }

    @Test
    fun migration5To6AddsNullableAudioSha256Column() {
        val executedSql = mutableListOf<String>()
        val fakeDb = recordingDbProxy(executedSql)

        assertEquals(5, RecordingDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, RecordingDatabase.MIGRATION_5_6.endVersion)
        RecordingDatabase.MIGRATION_5_6.migrate(fakeDb)
        assertEquals(
            listOf(RecordingDatabase.SQL_ADD_AUDIO_SHA256),
            executedSql,
        )

        val entity = RecordingEntity(stem = "ep", rawWavPath = "/tmp/ep.wav")
        assertNull(entity.audioSha256)
    }

    @Test
    fun migration6To7AddsNullableUploadErrorColumn() {
        val executedSql = mutableListOf<String>()
        val fakeDb = recordingDbProxy(executedSql)

        assertEquals(6, RecordingDatabase.MIGRATION_6_7.startVersion)
        assertEquals(7, RecordingDatabase.MIGRATION_6_7.endVersion)
        RecordingDatabase.MIGRATION_6_7.migrate(fakeDb)
        assertEquals(
            listOf(RecordingDatabase.SQL_ADD_UPLOAD_ERROR),
            executedSql,
        )

        val entity = RecordingEntity(stem = "ep", rawWavPath = "/tmp/ep.wav")
        assertNull(entity.uploadError)
    }

    @Test
    fun migrationChainCoversVersion1ToCurrentDatabaseVersion() {
        val chain = listOf(
            RecordingDatabase.MIGRATION_1_2,
            RecordingDatabase.MIGRATION_2_3,
            RecordingDatabase.MIGRATION_3_4,
            RecordingDatabase.MIGRATION_4_5,
            RecordingDatabase.MIGRATION_5_6,
            RecordingDatabase.MIGRATION_6_7,
        )
        assertEquals(1, chain.first().startVersion)
        for (i in 0 until chain.lastIndex) {
            assertEquals(chain[i].endVersion, chain[i + 1].startVersion)
        }
        assertEquals(7, chain.last().endVersion)
    }

    private fun recordingDbProxy(executedSql: MutableList<String>): SupportSQLiteDatabase =
        Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql += args[0] as String
            }
            null
        } as SupportSQLiteDatabase
}
