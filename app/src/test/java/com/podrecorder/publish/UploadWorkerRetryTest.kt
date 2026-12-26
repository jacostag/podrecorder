package com.podrecorder.publish

import org.junit.Assert.assertFalse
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
}
