package com.podrecorder.publish

import com.podrecorder.data.RecordingEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadWorkerRetryTest {

    @Test
    fun retriesOnlyTransientErrorsUpToMaxAttempts() {
        assertTrue(UploadWorker.shouldRetry(UploadResult.Failure("timeout", httpCode = null), attemptCount = 0))
        assertTrue(UploadWorker.shouldRetry(UploadResult.Failure("server error", httpCode = 503), attemptCount = 1))
        assertTrue(UploadWorker.shouldRetry(UploadResult.Failure("rate limit", httpCode = 429), attemptCount = 2))
        assertFalse(UploadWorker.shouldRetry(UploadResult.Failure("bad auth", httpCode = 401), attemptCount = 0))
        assertFalse(UploadWorker.shouldRetry(UploadResult.Failure("bad req", httpCode = 400), attemptCount = 0))
        assertFalse(UploadWorker.shouldRetry(UploadResult.Failure("timeout", httpCode = null), attemptCount = 3))
    }

    @Test
    fun resolveUploadBitrateFallsBackTo96ForUnsupportedValues() {
        assertEquals(64, UploadWorker.resolveUploadBitrateKbps(64))
        assertEquals(128, UploadWorker.resolveUploadBitrateKbps(128))
        assertEquals(96, UploadWorker.resolveUploadBitrateKbps(0))
        assertEquals(96, UploadWorker.resolveUploadBitrateKbps(999))
    }

    @Test
    fun applyUploadOutcomeClearsErrorOnSuccessAndPersistsErrorOnFailure() {
        val initial = RecordingEntity(
            stem = "ep_01",
            rawWavPath = "/tmp/ep_01.wav",
            uploadStatus = "FAILED",
            uploadError = "Previous error",
        )

        val published = UploadWorker.applyUploadOutcome(
            item = initial,
            title = "Episode 1",
            description = "Notes",
            result = UploadResult.Success(remoteEpisodeId = "42", published = true),
        )
        assertEquals("PUBLISHED", published.uploadStatus)
        assertNull(published.uploadError)
        assertEquals("Episode 1", published.title)
        assertEquals("Notes", published.description)

        val draft = UploadWorker.applyUploadOutcome(
            item = initial,
            title = "Episode 1",
            description = "Notes",
            result = UploadResult.Success(remoteEpisodeId = "42", published = false),
        )
        assertEquals("DRAFT", draft.uploadStatus)
        assertNull(draft.uploadError)

        val failed = UploadWorker.applyUploadOutcome(
            item = published,
            title = "Episode 1",
            description = "Notes",
            result = UploadResult.Failure("Castopod HTTP 401", httpCode = 401),
        )
        assertEquals("FAILED", failed.uploadStatus)
        assertEquals("Castopod HTTP 401", failed.uploadError)
    }
}
