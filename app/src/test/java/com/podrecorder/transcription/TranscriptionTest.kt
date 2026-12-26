package com.podrecorder.transcription

import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TranscriptionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun modelManagerReportsMissingAndDeletesCompletely() = runTest {
        val manager = WhisperModelManager(tempFolder.root)
        assertFalse(manager.isInstalled())
        assertEquals(0L, manager.installedSizeBytes())

        val transcriber = SherpaOnnxTranscriber(manager)
        assertFalse(transcriber.isModelInstalled())
        assertTrue(transcriber.transcribe(File(tempFolder.root, "nonexistent.wav")).isEmpty())

        manager.modelDir().mkdirs()
        manager.encoderFile().writeBytes(ByteArray(128))
        manager.decoderFile().writeBytes(ByteArray(256))
        manager.tokensFile().writeText("a\nb\n")
        assertTrue(manager.isInstalled())
        assertTrue(manager.installedSizeBytes() > 384L)

        assertTrue(manager.deleteModel())
        assertFalse(manager.isInstalled())
        assertFalse(manager.modelDir().exists())
    }

    @Test
    fun formatsValidSrtAndVttClampedToProcessedDuration() {
        val raw = File(tempFolder.root, "ep.wav").apply { writeBytes(ByteArray(10)) }
        val enhanced = File(tempFolder.root, "ep_enhanced.mp3").apply { writeBytes(ByteArray(10)) }
        assertEquals(enhanced, TranscriptFormatter.targetAudioFile(raw, enhanced.absolutePath))
        assertEquals(raw, TranscriptFormatter.targetAudioFile(raw, null))

        val segments = listOf(
            TranscriptSegment(0L, 2_500L, "Hello world"),
            TranscriptSegment(2_500L, 9_999L, "Clamped tail"),
        )
        val srt = TranscriptFormatter.format(segments, TranscriptFormat.SRT, audioDurationMs = 5_000L)
        assertTrue(srt.contains("00:00:00,000 --> 00:00:02,500"))
        assertTrue(srt.contains("00:00:02,500 --> 00:00:05,000"))

        val vtt = TranscriptFormatter.format(segments, TranscriptFormat.VTT, audioDurationMs = 5_000L)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:00.000 --> 00:00:02.500"))
        assertTrue(vtt.contains("00:00:02.500 --> 00:00:05.000"))

        val written = TranscriptFormatter.writeTranscriptFile(
            outputDir = tempFolder.root,
            stem = "ep_enhanced",
            format = TranscriptFormat.VTT,
            segments = segments,
            audioDurationMs = 5_000L,
        )
        assertTrue(written.exists())
        assertEquals("ep_enhanced.vtt", written.name)
    }

    @Test
    fun validatesTranscriptsWithoutOverwritingOnFailure() {
        val destDir = File(tempFolder.root, "meta").apply { mkdirs() }
        val validVtt = File(tempFolder.root, "ok.vtt").apply {
            writeText("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHi\n")
        }
        val saved = MetadataAttachmentValidator.importTranscriptFile(validVtt, destDir, "ep1")
        assertTrue(saved is AttachmentValidationResult.Valid)
        val savedFile = (saved as AttachmentValidationResult.Valid).file
        val savedContent = savedFile.readText()

        val badSrt = File(tempFolder.root, "bad.srt").apply { writeText("no cues here") }
        assertTrue(MetadataAttachmentValidator.importTranscriptFile(badSrt, destDir, "ep1") is AttachmentValidationResult.Invalid)
        assertEquals(savedContent, savedFile.readText())
    }

    @Test
    fun extractsWhisperTarBz2PrefersInt8AndRemovesArchive() {
        val manager = WhisperModelManager(tempFolder.root)
        val archive = File(tempFolder.root, "whisper.tar.bz2")
        val entries = listOf(
            "sherpa-onnx-whisper-tiny/tiny-encoder.onnx" to ByteArray(10) { 1 },
            "sherpa-onnx-whisper-tiny/tiny-encoder.int8.onnx" to ByteArray(20) { 2 },
            "sherpa-onnx-whisper-tiny/tiny-decoder.int8.onnx" to ByteArray(30) { 3 },
            "sherpa-onnx-whisper-tiny/tiny-tokens.txt" to "hello\nworld\n".toByteArray(),
            "sherpa-onnx-whisper-tiny/README.md" to "ignored".toByteArray(),
        )
        TarArchiveOutputStream(BZip2CompressorOutputStream(archive.outputStream())).use { tos ->
            for ((name, bytes) in entries) {
                val entry = TarArchiveEntry(name).apply { size = bytes.size.toLong() }
                tos.putArchiveEntry(entry)
                tos.write(bytes)
                tos.closeArchiveEntry()
            }
        }

        val result = manager.extractModelArchive(archive)
        assertTrue("Expected extraction success: ${result.exceptionOrNull()}", result.isSuccess)
        assertTrue(manager.isInstalled())
        assertEquals(20L, manager.encoderFile().length()) // preferred int8 over fp32
        assertEquals(30L, manager.decoderFile().length())
        assertTrue(manager.tokensFile().readText().contains("hello"))
        assertFalse("Archive should be deleted after extraction", archive.exists())
    }

    @Test
    fun resolvesWhisperPresetsIntoDistinctModelDirectories() {
        assertEquals(WhisperModelPreset.TINY_INT8, WhisperModelPreset.fromId(null))
        assertEquals(WhisperModelPreset.TINY_INT8, WhisperModelPreset.fromId("unknown"))
        assertEquals(WhisperModelPreset.BASE_INT8, WhisperModelPreset.fromId(WhisperModelPreset.BASE_INT8.id))

        val tiny = WhisperModelManager(tempFolder.root, WhisperModelPreset.TINY_INT8)
        val base = WhisperModelManager(tempFolder.root, WhisperModelPreset.BASE_INT8)
        assertEquals(File(tempFolder.root, "whisper-tiny-int8"), tiny.modelDir())
        assertEquals(File(tempFolder.root, "whisper-base-int8"), base.modelDir())
        assertTrue(WhisperModelPreset.TINY_INT8.downloadUrl.contains("sherpa-onnx-whisper-tiny"))
        assertTrue(WhisperModelPreset.BASE_INT8.downloadUrl.contains("sherpa-onnx-whisper-base"))
    }

    @Test
    fun chunkDecoderDownmixesResamplesAndOffsetsTimestamps() {
        // 48 kHz stereo -> 16 kHz mono should reduce frame count by 3x and average L/R.
        val stereoFrames = 4800
        val interleaved = FloatArray(stereoFrames * 2) { i -> if (i % 2 == 0) 0.2f else 0.6f }
        val mono16k = AudioChunkDecoder.toMono16k(interleaved, stereoFrames, channels = 2, srcSampleRate = 48_000)
        assertEquals(1600, mono16k.size)
        assertEquals(0.4f, mono16k[100], 0.001f)

        // Chunk offset math shifts timestamps into global recording timeline.
        val seg = AudioChunkDecoder.chunkResultToSegment(
            text = "  Second chunk text ",
            timestamps = floatArrayOf(1.5f, 4.25f),
            offsetMs = 30_000L,
            chunkDurationMs = 30_000L,
        )
        assertEquals(TranscriptSegment(31_500L, 34_250L, "Second chunk text"), seg)

        // Empty text produces no segment; missing timestamps span the chunk.
        assertEquals(null, AudioChunkDecoder.chunkResultToSegment("   ", null, 0L, 30_000L))
        assertEquals(
            TranscriptSegment(60_000L, 75_000L, "Tail chunk"),
            AudioChunkDecoder.chunkResultToSegment("Tail chunk", null, 60_000L, 15_000L),
        )
    }

    @Test
    fun aiCorePostProcessorPreservesTimestampsAndSkipsWhenUnavailable() = runTest {
        val original = listOf(
            TranscriptSegment(1_000L, 4_500L, "hello world"),
            TranscriptSegment(5_000L, 9_200L, "this is a test"),
        )

        // Unsupported device skips cleanly without modifying segments.
        val unavailable = GuardedAiCorePostProcessor(
            availabilityCheck = { false },
            refineText = { "SHOULD NOT RUN" },
            summarize = { "Should not run" },
        )
        assertFalse(unavailable.isAvailable())
        val skipped = unavailable.process(original)
        assertEquals(original, skipped.segments)
        assertEquals(null, skipped.summaryDraft)

        // Supported device updates text only (timestamps immutable) and returns summary draft.
        val available = GuardedAiCorePostProcessor(
            availabilityCheck = { true },
            refineText = { text -> if (text.startsWith("hello")) "Hello, world." else "   " },
            summarize = { "  Brief episode summary.  " },
        )
        val processed = available.process(original)
        assertEquals(
            listOf(
                TranscriptSegment(1_000L, 4_500L, "Hello, world."),
                TranscriptSegment(5_000L, 9_200L, "this is a test"), // blank replacement kept original
            ),
            processed.segments,
        )
        assertEquals("Brief episode summary.", processed.summaryDraft)
        assertEquals("Brief episode summary", processed.titleDraft)
    }

    @Test
    fun stripsVttAndSrtCuesIntoPlainText() {
        val vtt = "WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nHello world.\n\n1\n00:00:02.000 --> 00:00:04.000\nWelcome back."
        assertEquals("Hello world. Welcome back.", stripTranscriptCues(vtt))
    }

    @Test
    fun rewritesCueTextsPreservingTimestampsAndDerivesTitle() = runTest {
        val vtt = "WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nhello world how are you\n\n00:00:02.000 --> 00:00:04.000\nwelcome back"
        val (updated, segments) = rewriteTranscriptCueTexts(vtt) { line ->
            when (line) {
                "hello world how are you" -> "Hello, world! How are you?"
                else -> "Welcome back."
            }
        }
        assertTrue(updated.startsWith("WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nHello, world! How are you?"))
        assertTrue(updated.contains("00:00:02.000 --> 00:00:04.000\nWelcome back."))
        assertEquals("Hello, world", deriveTitleDraft(summary = null, segments = segments))
    }
}
