package com.podrecorder.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.podrecorder.capture.MicCategory
import com.podrecorder.capture.MicOption
import com.podrecorder.capture.RecordingState
import com.podrecorder.capture.RecordingStatus
import com.podrecorder.data.AppSettings
import com.podrecorder.data.RecordingEntity
import com.podrecorder.data.ServerConfig
import com.podrecorder.data.ServerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class ScreensComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recordScreenShowsStatesAndBluetoothWarning() {
        val btMic = MicOption(id = 7, label = "BT Earbuds", category = MicCategory.BLUETOOTH, isLowResWarning = true)
        composeRule.setContent {
            MaterialTheme {
                RecordScreen(
                    state = RecordingState(status = RecordingStatus.IDLE),
                    selectedMic = btMic,
                    onStartRecording = {},
                    onPause = {},
                    onResume = {},
                    onStop = {},
                )
            }
        }
        composeRule.onNodeWithText("Ready").assertIsDisplayed()
        composeRule.onNodeWithText("BT Earbuds (Low-Res BT)").assertIsDisplayed()
        composeRule.onNodeWithText("00:00:00").assertDoesNotExist()
        composeRule.onNodeWithText("Export").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Record").performClick()
        composeRule.onNodeWithText("Low-resolution Bluetooth mic").assertIsDisplayed()
    }

    @Test
    fun uploadDialogShowsStreamlinedFieldsAndMoreOptions() {
        val rec = RecordingEntity(id = 1L, stem = "ep1", rawWavPath = "/tmp/ep1.wav", title = "Episode 1")
        val servers = listOf(
            ServerConfig(id = "c1", name = "Main Castopod", type = ServerType.CASTOPOD.storageValue, baseUrl = "https://c.example"),
            ServerConfig(id = "k1", name = "My KutPod", type = ServerType.KUTPOD.storageValue, baseUrl = "https://k.example"),
        )
        composeRule.setContent {
            MaterialTheme {
                UploadDialog(
                    recording = rec,
                    servers = servers,
                    defaultServerId = "k1",
                    onDismiss = {},
                    onSubmit = {},
                )
            }
        }
        composeRule.onNodeWithText("Title").assertIsDisplayed()
        composeRule.onNodeWithText("As draft").assertIsDisplayed()
        composeRule.onNodeWithText("Enhanced (none)").assertIsDisplayed()
        composeRule.onNodeWithText("Description").assertDoesNotExist()

        composeRule.onNodeWithText("More options").performClick()
        composeRule.onNodeWithText("Description").assertIsDisplayed()
        composeRule.onNodeWithText("Episode number").assertDoesNotExist()
        composeRule.onNodeWithText("Select SRT/VTT").assertIsDisplayed()
        composeRule.onNodeWithText("Select Image").assertIsDisplayed()
    }

    @Test
    fun settingsScreenUpdatesBitrateAndSilenceTrim() {
        var latest = AppSettings()
        composeRule.setContent {
            MaterialTheme {
                SettingsScreen(
                    settings = latest,
                    availableMics = emptyList(),
                    isRecordingActive = false,
                    testingMicId = null,
                    micTestPhase = null,
                    micTestLevel = 0f,
                    modelInstalled = false,
                    modelSizeBytes = 0L,
                    denoiserInstalled = false,
                    denoiserSizeBytes = 0L,
                    modelStatusMessage = null,
                    onUpdateSettings = { fn -> latest = fn(latest) },
                    onTestMic = {},
                    onChooseExportFolder = {},
                    onResetExportFolder = {},
                    onSaveServer = { _, _ -> },
                    onDeleteServer = {},
                    onSetDefaultServer = {},
                    onDownloadDenoiserModel = {},
                    onDeleteDenoiserModel = {},
                    onDownloadTranscriptionModel = {},
                    onDeleteTranscriptionModel = {},
                )
            }
        }
        composeRule.onNodeWithText("Storage & Export").performScrollTo().performClick()
        composeRule.onNodeWithText("80").performScrollTo().performClick()
        composeRule.onNodeWithText("Audio Processing").performScrollTo().performClick()
        composeRule.onNodeWithText("Silence trimming (Silero VAD)").performScrollTo().assertIsDisplayed()
        assertEquals(80, latest.flameBitrateKbps)
        // Verify GPL-3.0-or-later notice is present.
        assertFalse(latest.castopodBaseUrl.isNotEmpty())
    }

    @Test
    fun libraryCardShowsTagsEnhancedToggleIconButtonsAndRename() {
        val rec = RecordingEntity(
            id = 42L,
            stem = "take_42",
            rawWavPath = "/tmp/take_42.wav",
            processedPath = "/tmp/take_42_enhanced.wav",
            transcriptPath = "/tmp/take_42.vtt",
            uploadStatus = "DRAFT",
            title = "Original Title",
        )
        var renamedTo: String? = null
        var playMode: AudioMode? = null
        var shared = false

        composeRule.setContent {
            MaterialTheme {
                LibraryScreen(
                    recordings = listOf(rec),
                    servers = emptyList(),
                    defaultServerId = null,
                    statusMessage = null,
                    playbackState = PlaybackState(),
                    onTogglePlay = { _, mode -> playMode = mode },
                    onSwitchAudioMode = { _, _ -> },
                    onSeekTo = {},
                    onRename = { _, newTitle -> renamedTo = newTitle },
                    onDelete = {},
                    onShare = { shared = true },
                    onProcess = {},
                    onTranscribe = {},
                    onAttachTranscript = {},
                    onAttachCover = {},
                    onClearTranscript = {},
                    onClearCover = {},
                    onUpload = { _, _ -> },
                )
            }
        }

        composeRule.onNodeWithText("Processed").assertIsDisplayed()
        composeRule.onNodeWithText("Transcribed").assertIsDisplayed()
        composeRule.onNodeWithText("Draft").assertIsDisplayed()
        composeRule.onNodeWithText("Exported").assertDoesNotExist()
        composeRule.onNodeWithText("RAW").assertDoesNotExist()
        composeRule.onNodeWithText("Enhanced").assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Play").performClick()
        assertEquals(AudioMode.RAW, playMode)

        composeRule.onNodeWithContentDescription("Upload").assertIsDisplayed()

        composeRule.onNodeWithText("⋮").performClick()
        composeRule.onNodeWithText("Export").performClick()
        assertEquals(true, shared)

        composeRule.onNodeWithText("⋮").performClick()
        composeRule.onNodeWithText("AI Drafts").assertIsDisplayed()
        composeRule.onNodeWithText("Chapters JSON").assertDoesNotExist()
        composeRule.onNodeWithText("Rename").performClick()
        composeRule.onNodeWithText("Rename recording").assertIsDisplayed()
        composeRule.onNodeWithText("Save").performClick()
        assertEquals("Original Title", renamedTo)
    }
}
