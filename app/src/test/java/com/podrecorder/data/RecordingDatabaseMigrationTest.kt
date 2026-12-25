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
}
