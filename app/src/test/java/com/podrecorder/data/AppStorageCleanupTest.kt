package com.podrecorder.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppStorageCleanupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun deletesRawWavOnlyWhenProcessedFileExists() {
        val unprocessedRaw = File(tempFolder.root, "unprocessed.wav").apply { writeBytes(ByteArray(100)) }
        val processedRaw = File(tempFolder.root, "done.wav").apply { writeBytes(ByteArray(200)) }
        val processedOut = File(tempFolder.root, "done_enhanced.mp3").apply { writeBytes(ByteArray(80)) }

        val list = listOf(
            RecordingEntity(id = 1, stem = "unprocessed", rawWavPath = unprocessedRaw.absolutePath, processedPath = null),
            RecordingEntity(id = 2, stem = "done", rawWavPath = processedRaw.absolutePath, processedPath = processedOut.absolutePath),
        )

        val (count, freed) = AppStorage.deleteProcessedRawWavs(list)
        assertEquals(1, count)
        assertEquals(200L, freed)
        assertTrue("Unprocessed raw WAV must stay intact", unprocessedRaw.exists())
        assertFalse("Processed raw WAV should be deleted", processedRaw.exists())
        assertTrue("Processed output must stay intact", processedOut.exists())
    }
}
