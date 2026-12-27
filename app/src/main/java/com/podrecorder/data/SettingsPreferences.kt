package com.podrecorder.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

enum class VuMeterMode(val storageValue: String, val label: String) {
    OFF("OFF", "Off"),
    ANALOG("ANALOG", "Analog VU"),
    LED_BAR("LED_BAR", "LED Bar"),
    ;

    companion object {
        fun fromStorage(value: String?): VuMeterMode =
            entries.firstOrNull { it.storageValue == value } ?: OFF
    }
}

enum class TranscriptFormatMode(val storageValue: String, val label: String) {
    VTT("VTT", "VTT"),
    SRT("SRT", "SRT"),
    BOTH("BOTH", "Both (VTT + SRT)"),
    ;

    companion object {
        fun fromStorage(value: String?): TranscriptFormatMode =
            entries.firstOrNull { it.storageValue == value } ?: VTT
    }
}

enum class ServerType(val storageValue: String, val label: String) {
    CASTOPOD("castopod", "Castopod"),
    KUTPOD("kutpod", "KutPod"),
    ;

    companion object {
        fun fromStorage(value: String?): ServerType =
            entries.firstOrNull { it.storageValue == value } ?: CASTOPOD
    }
}

data class ServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: String = ServerType.CASTOPOD.storageValue,
    val baseUrl: String,
    val podcastId: String = "",
) {
    val serverType: ServerType get() = ServerType.fromStorage(type)
}

/** Non-secret user preferences. Credentials belong exclusively in [CredentialStore]. */
data class AppSettings(
    val exportFormat: String = "FLAME_MP3",
    val flameBitrateKbps: Int = 128,
    val preferredMicId: String? = null,
    val vuMeterMode: String = VuMeterMode.OFF.storageValue,
    val allowScreenOffRecording: Boolean = true,
    val keepScreenOnWhileRecording: Boolean = false,
    val enableHighPass: Boolean = true,
    val enableDenoiser: Boolean = false,
    val enableVoiceEq: Boolean = true,
    val enableDeEsser: Boolean = false,
    val enableSpeechLeveler: Boolean = false,
    val enableCompressor: Boolean = true,
    val enableLoudnessNorm: Boolean = true,
    val targetLufs: Int = -19,
    val enableLimiter: Boolean = true,
    val enableSilenceTrim: Boolean = false,
    val transcriptionModelId: String? = null,
    val autoTranscribeAfterProcessing: Boolean = false,
    val transcriptionLanguage: String = "auto",
    val transcriptFormatMode: String = TranscriptFormatMode.VTT.storageValue,
    val enableAiCoreCleanup: Boolean = false,
    val servers: List<ServerConfig> = emptyList(),
    val defaultServerId: String? = null,
    val castopodBaseUrl: String = "",
    val castopodPodcastId: String = "",
    val kutpodBaseUrl: String = "",
    val exportFolderUri: String? = null,
    val swipeHintDismissed: Boolean = false,
)

class SettingsPreferences(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.settingsDataStore)

    val settings: Flow<AppSettings> = dataStore.data.map { prefs -> readFrom(prefs) }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { prefs ->
            val next = transform(readFrom(prefs))
            prefs[Keys.EXPORT_FORMAT] = next.exportFormat
            prefs[Keys.FLAME_BITRATE_KBPS] = next.flameBitrateKbps
            if (next.preferredMicId != null) prefs[Keys.PREFERRED_MIC_ID] = next.preferredMicId
            else prefs.remove(Keys.PREFERRED_MIC_ID)
            prefs[Keys.VU_METER_MODE] = next.vuMeterMode
            prefs[Keys.ALLOW_SCREEN_OFF_RECORDING] = next.allowScreenOffRecording
            prefs[Keys.KEEP_SCREEN_ON_WHILE_RECORDING] = next.keepScreenOnWhileRecording
            prefs[Keys.ENABLE_HIGH_PASS] = next.enableHighPass
            prefs[Keys.ENABLE_DENOISER] = next.enableDenoiser
            prefs[Keys.ENABLE_VOICE_EQ] = next.enableVoiceEq
            prefs[Keys.ENABLE_DE_ESSER] = next.enableDeEsser
            prefs[Keys.ENABLE_SPEECH_LEVELER] = next.enableSpeechLeveler
            prefs[Keys.ENABLE_COMPRESSOR] = next.enableCompressor
            prefs[Keys.ENABLE_LOUDNESS_NORM] = next.enableLoudnessNorm
            prefs[Keys.TARGET_LUFS] = next.targetLufs
            prefs[Keys.ENABLE_LIMITER] = next.enableLimiter
            prefs[Keys.ENABLE_SILENCE_TRIM] = next.enableSilenceTrim
            if (next.transcriptionModelId != null) prefs[Keys.TRANSCRIPTION_MODEL_ID] = next.transcriptionModelId
            else prefs.remove(Keys.TRANSCRIPTION_MODEL_ID)
            prefs[Keys.AUTO_TRANSCRIBE_AFTER_PROCESSING] = next.autoTranscribeAfterProcessing
            prefs[Keys.TRANSCRIPTION_LANGUAGE] = next.transcriptionLanguage
            prefs[Keys.TRANSCRIPT_FORMAT_MODE] = next.transcriptFormatMode
            prefs[Keys.ENABLE_AICORE_CLEANUP] = next.enableAiCoreCleanup
            prefs[Keys.SERVERS_JSON] = encodeServers(next.servers)
            if (next.defaultServerId != null) prefs[Keys.DEFAULT_SERVER_ID] = next.defaultServerId
            else prefs.remove(Keys.DEFAULT_SERVER_ID)
            prefs[Keys.CASTOPOD_BASE_URL] = next.castopodBaseUrl
            prefs[Keys.CASTOPOD_PODCAST_ID] = next.castopodPodcastId
            prefs[Keys.KUTPOD_BASE_URL] = next.kutpodBaseUrl
            if (next.exportFolderUri != null) prefs[Keys.EXPORT_FOLDER_URI] = next.exportFolderUri
            else prefs.remove(Keys.EXPORT_FOLDER_URI)
            prefs[Keys.SWIPE_HINT_DISMISSED] = next.swipeHintDismissed
        }
    }

    private fun readFrom(prefs: Preferences): AppSettings = AppSettings(
        exportFormat = prefs[Keys.EXPORT_FORMAT] ?: "FLAME_MP3",
        flameBitrateKbps = prefs[Keys.FLAME_BITRATE_KBPS] ?: 128,
        preferredMicId = prefs[Keys.PREFERRED_MIC_ID],
        vuMeterMode = prefs[Keys.VU_METER_MODE] ?: VuMeterMode.OFF.storageValue,
        allowScreenOffRecording = prefs[Keys.ALLOW_SCREEN_OFF_RECORDING] ?: true,
        keepScreenOnWhileRecording = prefs[Keys.KEEP_SCREEN_ON_WHILE_RECORDING] ?: false,
        enableHighPass = prefs[Keys.ENABLE_HIGH_PASS] ?: true,
        enableDenoiser = prefs[Keys.ENABLE_DENOISER] ?: false,
        enableVoiceEq = prefs[Keys.ENABLE_VOICE_EQ] ?: true,
        enableDeEsser = prefs[Keys.ENABLE_DE_ESSER] ?: false,
        enableSpeechLeveler = prefs[Keys.ENABLE_SPEECH_LEVELER] ?: false,
        enableCompressor = prefs[Keys.ENABLE_COMPRESSOR] ?: true,
        enableLoudnessNorm = prefs[Keys.ENABLE_LOUDNESS_NORM] ?: true,
        targetLufs = prefs[Keys.TARGET_LUFS] ?: -19,
        enableLimiter = prefs[Keys.ENABLE_LIMITER] ?: true,
        enableSilenceTrim = prefs[Keys.ENABLE_SILENCE_TRIM] ?: false,
        transcriptionModelId = prefs[Keys.TRANSCRIPTION_MODEL_ID],
        autoTranscribeAfterProcessing = prefs[Keys.AUTO_TRANSCRIBE_AFTER_PROCESSING] ?: false,
        transcriptionLanguage = prefs[Keys.TRANSCRIPTION_LANGUAGE] ?: "auto",
        transcriptFormatMode = prefs[Keys.TRANSCRIPT_FORMAT_MODE] ?: TranscriptFormatMode.VTT.storageValue,
        enableAiCoreCleanup = prefs[Keys.ENABLE_AICORE_CLEANUP] ?: false,
        servers = decodeServers(prefs[Keys.SERVERS_JSON]),
        defaultServerId = prefs[Keys.DEFAULT_SERVER_ID],
        castopodBaseUrl = prefs[Keys.CASTOPOD_BASE_URL] ?: "",
        castopodPodcastId = prefs[Keys.CASTOPOD_PODCAST_ID] ?: "",
        kutpodBaseUrl = prefs[Keys.KUTPOD_BASE_URL] ?: "",
        exportFolderUri = prefs[Keys.EXPORT_FOLDER_URI],
        swipeHintDismissed = prefs[Keys.SWIPE_HINT_DISMISSED] ?: false,
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun encodeServers(servers: List<ServerConfig>): String = buildJsonArray {
            servers.forEach { s ->
                add(
                    buildJsonObject {
                        put("id", s.id)
                        put("name", s.name)
                        put("type", s.type)
                        put("baseUrl", s.baseUrl)
                        put("podcastId", s.podcastId)
                    },
                )
            }
        }.toString()

        fun decodeServers(raw: String?): List<ServerConfig> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                json.parseToJsonElement(raw).jsonArray.map { el ->
                    val obj = el.jsonObject
                    ServerConfig(
                        id = obj["id"]?.jsonPrimitive?.content.orEmpty().ifBlank { UUID.randomUUID().toString() },
                        name = obj["name"]?.jsonPrimitive?.content.orEmpty(),
                        type = obj["type"]?.jsonPrimitive?.content ?: ServerType.CASTOPOD.storageValue,
                        baseUrl = obj["baseUrl"]?.jsonPrimitive?.content.orEmpty(),
                        podcastId = obj["podcastId"]?.jsonPrimitive?.content.orEmpty(),
                    )
                }
            }.getOrDefault(emptyList())
        }
    }

    object Keys {
        val EXPORT_FORMAT = stringPreferencesKey("export_format")
        val FLAME_BITRATE_KBPS = intPreferencesKey("flame_bitrate_kbps")
        val PREFERRED_MIC_ID = stringPreferencesKey("preferred_mic_id")
        val VU_METER_MODE = stringPreferencesKey("vu_meter_mode")
        val ALLOW_SCREEN_OFF_RECORDING = booleanPreferencesKey("allow_screen_off_recording")
        val KEEP_SCREEN_ON_WHILE_RECORDING = booleanPreferencesKey("keep_screen_on_while_recording")
        val ENABLE_HIGH_PASS = booleanPreferencesKey("enable_high_pass")
        val ENABLE_DENOISER = booleanPreferencesKey("enable_denoiser")
        val ENABLE_VOICE_EQ = booleanPreferencesKey("enable_voice_eq")
        val ENABLE_DE_ESSER = booleanPreferencesKey("enable_de_esser")
        val ENABLE_SPEECH_LEVELER = booleanPreferencesKey("enable_speech_leveler")
        val ENABLE_COMPRESSOR = booleanPreferencesKey("enable_compressor")
        val ENABLE_LOUDNESS_NORM = booleanPreferencesKey("enable_loudness_norm")
        val TARGET_LUFS = intPreferencesKey("target_lufs")
        val ENABLE_LIMITER = booleanPreferencesKey("enable_limiter")
        val ENABLE_SILENCE_TRIM = booleanPreferencesKey("enable_silence_trim")
        val TRANSCRIPTION_MODEL_ID = stringPreferencesKey("transcription_model_id")
        val AUTO_TRANSCRIBE_AFTER_PROCESSING = booleanPreferencesKey("auto_transcribe_after_processing")
        val TRANSCRIPTION_LANGUAGE = stringPreferencesKey("transcription_language")
        val TRANSCRIPT_FORMAT_MODE = stringPreferencesKey("transcript_format_mode")
        val ENABLE_AICORE_CLEANUP = booleanPreferencesKey("enable_aicore_cleanup")
        val SERVERS_JSON = stringPreferencesKey("servers_json")
        val DEFAULT_SERVER_ID = stringPreferencesKey("default_server_id")
        val CASTOPOD_BASE_URL = stringPreferencesKey("castopod_base_url")
        val CASTOPOD_PODCAST_ID = stringPreferencesKey("castopod_podcast_id")
        val KUTPOD_BASE_URL = stringPreferencesKey("kutpod_base_url")
        val EXPORT_FOLDER_URI = stringPreferencesKey("export_folder_uri")
        val SWIPE_HINT_DISMISSED = booleanPreferencesKey("swipe_hint_dismissed")

        val allNames: Set<String> = setOf(
            EXPORT_FORMAT, FLAME_BITRATE_KBPS, PREFERRED_MIC_ID,
            VU_METER_MODE, ALLOW_SCREEN_OFF_RECORDING, KEEP_SCREEN_ON_WHILE_RECORDING,
            ENABLE_HIGH_PASS, ENABLE_DENOISER, ENABLE_VOICE_EQ, ENABLE_DE_ESSER, ENABLE_SPEECH_LEVELER, ENABLE_COMPRESSOR,
            ENABLE_LOUDNESS_NORM, TARGET_LUFS, ENABLE_LIMITER, ENABLE_SILENCE_TRIM,
            TRANSCRIPTION_MODEL_ID, AUTO_TRANSCRIBE_AFTER_PROCESSING,
            TRANSCRIPTION_LANGUAGE, TRANSCRIPT_FORMAT_MODE, ENABLE_AICORE_CLEANUP,
            SERVERS_JSON, DEFAULT_SERVER_ID,
            CASTOPOD_BASE_URL, CASTOPOD_PODCAST_ID,
            KUTPOD_BASE_URL, EXPORT_FOLDER_URI, SWIPE_HINT_DISMISSED,
        ).map { it.name }.toSet()
    }
}
