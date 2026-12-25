package com.podrecorder

import android.content.Context
import android.media.AudioManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.podrecorder.capture.MicrophoneSelector
import com.podrecorder.data.CredentialStore
import com.podrecorder.data.RecordingDatabase
import com.podrecorder.data.RecordingEntity
import com.podrecorder.processing.AudioProcessingPipeline
import com.podrecorder.processing.FlameEncoder
import com.podrecorder.processing.ProcessingConfig
import com.podrecorder.processing.WavFloatWriter
import com.podrecorder.transcription.TranscriptFormat
import com.podrecorder.transcription.TranscriptFormatter
import com.podrecorder.transcription.TranscriptSegment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class CorePipelineInstrumentedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun roomDatabaseRoundTripsRecordingEntity() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, RecordingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.recordingDao()
            val id = dao.upsert(
                RecordingEntity(
                    stem = "2026-12-24_150000_test",
                    rawWavPath = "/tmp/test.wav",
                    durationMs = 2000L,
                    micLabel = "Built-in Mic",
                    summaryDraft = "Short summary draft",
                )
            )
            val loaded = dao.getById(id)
            assertNotNull(loaded)
            assertEquals("2026-12-24_150000_test", loaded!!.stem)
            assertEquals("Short summary draft", loaded.summaryDraft)
            assertEquals(1, dao.observeAll().first().size)

            dao.delete(loaded)
            assertNull(dao.getById(id))
        } finally {
            db.close()
        }
    }

    @Test
    fun androidKeystoreCipherEncryptsAndRoundTrips() {
        val store = CredentialStore(context)
        val secret = "emulator-secret-token-12345"
        store.putSecret(CredentialStore.KEY_KUTPOD_BEARER_TOKEN, secret)

        val rawPrefs = context.getSharedPreferences("encrypted_credentials", Context.MODE_PRIVATE)
        val storedCiphertext = rawPrefs.getString(CredentialStore.KEY_KUTPOD_BEARER_TOKEN, null)
        assertNotNull(storedCiphertext)
        assertFalse("Keystore must not store plaintext secret", storedCiphertext!!.contains(secret))
        assertEquals(secret, store.getSecret(CredentialStore.KEY_KUTPOD_BEARER_TOKEN))

        store.removeSecret(CredentialStore.KEY_KUTPOD_BEARER_TOKEN)
        assertNull(store.getSecret(CredentialStore.KEY_KUTPOD_BEARER_TOKEN))
    }

    @Test
    fun microphoneSelectorEnumeratesInputs() {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val inputs = MicrophoneSelector(audioManager).listInputDevices()
        assertNotNull(inputs)
        // Emulator should expose at least one virtual input microphone.
        assertTrue("Expected at least one audio input on emulator", inputs.isNotEmpty())
    }

    @Test
    fun flameEncoderProducesPlayable96kCbrMp3() {
        assertTrue("libflame.so failed to load", FlameEncoder.isAvailable())
        val dir = File(context.cacheDir, "flame_test").apply { deleteRecursively(); mkdirs() }
        try {
            val wav = writeSineWav(File(dir, "tone.wav"), durationSec = 2)
            val mp3 = File(dir, "tone.mp3")

            val ok = FlameEncoder.encodeWavToMp3(wav, mp3, bitrateKbps = 96, targetSampleRate = 48_000)
            assertTrue("FlameEncoder returned false", ok)
            assertTrue("Output MP3 missing", mp3.exists())
            // 2 seconds at 96 kbps CBR ≈ 24,000 bytes (allow header/frame padding margin).
            assertTrue("Unexpected MP3 size: ${mp3.length()}", mp3.length() in 20_000L..32_000L)

            val header = mp3.readBytes().take(3)
            val isId3 = header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()
            val isMpegSync = (header[0].toInt() and 0xFF) == 0xFF && (header[1].toInt() and 0xE0) == 0xE0
            assertTrue("MP3 does not start with ID3 or MPEG sync header", isId3 || isMpegSync)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun processingPipelinePreservesRawWavAndCleansTempOnCancel() {
        val dir = File(context.cacheDir, "pipeline_test").apply { deleteRecursively(); mkdirs() }
        try {
            val rawWav = writeSineWav(File(dir, "2026-12-24_150000_ep.wav"), durationSec = 2)
            val originalBytes = rawWav.readBytes()

            val config = ProcessingConfig(
                enableHighPass = true,
                enableDenoiser = false, // no ONNX model weights bundled yet
                enableCompressor = true,
                targetLufs = -19,
                enableLimiter = true,
                enableSilenceTrim = false,
                exportFormat = "FLAME_MP3",
                flameBitrateKbps = 96,
            )

            val outFile = AudioProcessingPipeline.process(rawWav = rawWav, config = config)
            assertEquals("2026-12-24_150000_ep_enhanced.mp3", outFile.name)
            assertTrue(outFile.exists() && outFile.length() > 15_000L)
            assertArrayEquals("Raw WAV must remain byte-for-byte unchanged", originalBytes, rawWav.readBytes())

            // Verify cancellation removes temp files and preserves raw WAV.
            var failedAsExpected = false
            try {
                AudioProcessingPipeline.process(rawWav = rawWav, config = config, isCancelled = { true })
            } catch (_: IllegalStateException) {
                failedAsExpected = true
            }
            assertTrue("Cancelled run should throw", failedAsExpected)
            val leftovers = dir.listFiles { _, name -> name.startsWith(".tmp_") }.orEmpty()
            assertTrue("Temp files must be cleaned up on cancel: ${leftovers.map { it.name }}", leftovers.isEmpty())
            assertArrayEquals(originalBytes, rawWav.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun endToEndLocalWorkflowProducesEnhancedMp3AndAlignedVtt() {
        val dir = File(context.cacheDir, "e2e_test").apply { deleteRecursively(); mkdirs() }
        try {
            val rawWav = writeSineWav(File(dir, "2026-12-24_150500_e2e.wav"), durationSec = 2)
            val rawBytes = rawWav.readBytes()

            val enhancedMp3 = AudioProcessingPipeline.process(
                rawWav = rawWav,
                config = ProcessingConfig(
                    enableHighPass = true,
                    enableDenoiser = false, // model weights not bundled
                    enableCompressor = true,
                    targetLufs = -19,
                    enableLimiter = true,
                    enableSilenceTrim = false, // Silero model weights not bundled
                    exportFormat = "FLAME_MP3",
                    flameBitrateKbps = 96,
                ),
            )
            assertTrue(enhancedMp3.exists() && enhancedMp3.length() in 20_000L..32_000L)

            val transcriptTarget = TranscriptFormatter.targetAudioFile(rawWav, enhancedMp3.absolutePath)
            assertEquals(enhancedMp3, transcriptTarget)

            val vttFile = TranscriptFormatter.writeTranscriptFile(
                outputDir = dir,
                stem = "2026-12-24_150500_e2e_enhanced",
                format = TranscriptFormat.VTT,
                segments = listOf(TranscriptSegment(0L, 2_000L, "End to end test")),
                audioDurationMs = 2_000L,
            )
            assertTrue(vttFile.exists())
            assertTrue(vttFile.readText().startsWith("WEBVTT"))
            assertArrayEquals("Raw WAV must remain untouched", rawBytes, rawWav.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun writeSineWav(file: File, durationSec: Int, sampleRate: Int = 48_000): File {
        val total = durationSec * sampleRate
        val chunk = FloatArray(4800)
        WavFloatWriter(file, sampleRate, 1).use { writer ->
            var idx = 0
            while (idx < total) {
                val n = minOf(chunk.size, total - idx)
                for (i in 0 until n) {
                    chunk[i] = (0.4 * sin(2.0 * PI * 440.0 * (idx + i) / sampleRate)).toFloat()
                }
                writer.writeChunk(chunk, n)
                idx += n
            }
        }
        return file
    }
}
