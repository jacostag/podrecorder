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
        assertFalse(dest.supportedFields.contains(PodcastField.CHAPTERS_JSON))

        // Immediate publish calls /publish after creating the episode.
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"100"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val pubResult = dest.upload(
            EpisodeUploadRequest(audioFile = audio, title = "Ep 2", publishImmediately = true),
        )
        assertEquals(UploadResult.Success("100", published = true), pubResult)
        server.takeRequest() // create
        val pubReq = server.takeRequest()
        assertEquals("/api/rest/v1/episodes/100/publish", pubReq.path)
    }

    @Test
    fun kutPodSendsBearerTokenPodcast2AssetsAndPreservesLocalFilesOnError() = runTest {
        val audio = File(tempFolder.root, "ep_enhanced.mp3").apply { writeBytes(ByteArray(32) { 2 }) }
        val chapters = File(tempFolder.root, "ep_chapters.json").apply {
            writeText("""{"version":"1.2.0","chapters":[{"startTime":0,"title":"Intro"}]}""")
        }
        val transcript = File(tempFolder.root, "ep_enhanced.vtt").apply {
            writeText("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHi\n")
        }
        val dest = KutPodDestination(server.url("").toString(), bearerToken = "tok-abc")

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"kp-7"}"""))
        val okResult = dest.upload(
            EpisodeUploadRequest(
                audioFile = audio,
                title = "KutPod Ep",
                author = "Host",
                chaptersJson = chapters,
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
        assertTrue(bodyText.contains("chapters"))
        assertTrue(bodyText.contains("transcript"))
        assertTrue(bodyText.contains("Host"))

        // Failure leaves local files intact.
        server.enqueue(MockResponse().setResponseCode(401))
        val err = dest.upload(EpisodeUploadRequest(audioFile = audio, title = "Fail"))
        assertTrue(err is UploadResult.Failure)
        assertEquals(401, (err as UploadResult.Failure).httpCode)
        assertTrue(audio.exists())
        assertTrue(chapters.exists())
        assertTrue(transcript.exists())
    }
}
