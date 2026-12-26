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

    @Test
    fun matchesRecordingStemUsesStrictBoundary() {
        assertTrue(AppStorage.matchesRecordingStem("rec_1.wav", "rec_1"))
        assertTrue(AppStorage.matchesRecordingStem("rec_1_enhanced.wav", "rec_1"))
        assertTrue(AppStorage.matchesRecordingStem("rec_1_enhanced.mp3", "rec_1"))
        assertTrue(AppStorage.matchesRecordingStem("rec_1_enhanced.mp3.tmp", "rec_1"))
        assertTrue(AppStorage.matchesRecordingStem("rec_1.vtt", "rec_1"))
        assertTrue(AppStorage.matchesRecordingStem("rec_1.srt", "rec_1"))
        assertTrue(AppStorage.matchesRecordingStem("rec_1_cover.png", "rec_1"))
        assertTrue(AppStorage.matchesRecordingStem(".tmp_rec_1_cover.jpg", "rec_1"))
        assertTrue(AppStorage.matchesRecordingStem("rec_1_transcript.vtt", "rec_1"))

        assertFalse(AppStorage.matchesRecordingStem("rec_10.wav", "rec_1"))
        assertFalse(AppStorage.matchesRecordingStem("rec_1_take2.wav", "rec_1"))
        assertFalse(AppStorage.matchesRecordingStem("other_rec_1.wav", "rec_1"))
        assertFalse(AppStorage.matchesRecordingStem("rec_1", "rec_1"))
        assertFalse(AppStorage.matchesRecordingStem("rec_1.wav", ""))
    }

    @Test
    fun deleteLocalRecordingFilesRemovesAllVersionsWithoutTouchingSiblings() {
        val recordingsDir = tempFolder.newFolder("recordings")
        val transcriptsDir = tempFolder.newFolder("transcripts")
        val metadataDir = tempFolder.newFolder("metadata")

        val raw = File(recordingsDir, "ep_1.wav").apply { writeBytes(ByteArray(10)) }
        val enhancedWav = File(recordingsDir, "ep_1_enhanced.wav").apply { writeBytes(ByteArray(10)) }
        val enhancedMp3 = File(recordingsDir, "ep_1_enhanced.mp3").apply { writeBytes(ByteArray(10)) }
        val tempOut = File(recordingsDir, "ep_1_enhanced.mp3.tmp").apply { writeBytes(ByteArray(10)) }
        val vtt = File(transcriptsDir, "ep_1.vtt").apply { writeText("WEBVTT") }
        val srt = File(transcriptsDir, "ep_1.srt").apply { writeText("1\n00:00:00,000 --> 00:00:01,000\nhi") }
        val cover = File(metadataDir, "ep_1_cover.png").apply { writeBytes(ByteArray(10)) }
        val tmpCover = File(metadataDir, ".tmp_ep_1_cover.png").apply { writeBytes(ByteArray(10)) }

        val siblingNumeric = File(recordingsDir, "ep_10.wav").apply { writeBytes(ByteArray(10)) }
        val siblingTake = File(recordingsDir, "ep_1_take2.wav").apply { writeBytes(ByteArray(10)) }
        val siblingVtt = File(transcriptsDir, "ep_10.vtt").apply { writeText("WEBVTT") }

        val item = RecordingEntity(
            id = 1,
            stem = "ep_1",
            rawWavPath = raw.absolutePath,
            processedPath = enhancedMp3.absolutePath,
            transcriptPath = vtt.absolutePath,
            coverPath = cover.absolutePath,
        )

        val matched = AppStorage.deleteLocalRecordingFiles(item, listOf(recordingsDir, transcriptsDir, metadataDir))

        assertTrue(matched.containsAll(listOf("ep_1.wav", "ep_1_enhanced.wav", "ep_1_enhanced.mp3", "ep_1.vtt", "ep_1.srt", "ep_1_cover.png")))
        listOf(raw, enhancedWav, enhancedMp3, tempOut, vtt, srt, cover, tmpCover).forEach {
            assertFalse("${it.name} should be deleted", it.exists())
        }
        listOf(siblingNumeric, siblingTake, siblingVtt).forEach {
            assertTrue("${it.name} must stay intact", it.exists())
        }
    }
}
