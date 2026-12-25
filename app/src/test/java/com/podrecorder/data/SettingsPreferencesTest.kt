package com.podrecorder.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsPreferencesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roundTripsSettingsAndContainsNoSecretKeys() = runTest {
        val storeFile = File(tempFolder.root, "settings.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { storeFile }
        val prefs = SettingsPreferences(dataStore)

        val defaults = prefs.settings.first()
        assertEquals("FLAME_MP3", defaults.exportFormat)
        assertEquals(128, defaults.flameBitrateKbps)
        assertFalse(defaults.enableSilenceTrim)
        assertFalse(defaults.enableDenoiser)
        assertEquals(VuMeterMode.OFF.storageValue, defaults.vuMeterMode)
        assertTrue(defaults.allowScreenOffRecording)
        assertFalse(defaults.keepScreenOnWhileRecording)
        assertFalse(defaults.autoTranscribeAfterProcessing)
        assertEquals("auto", defaults.transcriptionLanguage)
        assertEquals(TranscriptFormatMode.VTT.storageValue, defaults.transcriptFormatMode)
        assertFalse(defaults.enableAiCoreCleanup)
        assertTrue(defaults.servers.isEmpty())

        val castopod = ServerConfig(
            id = "srv-1",
            name = "My Castopod",
            type = ServerType.CASTOPOD.storageValue,
            baseUrl = "https://pod.example.com",
            podcastId = "42",
        )
        val kutpod = ServerConfig(
            id = "srv-2",
            name = "My KutPod",
            type = ServerType.KUTPOD.storageValue,
            baseUrl = "https://kut.example.com",
        )

        prefs.update {
            it.copy(
                flameBitrateKbps = 80,
                enableSilenceTrim = true,
                preferredMicId = "usb-mic-1",
                vuMeterMode = VuMeterMode.ANALOG.storageValue,
                allowScreenOffRecording = false,
                keepScreenOnWhileRecording = true,
                autoTranscribeAfterProcessing = true,
                transcriptionLanguage = "es",
                transcriptFormatMode = TranscriptFormatMode.BOTH.storageValue,
                enableAiCoreCleanup = true,
                servers = listOf(castopod, kutpod),
                defaultServerId = kutpod.id,
                castopodBaseUrl = "https://pod.example.com",
            )
        }

        val updated = prefs.settings.first()
        assertEquals(80, updated.flameBitrateKbps)
        assertTrue(updated.enableSilenceTrim)
        assertEquals("usb-mic-1", updated.preferredMicId)
        assertEquals(VuMeterMode.ANALOG.storageValue, updated.vuMeterMode)
        assertFalse(updated.allowScreenOffRecording)
        assertTrue(updated.keepScreenOnWhileRecording)
        assertTrue(updated.autoTranscribeAfterProcessing)
        assertEquals("es", updated.transcriptionLanguage)
        assertEquals(TranscriptFormatMode.BOTH.storageValue, updated.transcriptFormatMode)
        assertEquals(TranscriptFormatMode.BOTH, TranscriptFormatMode.fromStorage(updated.transcriptFormatMode))
        assertEquals(TranscriptFormatMode.VTT, TranscriptFormatMode.fromStorage("unknown"))
        assertTrue(updated.enableAiCoreCleanup)
        assertEquals(2, updated.servers.size)
        assertEquals("My KutPod", updated.servers[1].name)
        assertEquals(ServerType.KUTPOD, updated.servers[1].serverType)
        assertEquals("srv-2", updated.defaultServerId)
        assertEquals("https://pod.example.com", updated.castopodBaseUrl)

        val forbidden = setOf("password", "token", "secret", "username")
        for (key in SettingsPreferences.Keys.allNames) {
            assertFalse("Unexpected secret key in DataStore: $key", forbidden.any { key.contains(it, ignoreCase = true) })
        }
    }
}
