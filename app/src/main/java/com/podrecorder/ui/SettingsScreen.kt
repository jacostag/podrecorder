package com.podrecorder.ui

import android.view.View
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.Surface
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.podrecorder.BuildConfig
import com.podrecorder.capture.MicOption
import com.podrecorder.capture.MicTestPhase
import com.podrecorder.data.AppSettings
import com.podrecorder.data.ServerConfig
import com.podrecorder.data.ServerType
import com.podrecorder.data.TranscriptFormatMode
import com.podrecorder.data.VuMeterMode
import com.podrecorder.publish.ConnectionTestResult
import com.podrecorder.transcription.WhisperModelPreset
import com.podrecorder.ui.theme.GoszColors
import kotlinx.coroutines.launch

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
    storageUsage: com.podrecorder.data.AppStorage.StorageUsage = com.podrecorder.data.AppStorage.StorageUsage(),
    onCleanupRawWavs: () -> Unit = {},
    onPrepareGeminiNano: () -> Unit = {},
    onLoadServerCredentials: (ServerConfig) -> ServerCredentialsInput = { ServerCredentialsInput() },
    onTestServer: suspend (ServerConfig, ServerCredentialsInput) -> ConnectionTestResult = { _, _ ->
        ConnectionTestResult.Failure("Server testing not available")
    },
) {
    var editingServer by remember { mutableStateOf<ServerConfig?>(null) }
    var showServerDialog by remember { mutableStateOf(false) }
    val serverTestStates = remember { mutableStateMapOf<String, ServerTestUiState>() }
    val scope = rememberCoroutineScope()
    var showCleanupConfirm by remember { mutableStateOf(false) }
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
    var searchQuery by remember { mutableStateOf("") }
    val normalizedQuery = searchQuery.trim().lowercase()
    val isSearching = normalizedQuery.isNotEmpty()
    fun matchesSection(key: String): Boolean {
        if (!isSearching) return true
        return settingsSearchIndex[key]?.contains(normalizedQuery) == true
    }
    val showRecording = matchesSection("recording")
    val showProcessing = matchesSection("processing")
    val showTranscription = matchesSection("transcription")
    val showStorage = matchesSection("storage")
    val showServers = matchesSection("servers")
    val showAbout = matchesSection("about")
    val hasSearchMatches = showRecording || showProcessing || showTranscription || showStorage || showServers || showAbout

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
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search settings") },
            singleLine = true,
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    TextButton(onClick = { searchQuery = "" }) {
                        Text("×", color = GoszColors.CoolAsh, style = MaterialTheme.typography.titleMedium)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (!hasSearchMatches) {
            Text(
                text = "No settings match \"$searchQuery\"",
                style = MaterialTheme.typography.bodyMedium,
                color = GoszColors.CoolAsh,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        }
        val activeMicName = availableMics.firstOrNull { it.id.toString() == settings.preferredMicId }?.label ?: "Default mic"
        val recordingSummary = "$activeMicName · ${VuMeterMode.fromStorage(settings.vuMeterMode).label}"
        val processingSummary = buildString {
            append(if (settings.exportFormat == "FLAME_MP3") "MP3 ${settings.flameBitrateKbps}k" else "WAV")
            if (settings.enableLoudnessNorm) append(" · ${settings.targetLufs} LUFS")
            if (settings.enableDenoiser) append(" · Denoise")
        }
        val transcriptionSummary = "${selectedPreset.label} · ${settings.transcriptionLanguage.uppercase()}"
        val storageSummary = "${formatMb(storageUsage.totalBytes)} used"
        val defaultServerName = settings.servers.firstOrNull { it.id == settings.defaultServerId }?.name
        val serversSummary = when {
            settings.servers.isEmpty() -> "None configured"
            defaultServerName != null -> "${settings.servers.size} configured · $defaultServerName"
            else -> "${settings.servers.size} configured"
        }

        if (showRecording) {
        CollapsibleSectionCard(
            title = "Recording & Mic",
            summary = recordingSummary,
            expanded = if (isSearching) true else expandRecording,
            onToggle = { expandRecording = !expandRecording },
        ) {
            Text("Microphone", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
            availableMics.forEach { mic ->
                val label = if (mic.isLowResWarning) "${mic.label} (Low-Res BT)" else mic.label
                val isTestingThis = testingMicId == mic.id
                Column(modifier = Modifier.fillMaxWidth().animateContentSize()) {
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
        }

        if (showProcessing) {
        CollapsibleSectionCard(
            title = "Audio Processing",
            summary = processingSummary,
            expanded = if (isSearching) true else expandProcessing,
            onToggle = { expandProcessing = !expandProcessing },
        ) {
            ToggleRow(
                label = "High-pass filter (100 Hz)",
                checked = settings.enableHighPass,
                infoText = "Cuts low-frequency rumble like air conditioning, wind, and desk bumps without affecting voice clarity.",
            ) { v ->
                onUpdateSettings { it.copy(enableHighPass = v) }
            }
            ToggleRow(
                label = "Broadcast Voice EQ (-1.5 dB mud / +1.0 dB presence)",
                checked = settings.enableVoiceEq,
                infoText = "Slightly reduces boxy low-mid mud around 300 Hz and adds subtle vocal clarity around 3.5 kHz.",
            ) { v ->
                onUpdateSettings { it.copy(enableVoiceEq = v) }
            }
            ToggleRow(
                label = "Auto-leveler (Voice Rider)",
                checked = settings.enableSpeechLeveler,
                infoText = "Smoothly evens out quiet and loud sections during speech without boosting pauses.",
            ) { v ->
                onUpdateSettings { it.copy(enableSpeechLeveler = v) }
            }
            ToggleRow(
                label = "Compressor",
                checked = settings.enableCompressor,
                infoText = "Smoothly controls loud peaks and reduces volume swings using a gentle expander and dual-stage compressor.",
            ) { v ->
                onUpdateSettings { it.copy(enableCompressor = v) }
            }
            ToggleRow(
                label = "Loudness normalization (LUFS)",
                checked = settings.enableLoudnessNorm,
                infoText = "Adjusts overall episode volume to match podcast standards (-19 LUFS for mono, -16 LUFS for louder shows).",
            ) { v ->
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
            ToggleRow(
                label = "True-peak limiter (-2.0 dBTP)",
                checked = settings.enableLimiter,
                infoText = "Prevents digital clipping and distortion by safely capping sudden peaks below -2.0 dBTP.",
            ) { v ->
                onUpdateSettings { it.copy(enableLimiter = v) }
            }
            ToggleRow(
                label = "Silence trimming (Silero VAD)",
                checked = settings.enableSilenceTrim,
                infoText = "Automatically cuts pauses longer than 750 ms while keeping natural breathing room and smooth crossfades.",
            ) { v ->
                onUpdateSettings { it.copy(enableSilenceTrim = v) }
            }
            ToggleRow(
                label = "AI Speech Enhancement (DeepFilterNet3)",
                checked = settings.enableDenoiser,
                infoText = "Enable only in noisy environments.",
            ) { v ->
                onUpdateSettings { it.copy(enableDenoiser = v) }
            }
            ToggleRow(
                label = "De-esser (7 kHz split-band)",
                checked = settings.enableDeEsser,
                infoText = "Use only if needed for harsh 's' sounds. It can degrade overall audio quality.",
            ) { v ->
                onUpdateSettings { it.copy(enableDeEsser = v) }
            }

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
        }

        if (showTranscription) {
        CollapsibleSectionCard(
            title = "Transcription & AI Models",
            summary = transcriptionSummary,
            expanded = if (isSearching) true else expandTranscription,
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
        }

        if (showStorage) {
        CollapsibleSectionCard(
            title = "Storage & Export",
            summary = storageSummary,
            expanded = if (isSearching) true else expandStorage,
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
                text = formatExportFolderLabel(settings.exportFolderUri),
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.CoolAsh,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onChooseExportFolder,
                    border = blueOutline,
                    colors = blueButtonColors,
                ) { Text("Choose Folder") }
                if (!settings.exportFolderUri.isNullOrBlank()) {
                    OutlinedButton(onClick = onResetExportFolder) {
                        Text(
                            text = "Reset to Downloads",
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
            HorizontalDivider(color = GoszColors.MutedSteel)
            Text("Storage Usage", style = MaterialTheme.typography.titleSmall, color = GoszColors.CloudWhite)
            Text(
                text = "Raw: ${formatMb(storageUsage.rawBytes)} • Processed: ${formatMb(storageUsage.processedBytes)}\n" +
                    "Transcripts: ${formatMb(storageUsage.transcriptsBytes)} • Models: ${formatMb(storageUsage.modelsBytes)}\n" +
                    "Total: ${formatMb(storageUsage.totalBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.CoolAsh,
            )
            OutlinedButton(
                onClick = { showCleanupConfirm = true },
                border = BorderStroke(1.dp, GoszColors.OnAirCrimson.copy(alpha = 0.7f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = GoszColors.OnAirCrimson),
            ) { Text("Delete old raw WAVs (keep processed)") }
        }

        if (showCleanupConfirm) {
            AlertDialog(
                onDismissRequest = { showCleanupConfirm = false },
                title = { Text("Delete raw WAVs?") },
                text = {
                    Text("Deletes raw .wav files only for recordings that already have a valid processed file. Unprocessed recordings stay untouched.")
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            onCleanupRawWavs()
                            showCleanupConfirm = false
                        },
                    ) { Text("Delete", color = GoszColors.OnAirCrimson) }
                },
                dismissButton = {
                    TextButton(onClick = { showCleanupConfirm = false }) { Text("Cancel") }
                },
            )
        }
        }

        if (showServers) {
        CollapsibleSectionCard(
            title = "Servers",
            summary = serversSummary,
            expanded = if (isSearching) true else expandServers,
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
                                val testState = serverTestStates[server.id]
                                TextButton(
                                    enabled = testState?.testing != true,
                                    onClick = {
                                        serverTestStates[server.id] = ServerTestUiState(testing = true, message = "Testing…")
                                        scope.launch {
                                            val result = onTestServer(server, onLoadServerCredentials(server))
                                            serverTestStates[server.id] = when (result) {
                                                is ConnectionTestResult.Success -> ServerTestUiState(ok = true, message = result.message)
                                                is ConnectionTestResult.Failure -> ServerTestUiState(ok = false, message = result.message)
                                            }
                                        }
                                    },
                                ) { Text(if (testState?.testing == true) "Testing…" else "Test", color = GoszColors.AcidLime) }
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
                            serverTestStates[server.id]?.let { state ->
                                Text(
                                    text = state.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        state.testing -> GoszColors.CoolAsh
                                        state.ok -> GoszColors.AcidLime
                                        else -> GoszColors.OnAirCrimson
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showServerDialog) {
            val initialCreds = remember(editingServer) {
                editingServer?.let(onLoadServerCredentials) ?: ServerCredentialsInput()
            }
            ServerEditorDialog(
                initial = editingServer,
                initialCredentials = initialCreds,
                onDismiss = { showServerDialog = false },
                onTest = onTestServer,
                onSave = { config, creds ->
                    onSaveServer(config, creds)
                    serverTestStates.remove(config.id)
                    showServerDialog = false
                },
            )
        }
        }

        if (showAbout) {
        CollapsibleSectionCard(
            title = "About",
            summary = "v${BuildConfig.VERSION_NAME} · GPL-3.0+ · Offline AI",
            expanded = if (isSearching) true else expandAbout,
            onToggle = { expandAbout = !expandAbout },
        ) {
            Text(
                text = "PodRecorder v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.titleSmall,
                color = GoszColors.CloudWhite,
            )
            Text(
                text = "PodRecorder is licensed under GNU GPL v3.0+ (GPL-3.0-or-later). " +
                    "Includes FLAME (LGPL-2.0+), libebur128 (MIT), ONNX Runtime (MIT), " +
                    "Silero VAD (MIT), DeepFilterNet3 (MIT/Apache-2.0), and Sherpa-ONNX (Apache-2.0). " +
                    "This app makes a best effort to stay open source and work offline, " +
                    "while trying to leverage on-device AI capabilities where available.",
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.CoolAsh,
            )
            HorizontalDivider(color = GoszColors.MutedSteel)
            Text(
                text = "Recommended Recording Lengths",
                style = MaterialTheme.typography.titleSmall,
                color = GoszColors.CloudWhite,
            )
            Text(
                text = "• Watch (Wear OS): 15–30 minutes per take (~85–260 MB WAV). Best for quick notes and short segments; longer takes transfer slower over Bluetooth and use more watch battery.\n" +
                    "• Phone: 1–2 hours per episode (~500 MB–1 GB WAV). Longer episodes work too, limited only by storage, battery, and on-device processing/transcription time.",
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.CoolAsh,
            )
        }
        }
    }
}

private data class ServerTestUiState(
    val testing: Boolean = false,
    val ok: Boolean = false,
    val message: String = "",
)

@Composable
private fun ServerEditorDialog(
    initial: ServerConfig?,
    initialCredentials: ServerCredentialsInput,
    onDismiss: () -> Unit,
    onTest: suspend (ServerConfig, ServerCredentialsInput) -> ConnectionTestResult,
    onSave: (ServerConfig, ServerCredentialsInput) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var type by remember(initial) { mutableStateOf(initial?.serverType ?: ServerType.CASTOPOD) }
    var baseUrl by remember(initial) { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var podcastId by remember(initial) { mutableStateOf(initial?.podcastId.orEmpty()) }
    var username by remember(initial, initialCredentials) { mutableStateOf(initialCredentials.username) }
    var password by remember(initial, initialCredentials) { mutableStateOf(initialCredentials.password) }
    var bearerToken by remember(initial, initialCredentials) { mutableStateOf(initialCredentials.bearerToken) }
    var showPassword by remember { mutableStateOf(false) }
    var showToken by remember { mutableStateOf(false) }
    var showServerHelp by remember { mutableStateOf(false) }
    var testState by remember { mutableStateOf<ServerTestUiState?>(null) }
    val scope = rememberCoroutineScope()

    val noAutocompleteText = KeyboardOptions(
        capitalization = KeyboardCapitalization.None,
        autoCorrectEnabled = false,
        keyboardType = KeyboardType.Text,
    )
    val noAutocompleteUri = KeyboardOptions(
        capitalization = KeyboardCapitalization.None,
        autoCorrectEnabled = false,
        keyboardType = KeyboardType.Uri,
    )
    val noAutocompletePassword = KeyboardOptions(
        capitalization = KeyboardCapitalization.None,
        autoCorrectEnabled = false,
        keyboardType = KeyboardType.Password,
    )

    fun buildConfig(): ServerConfig = ServerConfig(
        id = initial?.id ?: java.util.UUID.randomUUID().toString(),
        name = name.trim(),
        type = type.storageValue,
        baseUrl = baseUrl.trim(),
        podcastId = podcastId.trim(),
    )

    fun buildCredentials(): ServerCredentialsInput = ServerCredentialsInput(
        username = username.trim(),
        password = password,
        bearerToken = bearerToken.trim(),
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(if (initial == null) "Add Server" else "Edit Server")
                Surface(
                    shape = CircleShape,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, GoszColors.CoolAsh.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .size(20.dp)
                        .clickable { showServerHelp = true }
                        .semantics { contentDescription = "Info about ${type.label} server settings" },
                ) {
                    androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "?",
                            style = MaterialTheme.typography.labelSmall,
                            color = GoszColors.CoolAsh,
                        )
                    }
                }
            }
        },
        text = {
            // Disable Android Autofill across all server fields in this dialog window.
            val view = LocalView.current
            DisposableEffect(view) {
                val previous = view.importantForAutofill
                view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                onDispose { view.importantForAutofill = previous }
            }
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
                    keyboardOptions = noAutocompleteText,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Server URL") },
                    keyboardOptions = noAutocompleteUri,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (type == ServerType.CASTOPOD) {
                    OutlinedTextField(
                        value = podcastId,
                        onValueChange = { podcastId = it },
                        label = { Text("Podcast ID") },
                        keyboardOptions = noAutocompleteText,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Basic Auth Username") },
                        keyboardOptions = noAutocompleteText,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Basic Auth Password") },
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            SecretVisibilityToggle(
                                visible = showPassword,
                                label = "password",
                                onToggle = { showPassword = !showPassword },
                            )
                        },
                        keyboardOptions = noAutocompletePassword,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = bearerToken,
                        onValueChange = { bearerToken = it },
                        label = { Text("Bearer Token") },
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            SecretVisibilityToggle(
                                visible = showToken,
                                label = "bearer token",
                                onToggle = { showToken = !showToken },
                            )
                        },
                        keyboardOptions = noAutocompletePassword,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        enabled = baseUrl.isNotBlank() && testState?.testing != true,
                        onClick = {
                            testState = ServerTestUiState(testing = true, message = "Testing…")
                            scope.launch {
                                val result = onTest(buildConfig(), buildCredentials())
                                testState = when (result) {
                                    is ConnectionTestResult.Success -> ServerTestUiState(ok = true, message = result.message)
                                    is ConnectionTestResult.Failure -> ServerTestUiState(ok = false, message = result.message)
                                }
                            }
                        },
                    ) { Text(if (testState?.testing == true) "Testing…" else "Test Connection") }
                }
                testState?.let { state ->
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            state.testing -> GoszColors.CoolAsh
                            state.ok -> GoszColors.AcidLime
                            else -> GoszColors.OnAirCrimson
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && baseUrl.isNotBlank(),
                onClick = { onSave(buildConfig(), buildCredentials()) },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )

    if (showServerHelp) {
        val helpBody = if (type == ServerType.CASTOPOD) {
            """
            • Server URL: https://example.com
              (Root address only — do not add /api/...)
            • Podcast ID: 1
              (Numeric ID of your show)
            • Basic Auth Username: your restapi_basicAuthUsername
            • Basic Auth Password: your restapi_basicAuthPassword

            Docker tip: set restapi_enabled=true and restapi_basicAuth=true (with underscores, not dots).

            Endpoint used: /api/rest/v1/episodes (draft by default).
            """.trimIndent()
        } else {
            """
            • Server URL: https://example.com
              (Root address only — do not add /api/...)
            • Bearer Token: your KutPod API bearer token

            Endpoint used: /api/episodes (draft by default, supports title, description, cover, and transcript).
            """.trimIndent()
        }
        AlertDialog(
            onDismissRequest = { showServerHelp = false },
            title = { Text("${type.label} Setup") },
            text = { Text(helpBody, style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                TextButton(onClick = { showServerHelp = false }) { Text("OK") }
            },
        )
    }
}

@Composable
private fun SecretVisibilityToggle(
    visible: Boolean,
    label: String,
    onToggle: () -> Unit,
) {
    IconButton(onClick = onToggle) {
        Canvas(
            modifier = Modifier
                .size(20.dp)
                .semantics { contentDescription = if (visible) "Hide $label" else "Show $label" },
        ) {
            val w = size.width
            val h = size.height
            val tint = GoszColors.CoolAsh
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 0.1f, cap = StrokeCap.Round)
            drawOval(
                color = tint,
                topLeft = Offset(w * 0.08f, h * 0.24f),
                size = androidx.compose.ui.geometry.Size(w * 0.84f, h * 0.52f),
                style = stroke,
            )
            drawCircle(color = tint, radius = w * 0.13f, center = Offset(w * 0.5f, h * 0.5f))
            if (!visible) {
                drawLine(
                    color = tint,
                    start = Offset(w * 0.14f, h * 0.86f),
                    end = Offset(w * 0.86f, h * 0.14f),
                    strokeWidth = w * 0.1f,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
private fun CollapsibleSectionCard(
    title: String,
    summary: String? = null,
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
        Column(modifier = Modifier.fillMaxWidth().animateContentSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    SectionHeaderIcon(title = title, tint = GoszColors.HeritageBlue)
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = GoszColors.HeritageBlue,
                        )
                        if (!expanded && !summary.isNullOrBlank()) {
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.labelSmall,
                                color = GoszColors.CoolAsh,
                                maxLines = 1,
                            )
                        }
                    }
                }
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
private fun SectionHeaderIcon(title: String, tint: Color) {
    Canvas(modifier = Modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.095f
        val st = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = StrokeCap.Round)
        when {
            title.startsWith("Recording") -> {
                drawRoundRect(color = tint, topLeft = Offset(w * 0.34f, h * 0.08f), size = androidx.compose.ui.geometry.Size(w * 0.32f, h * 0.48f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.16f, w * 0.16f), style = st)
                drawArc(color = tint, startAngle = 0f, sweepAngle = 180f, useCenter = false, topLeft = Offset(w * 0.2f, h * 0.28f), size = androidx.compose.ui.geometry.Size(w * 0.6f, h * 0.42f), style = st)
                drawLine(color = tint, start = Offset(w * 0.5f, h * 0.7f), end = Offset(w * 0.5f, h * 0.92f), strokeWidth = stroke, cap = StrokeCap.Round)
            }
            title.startsWith("Audio") -> {
                listOf(0.22f to 0.36f, 0.5f to 0.66f, 0.78f to 0.44f).forEach { (xf, yf) ->
                    drawLine(color = tint, start = Offset(w * xf, h * 0.12f), end = Offset(w * xf, h * 0.88f), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawCircle(color = tint, radius = w * 0.11f, center = Offset(w * xf, h * yf))
                }
            }
            title.startsWith("Transcription") -> {
                drawLine(color = tint, start = Offset(w * 0.16f, h * 0.28f), end = Offset(w * 0.84f, h * 0.28f), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(color = tint, start = Offset(w * 0.16f, h * 0.52f), end = Offset(w * 0.68f, h * 0.52f), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(color = tint, start = Offset(w * 0.16f, h * 0.76f), end = Offset(w * 0.52f, h * 0.76f), strokeWidth = stroke, cap = StrokeCap.Round)
                drawCircle(color = GoszColors.ElectricViolet, radius = w * 0.1f, center = Offset(w * 0.78f, h * 0.74f))
            }
            title.startsWith("Storage") -> {
                drawRoundRect(color = tint, topLeft = Offset(w * 0.12f, h * 0.24f), size = androidx.compose.ui.geometry.Size(w * 0.76f, h * 0.58f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.08f, w * 0.08f), style = st)
                drawLine(color = tint, start = Offset(w * 0.14f, h * 0.24f), end = Offset(w * 0.38f, h * 0.14f), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(color = tint, start = Offset(w * 0.38f, h * 0.14f), end = Offset(w * 0.52f, h * 0.24f), strokeWidth = stroke, cap = StrokeCap.Round)
            }
            title.startsWith("Servers") -> {
                drawRoundRect(color = tint, topLeft = Offset(w * 0.14f, h * 0.16f), size = androidx.compose.ui.geometry.Size(w * 0.72f, h * 0.28f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.06f, w * 0.06f), style = st)
                drawRoundRect(color = tint, topLeft = Offset(w * 0.14f, h * 0.56f), size = androidx.compose.ui.geometry.Size(w * 0.72f, h * 0.28f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.06f, w * 0.06f), style = st)
                drawCircle(color = tint, radius = w * 0.06f, center = Offset(w * 0.30f, h * 0.30f))
                drawCircle(color = tint, radius = w * 0.06f, center = Offset(w * 0.30f, h * 0.70f))
            }
            else -> {
                drawCircle(color = tint, radius = w * 0.40f, center = Offset(w * 0.5f, h * 0.5f), style = st)
                drawCircle(color = tint, radius = w * 0.06f, center = Offset(w * 0.5f, h * 0.30f))
                drawLine(color = tint, start = Offset(w * 0.5f, h * 0.46f), end = Offset(w * 0.5f, h * 0.72f), strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    infoText: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    var showInfo by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(label, modifier = Modifier.weight(1f, fill = false))
            if (infoText != null) {
                Surface(
                    shape = CircleShape,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, GoszColors.CoolAsh.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .size(20.dp)
                        .clickable { showInfo = true }
                        .semantics { contentDescription = "Info about $label" },
                ) {
                    androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "?",
                            style = MaterialTheme.typography.labelSmall,
                            color = GoszColors.CoolAsh,
                        )
                    }
                }
            }
        }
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
    if (showInfo && infoText != null) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = { Text(label) },
            text = { Text(infoText) },
            confirmButton = {
                TextButton(onClick = { showInfo = false }) {
                    Text("OK", color = GoszColors.HeritageBlue)
                }
            },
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

private fun formatExportFolderLabel(uriString: String?): String {
    if (uriString.isNullOrBlank()) {
        return "Default: Downloads/PodRecorder/ (raw, processed, transcripts, metadata)"
    }
    val rawSegment = runCatching { android.net.Uri.parse(uriString).lastPathSegment }.getOrNull()
    val readable = rawSegment
        ?.substringAfter(':', rawSegment)
        ?.takeIf { it.isNotBlank() }
        ?: uriString
    return "Selected: $readable"
}

private fun formatMb(bytes: Long): String =
    String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

private val settingsSearchIndex = mapOf(
    "recording" to "recording mic microphone bluetooth test vu meter analog led bar off screen off background keep screen on",
    "processing" to "audio processing export format wav mp3 flame bitrate high pass hpf eq voice de-esser compressor loudness lufs limiter silence trim ai speech enhancer denoiser deepfilternet model check delete url",
    "transcription" to "transcription ai models whisper tiny base small spanish es english en auto language vtt srt format auto transcribe aicore gemini nano cleanup punctuation summary",
    "storage" to "storage export folder downloads podrecorder reset choose storage usage raw processed transcripts models clean cleanup delete",
    "servers" to "servers publish upload castopod kutpod add edit delete default url username password token",
    "about" to "about podrecorder license gpl open source offline ai on device",
)
