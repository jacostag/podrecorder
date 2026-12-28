package com.podrecorder.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import com.podrecorder.ui.theme.GoszColors
import com.podrecorder.ui.theme.JetBrainsMonoFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.podrecorder.data.RecordingEntity
import com.podrecorder.data.ServerConfig
import com.podrecorder.data.ServerType
import com.podrecorder.publish.CastopodDestination
import com.podrecorder.publish.PodcastField

data class UploadFormInput(
    val serverId: String,
    val title: String,
    val description: String,
    val episode: Int?,
    val useProcessedAudio: Boolean,
    val saveAsDraft: Boolean,
)

private enum class LibraryFilter(val label: String) {
    ALL("All"),
    WATCH("Watch"),
    ENHANCED("Enhanced"),
    TRANSCRIBED("Transcribed"),
    DRAFT("Draft"),
    PUBLISHED("Published"),
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    recordings: List<RecordingEntity>,
    servers: List<ServerConfig>,
    defaultServerId: String?,
    statusMessage: String?,
    playbackState: PlaybackState,
    uploadProgress: Map<Long, Int> = emptyMap(),
    showSwipeHint: Boolean = false,
    onDismissSwipeHint: () -> Unit = {},
    onGoToRecord: () -> Unit = {},
    onImportAudio: () -> Unit = {},
    onTogglePlay: (RecordingEntity, AudioMode) -> Unit,
    onSwitchAudioMode: (RecordingEntity, AudioMode) -> Unit,
    onSeekTo: (Int) -> Unit,
    onSetPlaybackSpeed: (Float) -> Unit = {},
    onDismissPlayback: () -> Unit = {},
    onRename: (RecordingEntity, String) -> Unit,
    onApplyAiDrafts: (RecordingEntity, String?, String?) -> Unit = { _, _, _ -> },
    onGenerateAiDrafts: (RecordingEntity, (String?) -> Unit) -> Unit = { _, cb -> cb("Unavailable") },
    onDelete: (RecordingEntity) -> Unit,
    onShare: (RecordingEntity) -> Unit,
    onProcess: (RecordingEntity) -> Unit,
    onTranscribe: (RecordingEntity) -> Unit,
    onAttachTranscript: (RecordingEntity) -> Unit,
    onAttachCover: (RecordingEntity) -> Unit,
    onClearTranscript: (RecordingEntity) -> Unit,
    onClearCover: (RecordingEntity) -> Unit,
    onUpload: (RecordingEntity, UploadFormInput) -> Unit,
) {
    var pendingDelete by remember { mutableStateOf<RecordingEntity?>(null) }
    var pendingUpload by remember { mutableStateOf<RecordingEntity?>(null) }
    var pendingRename by remember { mutableStateOf<RecordingEntity?>(null) }
    var pendingDrafts by remember { mutableStateOf<RecordingEntity?>(null) }
    var pendingTranscriptEdit by remember { mutableStateOf<RecordingEntity?>(null) }
    val ioScope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(LibraryFilter.ALL) }
    val preferredModes = remember { mutableStateMapOf<Long, AudioMode>() }
    val haptics = LocalHapticFeedback.current
    val normalizedQuery = searchQuery.trim().lowercase(Locale.ROOT)
    val filteredRecordings = remember(recordings, normalizedQuery, activeFilter) {
        recordings.filter { rec ->
            val matchesQuery = normalizedQuery.isEmpty() ||
                rec.title.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                rec.stem.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                rec.description.lowercase(Locale.ROOT).contains(normalizedQuery)
            val matchesFilter = when (activeFilter) {
                LibraryFilter.ALL -> true
                LibraryFilter.WATCH -> rec.micLabel.equals("Wear OS", ignoreCase = true)
                LibraryFilter.ENHANCED -> rec.processedPath != null
                LibraryFilter.TRANSCRIBED -> rec.transcriptPath != null
                LibraryFilter.DRAFT -> rec.uploadStatus.equals("DRAFT", ignoreCase = true)
                LibraryFilter.PUBLISHED -> rec.uploadStatus.equals("PUBLISHED", ignoreCase = true) ||
                    rec.uploadStatus.equals("UPLOADED", ignoreCase = true)
            }
            matchesQuery && matchesFilter
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                if (playbackState.recordingId != null) onDismissPlayback()
            }
            .padding(16.dp),
    ) {
        if (recordings.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            ) {
                Canvas(modifier = Modifier.size(44.dp)) {
                    val w = size.width
                    val h = size.height
                    val stroke = w * 0.075f
                    val st = Stroke(width = stroke, cap = StrokeCap.Round)
                    drawRoundRect(
                        color = GoszColors.HeritageBlue.copy(alpha = 0.7f),
                        topLeft = Offset(w * 0.34f, h * 0.10f),
                        size = Size(w * 0.32f, h * 0.46f),
                        cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
                        style = st,
                    )
                    drawArc(
                        color = GoszColors.HeritageBlue.copy(alpha = 0.7f),
                        startAngle = 0f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = Offset(w * 0.20f, h * 0.28f),
                        size = Size(w * 0.60f, h * 0.42f),
                        style = st,
                    )
                    drawLine(
                        color = GoszColors.HeritageBlue.copy(alpha = 0.7f),
                        start = Offset(w * 0.50f, h * 0.70f),
                        end = Offset(w * 0.50f, h * 0.90f),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
                Text(
                    text = "No recordings yet",
                    style = MaterialTheme.typography.titleMedium,
                    color = GoszColors.CloudWhite,
                )
                Text(
                    text = "Capture your first take to process, transcribe, or publish.",
                    style = MaterialTheme.typography.bodySmall,
                    color = GoszColors.CoolAsh,
                )
                OutlinedButton(
                    onClick = onGoToRecord,
                    border = BorderStroke(1.dp, GoszColors.HeritageBlue),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = GoszColors.HeritageBlue),
                ) {
                    Text("Go to Record")
                }
            }
        } else {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search recordings") },
                singleLine = true,
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        TextButton(onClick = { searchQuery = "" }) {
                            Text("×", color = GoszColors.CoolAsh, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val chipColors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = GoszColors.HeritageBlue.copy(alpha = 0.22f),
                    selectedLabelColor = GoszColors.HeritageBlue,
                )
                LibraryFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = activeFilter == filter,
                        onClick = { activeFilter = filter },
                        label = { Text(filter.label) },
                        colors = chipColors,
                    )
                }
            }
            AnimatedVisibility(visible = showSwipeHint && filteredRecordings.size in 1..2) {
                Text(
                    text = "Tip: Swipe right to delete · left to enhance (tap to dismiss)",
                    style = MaterialTheme.typography.labelSmall,
                    color = GoszColors.CoolAsh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onDismissSwipeHint() }
                        .padding(top = 6.dp, bottom = 2.dp),
                )
            }
            if (filteredRecordings.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "No matching recordings",
                        style = MaterialTheme.typography.bodyMedium,
                        color = GoszColors.CoolAsh,
                    )
                    TextButton(
                        onClick = {
                            searchQuery = ""
                            activeFilter = LibraryFilter.ALL
                        },
                    ) {
                        Text("Clear filters", color = GoszColors.HeritageBlue)
                    }
                }
            } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(top = 12.dp),
            ) {
                items(filteredRecordings, key = { it.id }) { item ->
                    var menuExpanded by remember(item.id) { mutableStateOf(false) }
                    val isActive = playbackState.recordingId == item.id
                    val isPlaying = isActive && playbackState.isPlaying
                    val hasProcessed = item.processedPath != null
                    val selectedMode = when {
                        !hasProcessed -> AudioMode.RAW
                        isActive -> playbackState.mode
                        else -> preferredModes[item.id] ?: AudioMode.RAW
                    }

                    val swipeState = rememberSwipeToDismissBoxState(
                        positionalThreshold = { totalDistance -> totalDistance * 0.5f },
                        confirmValueChange = { value ->
                            when (value) {
                                SwipeToDismissBoxValue.StartToEnd -> {
                                    if (showSwipeHint) onDismissSwipeHint()
                                    pendingDelete = item
                                    false
                                }
                                SwipeToDismissBoxValue.EndToStart -> {
                                    if (showSwipeHint) onDismissSwipeHint()
                                    onProcess(item)
                                    false
                                }
                                SwipeToDismissBoxValue.Settled -> true
                            }
                        },
                    )
                    LaunchedEffect(swipeState.targetValue) {
                        if (swipeState.targetValue != SwipeToDismissBoxValue.Settled) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    }
                    SwipeToDismissBox(
                        state = swipeState,
                        backgroundContent = {
                            val dir = swipeState.dismissDirection
                            val bgColor = when (dir) {
                                SwipeToDismissBoxValue.StartToEnd -> GoszColors.OnAirCrimson.copy(alpha = 0.25f)
                                SwipeToDismissBoxValue.EndToStart -> GoszColors.ElectricViolet.copy(alpha = 0.22f)
                                SwipeToDismissBoxValue.Settled -> Color.Transparent
                            }
                            val align = if (dir == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(bgColor, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 20.dp),
                                contentAlignment = align,
                            ) {
                                when (dir) {
                                    SwipeToDismissBoxValue.StartToEnd -> Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        MenuTrashIcon(tint = GoszColors.OnAirCrimson)
                                        Text("Delete", color = GoszColors.OnAirCrimson, style = MaterialTheme.typography.labelLarge)
                                    }
                                    SwipeToDismissBoxValue.EndToStart -> Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text("Enhance", color = GoszColors.CloudWhite, style = MaterialTheme.typography.labelLarge)
                                        MagicWandIcon(tint = GoszColors.CloudWhite)
                                    }
                                    SwipeToDismissBoxValue.Settled -> Unit
                                }
                            }
                        },
                    ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                if (!isActive && playbackState.recordingId != null) {
                                    onDismissPlayback()
                                }
                            },
                        colors = CardDefaults.cardColors(containerColor = GoszColors.CardGraphite),
                        border = BorderStroke(
                            1.dp,
                            if (isActive) GoszColors.HeritageBlue else GoszColors.MutedSteel,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(12.dp).animateContentSize()) {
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
                                        text = "${formatDuration(item.durationMs)} · ${formatShortDate(item.createdAtMs)}",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = JetBrainsMonoFamily,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = GoszColors.CoolAsh,
                                    )
                                }
                                Box {
                                    IconButton(
                                        onClick = { menuExpanded = true },
                                        modifier = Modifier.semantics { contentDescription = "More options" },
                                    ) {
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
                                            text = { Text("Rename") },
                                            onClick = {
                                                menuExpanded = false
                                                pendingRename = item
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Transcribe") },
                                            onClick = {
                                                menuExpanded = false
                                                onTranscribe(item)
                                            },
                                        )
                                        if (!item.transcriptPath.isNullOrBlank()) {
                                            DropdownMenuItem(
                                                text = { Text("View / Edit Transcript") },
                                                onClick = {
                                                    menuExpanded = false
                                                    pendingTranscriptEdit = item
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("AI Drafts") },
                                            onClick = {
                                                menuExpanded = false
                                                pendingDrafts = item
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Export") },
                                            leadingIcon = { ShareIcon(tint = GoszColors.HeritageBlue) },
                                            onClick = {
                                                menuExpanded = false
                                                onShare(item)
                                            },
                                        )
                                        HorizontalDivider()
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
                                            leadingIcon = { MenuTrashIcon(tint = GoszColors.OnAirCrimson) },
                                            onClick = {
                                                menuExpanded = false
                                                pendingDelete = item
                                            },
                                        )
                                    }
                                }
                            }
                            val sourceTag = when {
                                item.micLabel.equals("Wear OS", ignoreCase = true) -> "Watch" to GoszColors.HeritageBlue
                                item.micLabel.equals("Imported", ignoreCase = true) -> "ext" to GoszColors.CoolAsh
                                else -> null
                            }
                            val uploadTag = when (item.uploadStatus.uppercase()) {
                                "DRAFT" -> "Draft" to GoszColors.CoolAsh
                                "PUBLISHED", "UPLOADED" -> "Published" to GoszColors.HeritageBlue
                                "FAILED" -> "Upload failed" to GoszColors.OnAirCrimson
                                else -> null
                            }
                            val hasTags = sourceTag != null || hasProcessed || item.transcriptPath != null || uploadTag != null
                            if (hasTags) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
                                ) {
                                    sourceTag?.let { (label, color) ->
                                        StatusTag(label, color)
                                    }
                                    if (hasProcessed) {
                                        StatusTag("Enhanced", GoszColors.AcidLime)
                                    }
                                    if (item.transcriptPath != null) {
                                        StatusTag("Transcribed", GoszColors.ElectricViolet)
                                    }
                                    uploadTag?.let { (label, color) ->
                                        StatusTag(label, color)
                                    }
                                }
                            }
                            if (item.uploadStatus.equals("FAILED", ignoreCase = true)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp),
                                ) {
                                    Text(
                                        text = item.uploadError ?: "Upload failed",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = GoszColors.OnAirCrimson,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = { pendingUpload = item }) {
                                        Text("Retry", color = GoszColors.HeritageBlue)
                                    }
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                            ) {
                                IconButton(
                                    onClick = { onTogglePlay(item, selectedMode) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .background(color = GoszColors.HeritageBlue, shape = CircleShape)
                                        .semantics { contentDescription = if (isPlaying) "Pause" else "Play" },
                                ) {
                                    PlayPauseIcon(
                                        isPlaying = isPlaying,
                                        tint = GoszColors.CloudWhite,
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    IconButton(
                                        onClick = { onProcess(item) },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .background(color = GoszColors.HeritageBlue.copy(alpha = 0.14f), shape = CircleShape)
                                            .semantics { contentDescription = "Process" },
                                    ) {
                                        MagicWandIcon(tint = GoszColors.HeritageBlue)
                                    }
                                    IconButton(
                                        onClick = { pendingUpload = item },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .background(color = GoszColors.HeritageBlue.copy(alpha = 0.14f), shape = CircleShape)
                                            .semantics { contentDescription = "Upload" },
                                    ) {
                                        UploadIcon(tint = GoszColors.HeritageBlue)
                                    }
                                }
                            }
                            if (isActive && playbackState.errorMessage != null) {
                                Text(
                                    text = playbackState.errorMessage,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            val pct = uploadProgress[item.id]
                            AnimatedVisibility(visible = pct != null) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "Uploading ${pct ?: 0}%",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFamily,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = GoszColors.HeritageBlue,
                                    )
                                    LinearProgressIndicator(
                                        progress = { ((pct ?: 0) / 100f).coerceIn(0f, 1f) },
                                        color = GoszColors.HeritageBlue,
                                        trackColor = GoszColors.MutedSteel,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            if (isActive && playbackState.durationMs > 0) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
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
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = if (hasProcessed) Arrangement.SpaceBetween else Arrangement.End,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (hasProcessed) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = "Enhanced",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = GoszColors.CloudWhite,
                                            )
                                            Switch(
                                                checked = selectedMode == AudioMode.PROCESSED,
                                                onCheckedChange = { enabled ->
                                                    val newMode = if (enabled) AudioMode.PROCESSED else AudioMode.RAW
                                                    preferredModes[item.id] = newMode
                                                    onSwitchAudioMode(item, newMode)
                                                },
                                                colors = SwitchDefaults.colors(
                                                    checkedThumbColor = GoszColors.CloudWhite,
                                                    checkedTrackColor = GoszColors.HeritageBlue,
                                                    uncheckedTrackColor = GoszColors.MutedSteel,
                                                    uncheckedThumbColor = GoszColors.CloudWhite.copy(alpha = 0.85f),
                                                    uncheckedBorderColor = GoszColors.CoolAsh.copy(alpha = 0.7f),
                                                ),
                                                modifier = Modifier.scale(0.8f),
                                            )
                                        }
                                    }
                                    Box {
                                        var speedMenuOpen by remember { mutableStateOf(false) }
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = GoszColors.HeritageBlue.copy(alpha = 0.16f),
                                            border = BorderStroke(1.dp, GoszColors.HeritageBlue.copy(alpha = 0.65f)),
                                            modifier = Modifier
                                                .clickable { speedMenuOpen = true }
                                                .semantics {
                                                    contentDescription = "Playback speed ${formatSpeedLabel(playbackState.speed)}"
                                                },
                                        ) {
                                            Text(
                                                text = formatSpeedLabel(playbackState.speed),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = JetBrainsMonoFamily,
                                                    fontFeatureSettings = "tnum",
                                                ),
                                                color = GoszColors.CloudWhite,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = speedMenuOpen,
                                            onDismissRequest = { speedMenuOpen = false },
                                        ) {
                                            PlaybackState.SPEED_OPTIONS.forEach { spd ->
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            text = formatSpeedLabel(spd),
                                                            color = if (spd == playbackState.speed) GoszColors.AcidLime else GoszColors.CloudWhite,
                                                        )
                                                    },
                                                    onClick = {
                                                        speedMenuOpen = false
                                                        onSetPlaybackSpeed(spd)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
            }
        }
    }
    FloatingActionButton(
        onClick = onImportAudio,
        containerColor = GoszColors.HeritageBlue,
        contentColor = GoszColors.CloudWhite,
        shape = CircleShape,
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(20.dp)
            .semantics { contentDescription = "Import audio file" },
    ) {
        Text("+", style = MaterialTheme.typography.headlineSmall)
    }
    }

    pendingTranscriptEdit?.let { target ->
        val path = target.transcriptPath
        val transcriptFile = remember(path) { path?.let(::File) }
        var text by remember(path) { mutableStateOf("") }
        var loadError by remember(path) { mutableStateOf<String?>(null) }
        var saveError by remember(path) { mutableStateOf<String?>(null) }
        var loading by remember(path) { mutableStateOf(true) }
        var saving by remember(path) { mutableStateOf(false) }

        LaunchedEffect(path) {
            if (transcriptFile == null) {
                loadError = "Transcript path is empty."
                loading = false
            } else {
                val res = withContext(Dispatchers.IO) { runCatching { transcriptFile.readText() } }
                res.onSuccess { text = it }
                    .onFailure { loadError = it.message ?: "Could not read transcript file." }
                loading = false
            }
        }

        AlertDialog(
            onDismissRequest = { if (!saving) pendingTranscriptEdit = null },
            title = { Text(transcriptFile?.name ?: "Transcript") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        loading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        loadError != null -> Text(loadError!!, color = GoszColors.OnAirCrimson)
                        else -> {
                            OutlinedTextField(
                                value = text,
                                onValueChange = {
                                    text = it
                                    saveError = null
                                },
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 200.dp, max = 380.dp),
                            )
                            saveError?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = GoszColors.OnAirCrimson)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (loadError == null && !loading && transcriptFile != null) {
                    TextButton(
                        enabled = !saving,
                        onClick = {
                            saving = true
                            saveError = null
                            ioScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching { transcriptFile.writeText(text) }
                                }
                                saving = false
                                res.onSuccess { pendingTranscriptEdit = null }
                                    .onFailure { saveError = it.message ?: "Failed to save transcript." }
                            }
                        },
                    ) {
                        Text(if (saving) "Saving..." else "Save", color = GoszColors.AcidLime)
                    }
                } else {
                    TextButton(onClick = { pendingTranscriptEdit = null }) {
                        Text("Close")
                    }
                }
            },
            dismissButton = if (loadError == null && !loading) {
                {
                    TextButton(enabled = !saving, onClick = { pendingTranscriptEdit = null }) {
                        Text("Cancel")
                    }
                }
            } else {
                null
            },
        )
    }

    pendingDrafts?.let { target ->
        val liveTarget = recordings.firstOrNull { it.id == target.id } ?: target
        val hasTitle = !liveTarget.titleDraft.isNullOrBlank()
        val hasSummary = !liveTarget.summaryDraft.isNullOrBlank()
        val hasTranscript = !liveTarget.transcriptPath.isNullOrBlank()
        var generating by remember(liveTarget.id) { mutableStateOf(false) }
        var genMessage by remember(liveTarget.id) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { pendingDrafts = null },
            title = { Text("AI Drafts (Gemini Nano)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        enabled = hasTranscript && !generating,
                        onClick = {
                            generating = true
                            genMessage = "Generating with Gemini Nano..."
                            onGenerateAiDrafts(liveTarget) { msg ->
                                generating = false
                                genMessage = msg
                            }
                        },
                        border = BorderStroke(1.dp, GoszColors.ElectricViolet.copy(alpha = 0.7f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = GoszColors.ElectricViolet),
                    ) { Text(if (generating) "Generating..." else "Generate with Nano") }
                    if (!hasTranscript) {
                        Text(
                            text = "Transcribe this recording first to generate drafts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = GoszColors.CoolAsh,
                        )
                    }
                    genMessage?.let { msg ->
                        Text(text = msg, style = MaterialTheme.typography.bodySmall, color = GoszColors.AcidLime)
                    }
                    if (!hasTitle && !hasSummary) {
                        Text(
                            text = "No AI drafts yet.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        if (hasTitle) {
                            Text("Suggested Title", style = MaterialTheme.typography.labelMedium, color = GoszColors.ElectricViolet)
                            Text(liveTarget.titleDraft.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                            TextButton(
                                onClick = {
                                    onApplyAiDrafts(liveTarget, liveTarget.titleDraft, null)
                                    pendingDrafts = null
                                },
                            ) { Text("Apply Title") }
                        }
                        if (hasSummary) {
                            Text("Suggested Description", style = MaterialTheme.typography.labelMedium, color = GoszColors.ElectricViolet)
                            Text(liveTarget.summaryDraft.orEmpty(), style = MaterialTheme.typography.bodySmall)
                            TextButton(
                                onClick = {
                                    onApplyAiDrafts(liveTarget, null, liveTarget.summaryDraft)
                                    pendingDrafts = null
                                },
                            ) { Text("Apply Description") }
                        }
                    }
                }
            },
            confirmButton = {
                if (hasTitle || hasSummary) {
                    TextButton(
                        onClick = {
                            onApplyAiDrafts(liveTarget, liveTarget.titleDraft, liveTarget.summaryDraft)
                            pendingDrafts = null
                        },
                    ) { Text("Apply Both") }
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDrafts = null }) { Text("Close") }
            },
        )
    }

    pendingRename?.let { target ->
        var newTitle by remember(target.id) { mutableStateOf(target.title.ifBlank { target.stem }) }
        AlertDialog(
            onDismissRequest = { pendingRename = null },
            title = { Text("Rename recording") },
            text = {
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newTitle.isNotBlank(),
                    onClick = {
                        onRename(target, newTitle.trim())
                        pendingRename = null
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRename = null }) { Text("Cancel") }
            },
        )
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
                ) { Text("Delete", color = GoszColors.OnAirCrimson) }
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
            onGenerateAiDrafts = { cb -> onGenerateAiDrafts(liveTarget, cb) },
            onEnhanceNow = {
                pendingUpload = null
                onProcess(liveTarget)
            },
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
    onGenerateAiDrafts: ((String?) -> Unit) -> Unit = { cb -> cb("Unavailable") },
    onEnhanceNow: () -> Unit = {},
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
    val processedIsMp3 = recording.processedPath?.endsWith(".mp3", ignoreCase = true) == true
    var useProcessed by remember(recording.id, hasProcessed) { mutableStateOf(hasProcessed) }
    var saveAsDraft by remember { mutableStateOf(false) } // Default: publish now
    var title by remember {
        mutableStateOf(
            recording.title.ifBlank { recording.titleDraft.orEmpty() }.ifBlank { recording.stem },
        )
    }
    var showMore by remember { mutableStateOf(false) }
    var description by remember {
        mutableStateOf(recording.description.ifBlank { recording.summaryDraft.orEmpty() })
    }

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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (hasProcessed) "Enhanced" else "Enhanced (none)",
                        color = if (hasProcessed) GoszColors.CloudWhite else GoszColors.CoolAsh,
                    )
                    Switch(
                        checked = useProcessed && hasProcessed,
                        enabled = hasProcessed,
                        onCheckedChange = { useProcessed = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = GoszColors.CloudWhite,
                            checkedTrackColor = GoszColors.HeritageBlue,
                            uncheckedTrackColor = GoszColors.MutedSteel,
                            uncheckedThumbColor = GoszColors.CloudWhite.copy(alpha = 0.85f),
                            uncheckedBorderColor = GoszColors.CoolAsh.copy(alpha = 0.7f),
                        ),
                    )
                }

                if (!hasProcessed || !useProcessed || !processedIsMp3) {
                    val warningText = when {
                        !hasProcessed -> "Not enhanced in MP3 yet. Enhance first for best upload quality (raw WAV will be converted to MP3 on upload)."
                        !useProcessed -> "Raw audio selected. Enhanced MP3 is recommended (raw WAV will be converted to MP3 on upload)."
                        else -> "Enhanced file is not MP3 (${recording.processedPath?.substringAfterLast('.')?.uppercase()}). It will be converted to MP3 on upload."
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = warningText,
                            style = MaterialTheme.typography.bodySmall,
                            color = GoszColors.OnAirCrimson,
                        )
                        if (!hasProcessed) {
                            OutlinedButton(onClick = onEnhanceNow) {
                                Text("Enhance now")
                            }
                        } else if (!useProcessed) {
                            OutlinedButton(onClick = { useProcessed = true }) {
                                Text("Use Enhanced")
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("As draft")
                    Switch(
                        checked = saveAsDraft,
                        onCheckedChange = { saveAsDraft = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = GoszColors.CloudWhite,
                            checkedTrackColor = GoszColors.HeritageBlue,
                            uncheckedTrackColor = GoszColors.MutedSteel,
                            uncheckedThumbColor = GoszColors.CloudWhite.copy(alpha = 0.85f),
                            uncheckedBorderColor = GoszColors.CoolAsh.copy(alpha = 0.7f),
                        ),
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
                    if (!recording.transcriptPath.isNullOrBlank()) {
                        var generatingNano by remember(recording.id) { mutableStateOf(false) }
                        var nanoNote by remember(recording.id) { mutableStateOf<String?>(null) }
                        OutlinedButton(
                            enabled = !generatingNano,
                            onClick = {
                                generatingNano = true
                                nanoNote = "Generating with Gemini Nano..."
                                onGenerateAiDrafts { msg ->
                                    generatingNano = false
                                    nanoNote = msg
                                }
                            },
                            border = BorderStroke(1.dp, GoszColors.ElectricViolet.copy(alpha = 0.7f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = GoszColors.ElectricViolet),
                        ) { Text(if (generatingNano) "Generating..." else "Generate with Nano") }
                        nanoNote?.let { note ->
                            Text(text = note, style = MaterialTheme.typography.bodySmall, color = GoszColors.AcidLime)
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
                            episode = recording.episode,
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

@Composable
private fun StatusTag(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(0.5.dp, color.copy(alpha = 0.55f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun PlayPauseIcon(isPlaying: Boolean, tint: Color) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        if (isPlaying) {
            val barW = w * 0.24f
            val corner = CornerRadius(w * 0.06f, w * 0.06f)
            drawRoundRect(color = tint, topLeft = Offset(w * 0.18f, h * 0.14f), size = Size(barW, h * 0.72f), cornerRadius = corner)
            drawRoundRect(color = tint, topLeft = Offset(w * 0.58f, h * 0.14f), size = Size(barW, h * 0.72f), cornerRadius = corner)
        } else {
            val path = Path().apply {
                moveTo(w * 0.22f, h * 0.12f)
                lineTo(w * 0.86f, h * 0.5f)
                lineTo(w * 0.22f, h * 0.88f)
                close()
            }
            drawPath(path = path, color = tint)
        }
    }
}

@Composable
private fun MagicWandIcon(tint: Color) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.1f
        // Wand shaft
        drawLine(
            color = tint,
            start = Offset(w * 0.16f, h * 0.84f),
            end = Offset(w * 0.68f, h * 0.32f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        // Sparkles at tip
        val spark = GoszColors.ElectricViolet
        drawLine(color = spark, start = Offset(w * 0.72f, h * 0.10f), end = Offset(w * 0.72f, h * 0.24f), strokeWidth = stroke * 0.7f, cap = StrokeCap.Round)
        drawLine(color = spark, start = Offset(w * 0.65f, h * 0.17f), end = Offset(w * 0.79f, h * 0.17f), strokeWidth = stroke * 0.7f, cap = StrokeCap.Round)
        drawLine(color = spark, start = Offset(w * 0.86f, h * 0.28f), end = Offset(w * 0.86f, h * 0.40f), strokeWidth = stroke * 0.6f, cap = StrokeCap.Round)
        drawLine(color = spark, start = Offset(w * 0.80f, h * 0.34f), end = Offset(w * 0.92f, h * 0.34f), strokeWidth = stroke * 0.6f, cap = StrokeCap.Round)
        drawCircle(color = spark, radius = w * 0.055f, center = Offset(w * 0.50f, h * 0.20f))
    }
}

@Composable
private fun MenuTrashIcon(tint: Color) {
    Canvas(modifier = Modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.09f
        drawLine(color = tint, start = Offset(w * 0.18f, h * 0.25f), end = Offset(w * 0.82f, h * 0.25f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.38f, h * 0.14f), end = Offset(w * 0.62f, h * 0.14f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.26f, h * 0.25f), end = Offset(w * 0.30f, h * 0.86f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.74f, h * 0.25f), end = Offset(w * 0.70f, h * 0.86f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.30f, h * 0.86f), end = Offset(w * 0.70f, h * 0.86f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.43f, h * 0.40f), end = Offset(w * 0.43f, h * 0.72f), strokeWidth = stroke * 0.8f, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.57f, h * 0.40f), end = Offset(w * 0.57f, h * 0.72f), strokeWidth = stroke * 0.8f, cap = StrokeCap.Round)
    }
}

@Composable
private fun UploadIcon(tint: Color) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.09f
        val cx = w * 0.5f
        // Up arrow
        drawLine(color = tint, start = Offset(cx, h * 0.65f), end = Offset(cx, h * 0.16f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.3f, h * 0.36f), end = Offset(cx, h * 0.16f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.7f, h * 0.36f), end = Offset(cx, h * 0.16f), strokeWidth = stroke, cap = StrokeCap.Round)
        // Tray
        drawLine(color = tint, start = Offset(w * 0.18f, h * 0.66f), end = Offset(w * 0.18f, h * 0.84f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.18f, h * 0.84f), end = Offset(w * 0.82f, h * 0.84f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.82f, h * 0.66f), end = Offset(w * 0.82f, h * 0.84f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun ShareIcon(tint: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val r = w * 0.12f
        val left = Offset(w * 0.22f, h * 0.5f)
        val topRight = Offset(w * 0.78f, h * 0.2f)
        val bottomRight = Offset(w * 0.78f, h * 0.8f)
        val stroke = w * 0.09f
        drawLine(color = tint, start = left, end = topRight, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = left, end = bottomRight, strokeWidth = stroke, cap = StrokeCap.Round)
        drawCircle(color = tint, radius = r, center = left)
        drawCircle(color = tint, radius = r, center = topRight)
        drawCircle(color = tint, radius = r, center = bottomRight)
    }
}

private fun formatSpeedLabel(speed: Float): String = when (speed) {
    1.0f -> "1x"
    2.0f -> "2x"
    else -> "${speed}x"
}

private fun formatMs(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
}

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

private fun formatShortDate(epochMs: Long): String =
    SimpleDateFormat("MMM d", Locale.US).format(Date(epochMs))
