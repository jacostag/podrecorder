package com.podrecorder.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.podrecorder.ui.theme.GoszColors
import java.util.Locale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.podrecorder.data.RecordingEntity
import com.podrecorder.data.ServerConfig
import com.podrecorder.data.ServerType
import com.podrecorder.publish.CastopodDestination
import com.podrecorder.publish.KutPodDestination
import com.podrecorder.publish.PodcastField

data class UploadFormInput(
    val serverId: String,
    val title: String,
    val description: String,
    val episode: Int?,
    val useProcessedAudio: Boolean,
    val saveAsDraft: Boolean,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    recordings: List<RecordingEntity>,
    servers: List<ServerConfig>,
    defaultServerId: String?,
    statusMessage: String?,
    playbackState: PlaybackState,
    onTogglePlay: (RecordingEntity) -> Unit,
    onSwitchAudioMode: (RecordingEntity, AudioMode) -> Unit,
    onSeekTo: (Int) -> Unit,
    onDelete: (RecordingEntity) -> Unit,
    onShare: (RecordingEntity) -> Unit,
    onProcess: (RecordingEntity) -> Unit,
    onTranscribe: (RecordingEntity) -> Unit,
    onAttachChapters: (RecordingEntity) -> Unit,
    onAttachTranscript: (RecordingEntity) -> Unit,
    onAttachCover: (RecordingEntity) -> Unit,
    onClearTranscript: (RecordingEntity) -> Unit,
    onClearCover: (RecordingEntity) -> Unit,
    onUpload: (RecordingEntity, UploadFormInput) -> Unit,
) {
    var pendingDelete by remember { mutableStateOf<RecordingEntity?>(null) }
    var pendingUpload by remember { mutableStateOf<RecordingEntity?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
    ) {
        Text("Library", style = MaterialTheme.typography.headlineSmall, color = GoszColors.HeritageBlue)
        statusMessage?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = GoszColors.AcidLime,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        if (recordings.isEmpty()) {
            Text(
                text = "No recordings yet. Tap Record to capture your first take.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 24.dp),
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(top = 12.dp),
            ) {
                items(recordings, key = { it.id }) { item ->
                    var menuExpanded by remember(item.id) { mutableStateOf(false) }
                    val isActive = playbackState.recordingId == item.id
                    val activeMode = if (isActive) playbackState.mode else AudioMode.RAW
                    val chipColors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = GoszColors.HeritageBlue.copy(alpha = 0.22f),
                        selectedLabelColor = GoszColors.HeritageBlue,
                    )
                    val blueOutline = BorderStroke(1.dp, GoszColors.HeritageBlue.copy(alpha = 0.7f))
                    val blueButtonColors = ButtonDefaults.outlinedButtonColors(contentColor = GoszColors.HeritageBlue)

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = GoszColors.CardGraphite),
                        border = BorderStroke(
                            1.dp,
                            if (isActive) GoszColors.HeritageBlue else GoszColors.MutedSteel,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title.ifBlank { item.stem },
                                        style = MaterialTheme.typography.titleMedium,
                                        color = GoszColors.CloudWhite,
                                    )
                                    Text(
                                        text = "${item.stem} • ${item.durationMs / 1000}s",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = GoszColors.CoolAsh,
                                    )
                                }
                                Box {
                                    IconButton(onClick = { menuExpanded = true }) {
                                        Text(
                                            text = "⋮",
                                            style = MaterialTheme.typography.titleLarge,
                                            color = GoszColors.HeritageBlue,
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = menuExpanded,
                                        onDismissRequest = { menuExpanded = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Transcribe") },
                                            onClick = {
                                                menuExpanded = false
                                                onTranscribe(item)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Upload") },
                                            onClick = {
                                                menuExpanded = false
                                                pendingUpload = item
                                            },
                                        )
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text("Chapters JSON") },
                                            onClick = {
                                                menuExpanded = false
                                                onAttachChapters(item)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Attach SRT/VTT") },
                                            onClick = {
                                                menuExpanded = false
                                                onAttachTranscript(item)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Cover Art") },
                                            onClick = {
                                                menuExpanded = false
                                                onAttachCover(item)
                                            },
                                        )
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text("Delete", color = GoszColors.OnAirCrimson) },
                                            onClick = {
                                                menuExpanded = false
                                                pendingDelete = item
                                            },
                                        )
                                    }
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(vertical = 6.dp),
                            ) {
                                AssistChip(onClick = {}, label = { Text("RAW") })
                                if (item.processedPath != null) {
                                    AssistChip(
                                        onClick = {},
                                        label = { Text("ENHANCED") },
                                        colors = AssistChipDefaults.assistChipColors(
                                            labelColor = GoszColors.AcidLime,
                                        ),
                                    )
                                }
                                if (item.transcriptPath != null) {
                                    AssistChip(
                                        onClick = {},
                                        label = { Text("TRANSCRIBED") },
                                        colors = AssistChipDefaults.assistChipColors(
                                            labelColor = GoszColors.HeritageBlue,
                                        ),
                                    )
                                }
                                if (item.uploadStatus != "NONE") {
                                    AssistChip(onClick = {}, label = { Text(item.uploadStatus) })
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                OutlinedButton(
                                    onClick = { onTogglePlay(item) },
                                    border = blueOutline,
                                    colors = blueButtonColors,
                                ) {
                                    Text(if (isActive && playbackState.isPlaying) "Pause" else "Play")
                                }
                                FilterChip(
                                    selected = activeMode == AudioMode.RAW,
                                    onClick = { onSwitchAudioMode(item, AudioMode.RAW) },
                                    label = { Text("Raw") },
                                    colors = chipColors,
                                )
                                FilterChip(
                                    selected = activeMode == AudioMode.PROCESSED,
                                    onClick = { onSwitchAudioMode(item, AudioMode.PROCESSED) },
                                    enabled = item.processedPath != null,
                                    label = { Text("Processed") },
                                    colors = chipColors,
                                )
                            }
                            if (isActive && playbackState.errorMessage != null) {
                                Text(
                                    text = playbackState.errorMessage,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (isActive && playbackState.durationMs > 0) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = formatMs(playbackState.positionMs),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Slider(
                                        value = playbackState.positionMs.toFloat().coerceIn(0f, playbackState.durationMs.toFloat()),
                                        onValueChange = { onSeekTo(it.toInt()) },
                                        valueRange = 0f..playbackState.durationMs.toFloat(),
                                        colors = SliderDefaults.colors(
                                            thumbColor = GoszColors.HeritageBlue,
                                            activeTrackColor = GoszColors.HeritageBlue,
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 8.dp),
                                    )
                                    Text(
                                        text = formatMs(playbackState.durationMs),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 6.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { onProcess(item) },
                                    border = blueOutline,
                                    colors = blueButtonColors,
                                ) { Text("Process") }
                                OutlinedButton(
                                    onClick = { onShare(item) },
                                    border = blueOutline,
                                    colors = blueButtonColors,
                                ) { Text("Export") }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete recording?") },
            text = { Text("This permanently deletes ${target.stem} and any linked exports or transcripts.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(target)
                        pendingDelete = null
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            },
        )
    }

    pendingUpload?.let { target ->
        val liveTarget = recordings.firstOrNull { it.id == target.id } ?: target
        UploadDialog(
            recording = liveTarget,
            servers = servers,
            defaultServerId = defaultServerId,
            onAttachTranscript = { onAttachTranscript(liveTarget) },
            onClearTranscript = { onClearTranscript(liveTarget) },
            onAttachCover = { onAttachCover(liveTarget) },
            onClearCover = { onClearCover(liveTarget) },
            onDismiss = { pendingUpload = null },
            onSubmit = { form ->
                onUpload(liveTarget, form)
                pendingUpload = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UploadDialog(
    recording: RecordingEntity,
    servers: List<ServerConfig>,
    defaultServerId: String?,
    onAttachTranscript: () -> Unit = {},
    onClearTranscript: () -> Unit = {},
    onAttachCover: () -> Unit = {},
    onClearCover: () -> Unit = {},
    onDismiss: () -> Unit,
    onSubmit: (UploadFormInput) -> Unit,
) {
    val initialServer = remember(servers, defaultServerId) {
        servers.firstOrNull { it.id == defaultServerId } ?: servers.firstOrNull()
    }
    var selectedServerId by remember(initialServer) { mutableStateOf(initialServer?.id.orEmpty()) }
    var serverMenuExpanded by remember { mutableStateOf(false) }
    val selectedServer = servers.firstOrNull { it.id == selectedServerId }

    val hasProcessed = !recording.processedPath.isNullOrBlank()
    var useProcessed by remember(recording.id, hasProcessed) { mutableStateOf(hasProcessed) }
    var saveAsDraft by remember { mutableStateOf(false) } // Default: publish now
    var title by remember { mutableStateOf(recording.title.ifBlank { recording.stem }) }
    var showMore by remember { mutableStateOf(false) }
    var description by remember { mutableStateOf(recording.description) }
    var episode by remember { mutableStateOf(recording.episode?.toString().orEmpty()) }

    val serverIgnoresTranscript = selectedServer?.serverType == ServerType.CASTOPOD &&
        PodcastField.TRANSCRIPT_FILE !in CastopodDestination.SUPPORTED_FIELDS

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Upload Episode") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (servers.isEmpty()) {
                    Text(
                        text = "No servers configured. Add a Castopod or KutPod server in Settings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    ExposedDropdownMenuBox(
                        expanded = serverMenuExpanded,
                        onExpandedChange = { serverMenuExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = selectedServer?.let { "${it.name} (${it.serverType.label})" }.orEmpty(),
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Server") },
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = serverMenuExpanded)
                            },
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = serverMenuExpanded,
                            onDismissRequest = { serverMenuExpanded = false },
                        ) {
                            servers.forEach { srv ->
                                DropdownMenuItem(
                                    text = { Text("${srv.name} (${srv.serverType.label})") },
                                    onClick = {
                                        selectedServerId = srv.id
                                        serverMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !useProcessed,
                        onClick = { useProcessed = false },
                        label = { Text("Raw") },
                    )
                    FilterChip(
                        selected = useProcessed,
                        enabled = hasProcessed,
                        onClick = { useProcessed = true },
                        label = { Text(if (hasProcessed) "Processed" else "Processed (none)") },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Save as draft")
                    Switch(
                        checked = saveAsDraft,
                        onCheckedChange = { saveAsDraft = it },
                    )
                }

                TextButton(onClick = { showMore = !showMore }) {
                    Text(if (showMore) "Hide options" else "More options")
                }

                if (showMore) {
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("Description") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = episode,
                        onValueChange = { episode = it.filter(Char::isDigit) },
                        label = { Text("Episode number") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        text = "Transcription: ${recording.transcriptPath?.substringAfterLast('/') ?: "none"}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onAttachTranscript) { Text("Select SRT/VTT") }
                        if (!recording.transcriptPath.isNullOrBlank()) {
                            TextButton(onClick = onClearTranscript) { Text("Clear") }
                        }
                    }
                    if (serverIgnoresTranscript) {
                        Text(
                            text = "Note: Castopod REST API ignores transcript attachments.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    if (!recording.summaryDraft.isNullOrBlank()) {
                        Text(
                            text = "Summary draft: ${recording.summaryDraft}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { description = recording.summaryDraft }) {
                            Text("Use draft as description")
                        }
                    }
                    Text(
                        text = "Cover Image: ${recording.coverPath?.substringAfterLast('/') ?: "none"}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onAttachCover) { Text("Select Image") }
                        if (!recording.coverPath.isNullOrBlank()) {
                            TextButton(onClick = onClearCover) { Text("Clear") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedServer != null && title.isNotBlank(),
                onClick = {
                    onSubmit(
                        UploadFormInput(
                            serverId = selectedServerId,
                            title = title.trim(),
                            description = description,
                            episode = episode.toIntOrNull(),
                            useProcessedAudio = useProcessed && hasProcessed,
                            saveAsDraft = saveAsDraft,
                        ),
                    )
                },
            ) { Text("Upload") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun formatMs(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
}
