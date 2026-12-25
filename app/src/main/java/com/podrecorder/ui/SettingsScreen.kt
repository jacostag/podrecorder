package com.podrecorder.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.podrecorder.capture.MicOption
import com.podrecorder.capture.MicTestPhase
import com.podrecorder.data.AppSettings
import com.podrecorder.data.ServerConfig
import com.podrecorder.data.ServerType
import com.podrecorder.data.TranscriptFormatMode
import com.podrecorder.data.VuMeterMode
import com.podrecorder.transcription.WhisperModelPreset
import com.podrecorder.ui.theme.GoszColors

data class ServerCredentialsInput(
    val username: String = "",
    val password: String = "",
    val bearerToken: String = "",
)

@Composable
fun SettingsScreen(
    settings: AppSettings,
    availableMics: List<MicOption>,
    isRecordingActive: Boolean,
    testingMicId: Int?,
    micTestPhase: MicTestPhase?,
    micTestLevel: Float,
    modelInstalled: Boolean,
    modelSizeBytes: Long,
    denoiserInstalled: Boolean,
    denoiserSizeBytes: Long,
    modelStatusMessage: String?,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onTestMic: (MicOption) -> Unit,
    onChooseExportFolder: () -> Unit,
    onResetExportFolder: () -> Unit,
    onSaveServer: (ServerConfig, ServerCredentialsInput) -> Unit,
    onDeleteServer: (ServerConfig) -> Unit,
    onSetDefaultServer: (String) -> Unit,
    onDownloadDenoiserModel: (url: String) -> Unit,
    onCheckDenoiserModel: () -> Unit = {},
    onDeleteDenoiserModel: () -> Unit,
    onDownloadTranscriptionModel: (url: String) -> Unit,
    onCheckTranscriptionModel: () -> Unit = {},
    onDeleteTranscriptionModel: () -> Unit,
    denoiserStatusMessage: String? = null,
    geminiNanoStatusMessage: String? = null,
    onPrepareGeminiNano: () -> Unit = {},
) {
    var editingServer by remember { mutableStateOf<ServerConfig?>(null) }
    var showServerDialog by remember { mutableStateOf(false) }
    var denoiserUrl by remember {
        mutableStateOf(com.podrecorder.processing.DeepFilterNet3ModelManager.OFFICIAL_ONNX_URL)
    }
    val selectedPreset = WhisperModelPreset.fromId(settings.transcriptionModelId)
    var whisperUrl by remember(selectedPreset) { mutableStateOf(selectedPreset.downloadUrl) }
    var expandRecording by remember { mutableStateOf(true) }
    var expandProcessing by remember { mutableStateOf(false) }
    var expandTranscription by remember { mutableStateOf(false) }
    var expandStorage by remember { mutableStateOf(false) }
    var expandServers by remember { mutableStateOf(false) }
    var expandAbout by remember { mutableStateOf(false) }

    val blueChipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = GoszColors.HeritageBlue.copy(alpha = 0.22f),
        selectedLabelColor = GoszColors.HeritageBlue,
    )
    val blueOutline = BorderStroke(1.dp, GoszColors.HeritageBlue.copy(alpha = 0.7f))
    val blueButtonColors = ButtonDefaults.outlinedButtonColors(contentColor = GoszColors.HeritageBlue)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, color = GoszColors.HeritageBlue)

        CollapsibleSectionCard(
            title = "Recording & Mic",
            expanded = expandRecording,
            onToggle = { expandRecording = !expandRecording },
        ) {
            Text("Microphone", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
            availableMics.forEach { mic ->
                val label = if (mic.isLowResWarning) "${mic.label} (Low-Res BT)" else mic.label
                val isTestingThis = testingMicId == mic.id
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = settings.preferredMicId == mic.id.toString(),
                            onClick = { onUpdateSettings { it.copy(preferredMicId = mic.id.toString()) } },
                            label = { Text(label) },
                            colors = blueChipColors,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { onTestMic(mic) },
                            enabled = !isRecordingActive,
                            border = blueOutline,
                            colors = blueButtonColors,
                            modifier = Modifier.padding(start = 8.dp),
                        ) {
                            Text(
                                when {
                                    !isTestingThis -> "Test"
                                    micTestPhase == MicTestPhase.PLAYING -> "Playing..."
                                    else -> "Stop"
                                },
                            )
                        }
                    }
                    if (isTestingThis) {
                        LinearProgressIndicator(
                            progress = { micTestLevel.coerceIn(0f, 1f) },
                            color = GoszColors.HeritageBlue,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                        )
                    }
                }
            }
            Text("VU Meter", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VuMeterMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.vuMeterMode == mode.storageValue,
                        onClick = { onUpdateSettings { it.copy(vuMeterMode = mode.storageValue) } },
                        label = { Text(mode.label) },
                        colors = blueChipColors,
                    )
                }
            }
            Text(
                text = "Analog VU calibrated to 0 VU = -14 dBFS; LED Bar shows -60..0 dBFS with 1.5s peak hold.",
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.CoolAsh,
            )
            ToggleRow("Record with screen off", settings.allowScreenOffRecording) { v ->
                onUpdateSettings { it.copy(allowScreenOffRecording = v) }
            }
            ToggleRow("Keep screen on while recording", settings.keepScreenOnWhileRecording) { v ->
                onUpdateSettings { it.copy(keepScreenOnWhileRecording = v) }
            }
        }

        CollapsibleSectionCard(
            title = "Audio Processing",
            expanded = expandProcessing,
            onToggle = { expandProcessing = !expandProcessing },
        ) {
            ToggleRow("High-pass filter (80 Hz)", settings.enableHighPass) { v ->
                onUpdateSettings { it.copy(enableHighPass = v) }
            }
            ToggleRow("Broadcast Voice EQ (-2 dB mud / +1.5 dB presence)", settings.enableVoiceEq) { v ->
                onUpdateSettings { it.copy(enableVoiceEq = v) }
            }
            ToggleRow("Compressor", settings.enableCompressor) { v ->
                onUpdateSettings { it.copy(enableCompressor = v) }
            }
            ToggleRow("Loudness normalization (LUFS)", settings.enableLoudnessNorm) { v ->
                onUpdateSettings { it.copy(enableLoudnessNorm = v) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(-19, -16).forEach { lufs ->
                    FilterChip(
                        selected = settings.targetLufs == lufs,
                        onClick = { onUpdateSettings { it.copy(targetLufs = lufs) } },
                        label = { Text("$lufs LUFS") },
                        colors = blueChipColors,
                    )
                }
            }
            ToggleRow("True-peak limiter (-2.0 dBTP)", settings.enableLimiter) { v ->
                onUpdateSettings { it.copy(enableLimiter = v) }
            }
            ToggleRow("Silence trimming (Silero VAD)", settings.enableSilenceTrim) { v ->
                onUpdateSettings { it.copy(enableSilenceTrim = v) }
            }
            ToggleRow("AI Speech Enhancement (DeepFilterNet3) *", settings.enableDenoiser) { v ->
                onUpdateSettings { it.copy(enableDenoiser = v) }
            }
            ToggleRow("De-esser (7 kHz split-band) *", settings.enableDeEsser) { v ->
                onUpdateSettings { it.copy(enableDeEsser = v) }
            }
            Text(
                text = "* Recommended to keep off unless there is heavy background noise.",
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.ElectricViolet,
            )

            HorizontalDivider(color = GoszColors.MutedSteel)
            Text("DeepFilterNet3 Model", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
            Text(
                text = if (denoiserInstalled) {
                    "Installed (${denoiserSizeBytes / (1024 * 1024)} MB)"
                } else {
                    "Not installed (optional — pass-through until downloaded)"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (denoiserInstalled) GoszColors.ElectricViolet else GoszColors.CoolAsh,
            )
            if (denoiserInstalled) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onCheckDenoiserModel,
                        border = blueOutline,
                        colors = blueButtonColors,
                    ) { Text("Check") }
                    IconButton(
                        onClick = onDeleteDenoiserModel,
                        modifier = Modifier.semantics { contentDescription = "Delete denoiser" },
                    ) { TrashIcon(tint = GoszColors.OnAirCrimson) }
                }
            } else {
                OutlinedTextField(
                    value = denoiserUrl,
                    onValueChange = { denoiserUrl = it },
                    label = { Text("DeepFilterNet3 ONNX (.tar.gz) URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = { onDownloadDenoiserModel(denoiserUrl.trim()) },
                    enabled = denoiserUrl.isNotBlank(),
                    border = blueOutline,
                    colors = blueButtonColors,
                ) { Text("Download Denoiser") }
            }
            denoiserStatusMessage?.let { msg ->
                Text(text = msg, style = MaterialTheme.typography.bodySmall, color = GoszColors.AcidLime)
            }
        }

        CollapsibleSectionCard(
            title = "Transcription & AI Models",
            expanded = expandTranscription,
            onToggle = { expandTranscription = !expandTranscription },
        ) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WhisperModelPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = selectedPreset == preset,
                        onClick = { onUpdateSettings { it.copy(transcriptionModelId = preset.id) } },
                        colors = blueChipColors,
                        label = {
                            Text(
                                when (preset) {
                                    WhisperModelPreset.TINY_INT8 -> "Tiny (~${preset.approxSizeMb} MB)"
                                    WhisperModelPreset.BASE_INT8 -> "Base (~${preset.approxSizeMb} MB)"
                                    WhisperModelPreset.SMALL_INT8 -> "Small ES/multi (~${preset.approxSizeMb} MB)"
                                },
                            )
                        },
                    )
                }
            }
            Text(
                text = "All Whisper presets are multilingual and support Spanish when Language is set to ES or Auto.",
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.CoolAsh,
            )
            Text(
                text = if (modelInstalled) {
                    "${selectedPreset.label}: Installed (${modelSizeBytes / (1024 * 1024)} MB)"
                } else {
                    "${selectedPreset.label}: Not installed (optional — manual SRT/VTT still works)"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (modelInstalled) GoszColors.ElectricViolet else GoszColors.CoolAsh,
            )
            if (modelInstalled) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onCheckTranscriptionModel,
                        border = blueOutline,
                        colors = blueButtonColors,
                    ) { Text("Check") }
                    IconButton(
                        onClick = onDeleteTranscriptionModel,
                        modifier = Modifier.semantics { contentDescription = "Delete model" },
                    ) { TrashIcon(tint = GoszColors.OnAirCrimson) }
                }
            } else {
                OutlinedTextField(
                    value = whisperUrl,
                    onValueChange = { whisperUrl = it },
                    label = { Text("Sherpa-ONNX Whisper URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = { onDownloadTranscriptionModel(whisperUrl.trim()) },
                    enabled = whisperUrl.isNotBlank(),
                    border = blueOutline,
                    colors = blueButtonColors,
                ) { Text("Download Model") }
            }
            modelStatusMessage?.let { msg ->
                Text(text = msg, style = MaterialTheme.typography.bodySmall, color = GoszColors.AcidLime)
            }
            ToggleRow("Auto-transcribe after processing", settings.autoTranscribeAfterProcessing) { checked ->
                onUpdateSettings { it.copy(autoTranscribeAfterProcessing = checked) }
            }
            Text("Transcription Language", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("auto" to "Auto", "en" to "EN", "es" to "ES", "fr" to "FR", "de" to "DE", "pt" to "PT").forEach { (code, label) ->
                    FilterChip(
                        selected = settings.transcriptionLanguage == code,
                        onClick = { onUpdateSettings { it.copy(transcriptionLanguage = code) } },
                        label = { Text(label) },
                        colors = blueChipColors,
                    )
                }
            }
            Text("Transcript Format", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TranscriptFormatMode.entries.forEach { mode ->
                    FilterChip(
                        selected = TranscriptFormatMode.fromStorage(settings.transcriptFormatMode) == mode,
                        onClick = { onUpdateSettings { it.copy(transcriptFormatMode = mode.storageValue) } },
                        label = { Text(if (mode == TranscriptFormatMode.BOTH) "Both" else mode.label) },
                        colors = blueChipColors,
                    )
                }
            }
            ToggleRow("AICore post-cleanup (punctuation & summary)", settings.enableAiCoreCleanup) { checked ->
                onUpdateSettings { it.copy(enableAiCoreCleanup = checked) }
            }
            OutlinedButton(
                onClick = onPrepareGeminiNano,
                border = blueOutline,
                colors = blueButtonColors,
            ) {
                Text("Check / Download Gemini Nano")
            }
            geminiNanoStatusMessage?.let { msg ->
                Text(text = msg, style = MaterialTheme.typography.bodySmall, color = GoszColors.AcidLime)
            }
        }

        CollapsibleSectionCard(
            title = "Storage & Export",
            expanded = expandStorage,
            onToggle = { expandStorage = !expandStorage },
        ) {
            Text("Export Format", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = settings.exportFormat == "FLAME_MP3",
                    onClick = { onUpdateSettings { it.copy(exportFormat = "FLAME_MP3") } },
                    label = { Text("FLAME MP3") },
                    colors = blueChipColors,
                )
                FilterChip(
                    selected = settings.exportFormat == "WAV",
                    onClick = { onUpdateSettings { it.copy(exportFormat = "WAV") } },
                    label = { Text("Raw WAV") },
                    colors = blueChipColors,
                )
            }
            if (settings.exportFormat == "FLAME_MP3") {
                Text("FLAME Bitrate (CBR kbps)", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(64, 80, 96, 128).forEach { bitrate ->
                        FilterChip(
                            selected = settings.flameBitrateKbps == bitrate,
                            onClick = { onUpdateSettings { it.copy(flameBitrateKbps = bitrate) } },
                            label = { Text("$bitrate") },
                            colors = blueChipColors,
                        )
                    }
                }
            }
            HorizontalDivider(color = GoszColors.MutedSteel)
            Text("Export Folder", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
            Text(
                text = if (settings.exportFolderUri.isNullOrBlank()) {
                    "Default: Downloads/PodRecorder/ (raw, processed, transcripts, metadata)"
                } else {
                    "Custom folder selected (SAF synced)"
                },
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.CoolAsh,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onChooseExportFolder,
                    border = blueOutline,
                    colors = blueButtonColors,
                ) { Text("Choose Folder") }
                if (!settings.exportFolderUri.isNullOrBlank()) {
                    OutlinedButton(onClick = onResetExportFolder) { Text("Reset to Downloads") }
                }
            }
        }

        CollapsibleSectionCard(
            title = "Servers",
            expanded = expandServers,
            onToggle = { expandServers = !expandServers },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Castopod / KutPod", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
                OutlinedButton(
                    onClick = {
                        editingServer = null
                        showServerDialog = true
                    },
                    border = blueOutline,
                    colors = blueButtonColors,
                ) { Text("+ Add Server") }
            }
            if (settings.servers.isEmpty()) {
                Text(
                    text = "No servers configured. Add a Castopod or KutPod server to upload episodes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = GoszColors.CoolAsh,
                )
            } else {
                settings.servers.forEach { server ->
                    val isDefault = server.id == settings.defaultServerId
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = GoszColors.GraphiteHover),
                        border = BorderStroke(
                            1.dp,
                            if (isDefault) GoszColors.HeritageBlue else GoszColors.MutedSteel,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = isDefault,
                                    onClick = { onSetDefaultServer(server.id) },
                                    colors = RadioButtonDefaults.colors(selectedColor = GoszColors.HeritageBlue),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(server.name, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = if (isDefault) "${server.serverType.label} • Default" else server.serverType.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isDefault) GoszColors.HeritageBlue else GoszColors.CoolAsh,
                                        )
                                    }
                                    Text(server.baseUrl, style = MaterialTheme.typography.bodySmall, color = GoszColors.CoolAsh)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = {
                                        editingServer = server
                                        showServerDialog = true
                                    },
                                ) { Text("Edit", color = GoszColors.HeritageBlue) }
                                TextButton(onClick = { onDeleteServer(server) }) {
                                    Text("Delete", color = GoszColors.OnAirCrimson)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showServerDialog) {
            ServerEditorDialog(
                initial = editingServer,
                onDismiss = { showServerDialog = false },
                onSave = { config, creds ->
                    onSaveServer(config, creds)
                    showServerDialog = false
                },
            )
        }

        CollapsibleSectionCard(
            title = "About",
            expanded = expandAbout,
            onToggle = { expandAbout = !expandAbout },
        ) {
            Text(
                text = "PodRecorder is licensed under GNU GPL v3.0+ (GPL-3.0-or-later). " +
                    "Includes FLAME (LGPL-2.0+), libebur128 (MIT), ONNX Runtime (MIT), " +
                    "Silero VAD (MIT), DeepFilterNet3 (MIT/Apache-2.0), and Sherpa-ONNX (Apache-2.0). " +
                    "This app makes a best effort to stay open source and work offline, " +
                    "while trying to leverage on-device AI capabilities where available.",
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.CoolAsh,
            )
        }
    }
}

@Composable
private fun ServerEditorDialog(
    initial: ServerConfig?,
    onDismiss: () -> Unit,
    onSave: (ServerConfig, ServerCredentialsInput) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var type by remember(initial) { mutableStateOf(initial?.serverType ?: ServerType.CASTOPOD) }
    var baseUrl by remember(initial) { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var podcastId by remember(initial) { mutableStateOf(initial?.podcastId.orEmpty()) }
    var username by remember(initial) { mutableStateOf("") }
    var password by remember(initial) { mutableStateOf("") }
    var bearerToken by remember(initial) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add Server" else "Edit Server") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ServerType.entries.forEach { t ->
                        FilterChip(
                            selected = type == t,
                            onClick = { type = t },
                            label = { Text(t.label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Server URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (type == ServerType.CASTOPOD) {
                    OutlinedTextField(
                        value = podcastId,
                        onValueChange = { podcastId = it },
                        label = { Text("Podcast ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text(if (initial != null) "Username (blank = keep)" else "Basic Auth Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(if (initial != null) "Password (blank = keep)" else "Basic Auth Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = bearerToken,
                        onValueChange = { bearerToken = it },
                        label = { Text(if (initial != null) "Bearer Token (blank = keep)" else "Bearer Token") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && baseUrl.isNotBlank(),
                onClick = {
                    val config = ServerConfig(
                        id = initial?.id ?: java.util.UUID.randomUUID().toString(),
                        name = name.trim(),
                        type = type.storageValue,
                        baseUrl = baseUrl.trim(),
                        podcastId = podcastId.trim(),
                    )
                    onSave(
                        config,
                        ServerCredentialsInput(
                            username = username.trim(),
                            password = password,
                            bearerToken = bearerToken.trim(),
                        ),
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun CollapsibleSectionCard(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = GoszColors.CardGraphite),
        border = BorderStroke(
            1.dp,
            if (expanded) GoszColors.HeritageBlue.copy(alpha = 0.65f) else GoszColors.MutedSteel,
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = GoszColors.HeritageBlue,
                )
                Text(
                    text = if (expanded) "▾" else "▸",
                    style = MaterialTheme.typography.titleMedium,
                    color = GoszColors.HeritageBlue,
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = GoszColors.HeritageBlue,
                checkedThumbColor = GoszColors.CloudWhite,
                uncheckedTrackColor = GoszColors.MutedSteel,
                uncheckedThumbColor = GoszColors.CloudWhite.copy(alpha = 0.85f),
                uncheckedBorderColor = GoszColors.CoolAsh.copy(alpha = 0.7f),
            ),
        )
    }
}

@Composable
private fun TrashIcon(tint: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.09f
        // Lid + handle
        drawLine(color = tint, start = Offset(w * 0.18f, h * 0.25f), end = Offset(w * 0.82f, h * 0.25f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.38f, h * 0.14f), end = Offset(w * 0.62f, h * 0.14f), strokeWidth = stroke, cap = StrokeCap.Round)
        // Body
        drawLine(color = tint, start = Offset(w * 0.26f, h * 0.25f), end = Offset(w * 0.30f, h * 0.86f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.74f, h * 0.25f), end = Offset(w * 0.70f, h * 0.86f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.30f, h * 0.86f), end = Offset(w * 0.70f, h * 0.86f), strokeWidth = stroke, cap = StrokeCap.Round)
        // Slats
        drawLine(color = tint, start = Offset(w * 0.43f, h * 0.40f), end = Offset(w * 0.43f, h * 0.72f), strokeWidth = stroke * 0.8f, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.57f, h * 0.40f), end = Offset(w * 0.57f, h * 0.72f), strokeWidth = stroke * 0.8f, cap = StrokeCap.Round)
    }
}
