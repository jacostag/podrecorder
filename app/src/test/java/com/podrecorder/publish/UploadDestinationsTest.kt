package com.podrecorder.publish

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UploadDestinationsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun castopodUploadsDraftWithBasicAuthAndPublishesOnlyWhenRequested() = runTest {
        val audio = File(tempFolder.root, "ep_enhanced.mp3").apply { writeBytes(ByteArray(32) { 1 }) }
        val baseUrl = server.url("").toString()
        val dest = CastopodDestination(baseUrl, podcastId = "42", username = "alice", password = "secret")

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"99"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"99"}"""))
        val draftResult = dest.upload(
            EpisodeUploadRequest(audioFile = audio, title = "Ep 1", season = 1, episode = 1),
        )
        assertEquals(UploadResult.Success("99", published = false), draftResult)

        val createReq = server.takeRequest()
        assertEquals("/api/rest/v1/episodes", createReq.path)
        assertTrue(createReq.getHeader("Authorization")!!.startsWith("Basic "))
        val rawBody = createReq.body.readUtf8()
        assertTrue(rawBody.contains("podcast_id"))
        assertTrue(rawBody.contains("42"))
        assertTrue(rawBody.contains("Ep 1"))
        assertTrue(rawBody.contains("name=\"audio_file\""))
        assertTrue(rawBody.contains("ep-1"))
        assertTrue(rawBody.contains("name=\"type\""))
        assertTrue(rawBody.contains("name=\"created_by\""))
        assertTrue(rawBody.contains("name=\"updated_by\""))
        assertFalse(dest.supportedFields.isEmpty())
        val verifyDraftReq = server.takeRequest()
        assertEquals("GET", verifyDraftReq.method)
        assertEquals("/api/rest/v1/episodes/99", verifyDraftReq.path)

        // Immediate publish calls /publish after creating the episode, then verifies via GET.
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"100"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"100"}"""))
        val pubResult = dest.upload(
            EpisodeUploadRequest(audioFile = audio, title = "Ep 2", publishImmediately = true),
        )
        assertEquals(UploadResult.Success("100", published = true), pubResult)
        server.takeRequest() // create
        val pubReq = server.takeRequest()
        assertEquals("/api/rest/v1/episodes/100/publish", pubReq.path)
        val verifyPubReq = server.takeRequest()
        assertEquals("GET", verifyPubReq.method)
        assertEquals("/api/rest/v1/episodes/100", verifyPubReq.path)

        // Post-upload verification failure surfaces as UploadResult.Failure.
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"101"}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        val verifyFail = dest.upload(EpisodeUploadRequest(audioFile = audio, title = "Ep 3"))
        assertTrue(verifyFail is UploadResult.Failure)
        assertEquals(404, (verifyFail as UploadResult.Failure).httpCode)
        server.takeRequest() // create
        server.takeRequest() // verify GET
    }

    @Test
    fun kutPodSendsBearerTokenPodcast2AssetsAndPreservesLocalFilesOnError() = runTest {
        val audio = File(tempFolder.root, "ep_enhanced.mp3").apply { writeBytes(ByteArray(32) { 2 }) }
        val transcript = File(tempFolder.root, "ep_enhanced.vtt").apply {
            writeText("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHi\n")
        }
        val dest = KutPodDestination(server.url("").toString(), bearerToken = "tok-abc")

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"kp-7"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"kp-7"}"""))
        val okResult = dest.upload(
            EpisodeUploadRequest(
                audioFile = audio,
                title = "KutPod Ep",
                author = "Host",
                transcriptFile = transcript,
                publishImmediately = false,
            ),
        )
        assertEquals(UploadResult.Success("kp-7", published = false), okResult)

        val req = server.takeRequest()
        assertEquals("/api/episodes", req.path)
        assertEquals("Bearer tok-abc", req.getHeader("Authorization"))
        val bodyText = req.body.readUtf8()
        assertTrue(bodyText.contains("draft"))
        assertTrue(bodyText.contains("transcript"))
        assertTrue(bodyText.contains("Host"))
        val verifyReq = server.takeRequest()
        assertEquals("GET", verifyReq.method)
        assertEquals("/api/episodes/kp-7", verifyReq.path)

        // Failure leaves local files intact.
        server.enqueue(MockResponse().setResponseCode(401))
        val err = dest.upload(EpisodeUploadRequest(audioFile = audio, title = "Fail"))
        assertTrue(err is UploadResult.Failure)
        assertEquals(401, (err as UploadResult.Failure).httpCode)
        assertTrue(audio.exists())
        assertTrue(transcript.exists())
    }

    @Test
    fun testConnectionChecksExpectedEndpointsAndAuth() = runTest {
        val baseUrl = server.url("").toString()

        server.enqueue(MockResponse().setResponseCode(200))
        val cpWithPodcast = CastopodDestination(baseUrl, podcastId = "42", username = "alice", password = "pw")
        assertTrue(cpWithPodcast.testConnection() is ConnectionTestResult.Success)
        val cpReq1 = server.takeRequest()
        assertEquals("GET", cpReq1.method)
        assertEquals("/api/rest/v1/podcasts/42", cpReq1.path)
        assertTrue(cpReq1.getHeader("Authorization")!!.startsWith("Basic "))

        server.enqueue(MockResponse().setResponseCode(401))
        val cpNoPodcast = CastopodDestination(baseUrl, podcastId = "", username = "alice", password = "bad")
        val cpFail = cpNoPodcast.testConnection()
        assertTrue(cpFail is ConnectionTestResult.Failure)
        assertEquals(401, (cpFail as ConnectionTestResult.Failure).httpCode)
        assertEquals("/api/rest/v1/episodes", server.takeRequest().path)

        server.enqueue(MockResponse().setResponseCode(200))
        val kp = KutPodDestination(baseUrl, bearerToken = "tok-xyz")
        assertTrue(kp.testConnection() is ConnectionTestResult.Success)
        val kpReq = server.takeRequest()
        assertEquals("GET", kpReq.method)
        assertEquals("/api/episodes", kpReq.path)
        assertEquals("Bearer tok-xyz", kpReq.getHeader("Authorization"))
    }
}
