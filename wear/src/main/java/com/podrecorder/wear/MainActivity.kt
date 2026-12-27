package com.podrecorder.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Card
import androidx.wear.compose.material.CardDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val BgBlack = Color(0xFF000000)
private val SurfaceCard = Color(0xFF14141A)
private val OnAirCrimson = Color(0xFFE53935)
private val HeritageBlue = Color(0xFF3B82F6)
private val SentGreen = Color(0xFF22C55E)
private val MutedText = Color(0xFF9CA3AF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                WearPodRecorderApp()
            }
        }
    }
}

@Composable
private fun WearPodRecorderApp() {
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    val scope = rememberCoroutineScope()
    val recState by WearRecordingService.state.collectAsState()
    val lastSavedEvent by WearRecordingService.lastSavedEvent.collectAsState()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })

    var recordings by remember { mutableStateOf(WearRecordingsStore.listRecordings(context)) }
    var sendingStem by remember { mutableStateOf<String?>(null) }
    var transferProgress by remember { mutableStateOf<TransferProgress?>(null) }
    var activeTransferJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var cancelRequested by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<WatchRecording?>(null) }
    var pendingResend by remember { mutableStateOf<WatchRecording?>(null) }

    fun refreshList() {
        recordings = WearRecordingsStore.listRecordings(context)
    }

    fun startTransfer(item: WatchRecording) {
        if (sendingStem != null) return
        sendingStem = item.stem
        cancelRequested = false
        transferProgress = TransferProgress("Compressing FLAC…", 0f)
        statusText = null
        activeTransferJob = scope.launch {
            val res = WearTransferClient.sendToPhone(
                context = context,
                item = item,
                onProgress = { p -> transferProgress = p },
                isCancelled = { cancelRequested },
            )
            statusText = when (res) {
                TransferResult.Sent -> "Sent"
                TransferResult.SentDuplicate -> "Duplicate saved"
                TransferResult.Cancelled -> "Cancelled"
                TransferResult.NoPhoneConnected -> "Phone not connected"
                is TransferResult.Failed -> "Failed: ${res.reason}"
            }
            sendingStem = null
            transferProgress = null
            activeTransferJob = null
            refreshList()
            if ((res == TransferResult.Sent || res == TransferResult.SentDuplicate) &&
                WearTransferClient.syncSentStems(context)
            ) {
                refreshList()
            }
        }
    }

    // Keep watch screen awake during transfer so it doesn't dim/blur mid-send.
    DisposableEffect(sendingStem) {
        if (sendingStem != null) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(Unit) {
        if (WearTransferClient.syncSentStems(context)) {
            refreshList()
        }
    }

    // Auto-dismiss transient status messages after 5 seconds (keep visible while actively sending/checking).
    LaunchedEffect(statusText, sendingStem) {
        if (statusText != null && sendingStem == null) {
            kotlinx.coroutines.delay(5_000L)
            statusText = null
        }
    }

    fun dispatchService(action: String) {
        val intent = Intent(context, WearRecordingService::class.java).apply { this.action = action }
        if (action == WearRecordingService.ACTION_START) {
            ContextCompat.startForegroundService(context, intent)
        } else {
            context.startService(intent)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            dispatchService(WearRecordingService.ACTION_START)
        } else {
            statusText = "Mic permission denied"
        }
    }

    // Automatically jump to the Recordings page when Stop finishes saving.
    LaunchedEffect(lastSavedEvent) {
        if (lastSavedEvent > 0L) {
            refreshList()
            pagerState.animateScrollToPage(1)
        }
    }

    // Keep list fresh and sync SENT badges from the phone whenever user opens Recordings.
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage == 1) {
            refreshList()
            if (WearTransferClient.syncSentStems(context)) {
                refreshList()
            }
        }
    }

    Scaffold(
        timeText = { TimeText() },
        modifier = Modifier.background(BgBlack),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(BgBlack),
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                if (page == 0) {
                    RecordScreen(
                        state = recState,
                        onRecord = {
                            val hasMic = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasMic) {
                                dispatchService(WearRecordingService.ACTION_START)
                            } else {
                                val perms = buildList {
                                    add(Manifest.permission.RECORD_AUDIO)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }
                                permissionLauncher.launch(perms.toTypedArray())
                            }
                        },
                        onPauseToggle = {
                            val next = if (recState.phase == RecorderPhase.PAUSED) {
                                WearRecordingService.ACTION_RESUME
                            } else {
                                WearRecordingService.ACTION_PAUSE
                            }
                            dispatchService(next)
                        },
                        onStop = {
                            dispatchService(WearRecordingService.ACTION_STOP)
                        },
                    )
                } else {
                    RecordingsScreen(
                        recordings = recordings,
                        sendingStem = sendingStem,
                        transferProgress = transferProgress,
                        statusText = statusText,
                        onCancelSend = {
                            cancelRequested = true
                            activeTransferJob?.cancel()
                        },
                        onSend = { item ->
                            if (sendingStem != null) return@RecordingsScreen
                            if (item.isSent) {
                                pendingResend = item
                            } else {
                                sendingStem = item.stem
                                cancelRequested = false
                                transferProgress = TransferProgress("Checking phone…", 0f)
                                statusText = null
                                activeTransferJob = scope.launch {
                                    WearTransferClient.syncSentStems(context)
                                    val updated = WearRecordingsStore.listRecordings(context)
                                    recordings = updated
                                    val fresh = updated.firstOrNull { it.stem == item.stem } ?: item
                                    sendingStem = null
                                    transferProgress = null
                                    activeTransferJob = null
                                    if (cancelRequested) {
                                        statusText = "Cancelled"
                                    } else if (fresh.isSent) {
                                        pendingResend = fresh
                                    } else {
                                        startTransfer(fresh)
                                    }
                                }
                            }
                        },
                        onDeleteRequest = { pendingDelete = it },
                    )
                }
            }

            // Minimal 2-dot page indicator at the bottom edge.
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                repeat(2) { idx ->
                    Box(
                        modifier = Modifier
                            .size(if (pagerState.currentPage == idx) 7.dp else 5.dp)
                            .clip(CircleShape)
                            .background(if (pagerState.currentPage == idx) HeritageBlue else Color(0xFF4B5563)),
                    )
                }
            }

            pendingDelete?.let { target ->
                DeleteConfirmOverlay(
                    stem = target.stem,
                    onCancel = { pendingDelete = null },
                    onConfirm = {
                        WearRecordingsStore.deleteRecording(context, target)
                        pendingDelete = null
                        statusText = "Deleted"
                        refreshList()
                    },
                )
            }

            pendingResend?.let { target ->
                ConfirmActionOverlay(
                    title = "Already on phone",
                    subtitle = "Send another copy?",
                    confirmLabel = "Continue",
                    confirmColor = HeritageBlue,
                    onCancel = { pendingResend = null },
                    onConfirm = {
                        pendingResend = null
                        startTransfer(target)
                    },
                )
            }
        }
    }
}

@Composable
private fun RecordScreen(
    state: WearRecordingState,
    onRecord: () -> Unit,
    onPauseToggle: () -> Unit,
    onStop: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = formatDuration(state.elapsedMs),
            color = when (state.phase) {
                RecorderPhase.RECORDING -> Color.White
                RecorderPhase.PAUSED -> HeritageBlue
                RecorderPhase.IDLE -> MutedText
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = when {
                state.error != null -> state.error
                state.phase == RecorderPhase.PAUSED -> "PAUSED · ${state.formatLabel}"
                else -> state.formatLabel
            },
            color = if (state.error != null) OnAirCrimson else MutedText,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(14.dp))

        if (state.phase == RecorderPhase.IDLE) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(OnAirCrimson)
                    .clickable(onClick = onRecord),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "REC",
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Single-tap Stop button.
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(OnAirCrimson)
                        .clickable(onClick = onStop),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.size(18.dp)) {
                        drawRoundRect(
                            color = Color.White,
                            cornerRadius = CornerRadius(3.dp.toPx()),
                        )
                    }
                }

                // Pause / Resume toggle button.
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(HeritageBlue)
                        .clickable(onClick = onPauseToggle),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.phase == RecorderPhase.PAUSED) {
                        // Play triangle
                        Canvas(modifier = Modifier.size(20.dp)) {
                            val path = Path().apply {
                                moveTo(size.width * 0.22f, size.height * 0.12f)
                                lineTo(size.width * 0.88f, size.height * 0.5f)
                                lineTo(size.width * 0.22f, size.height * 0.88f)
                                close()
                            }
                            drawPath(path, Color.White)
                        }
                    } else {
                        // Pause bars
                        Canvas(modifier = Modifier.size(18.dp)) {
                            val barW = size.width * 0.28f
                            drawRoundRect(
                                color = Color.White,
                                topLeft = Offset(size.width * 0.14f, 0f),
                                size = Size(barW, size.height),
                                cornerRadius = CornerRadius(2.dp.toPx()),
                            )
                            drawRoundRect(
                                color = Color.White,
                                topLeft = Offset(size.width * 0.58f, 0f),
                                size = Size(barW, size.height),
                                cornerRadius = CornerRadius(2.dp.toPx()),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordingsScreen(
    recordings: List<WatchRecording>,
    sendingStem: String?,
    transferProgress: TransferProgress?,
    statusText: String?,
    onCancelSend: () -> Unit,
    onSend: (WatchRecording) -> Unit,
    onDeleteRequest: (WatchRecording) -> Unit,
) {
    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 26.dp, bottom = 28.dp, start = 10.dp, end = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Text(
                text = "Recordings",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (!statusText.isNullOrBlank()) {
            item {
                Text(
                    text = statusText,
                    color = if (statusText.startsWith("Failed") || statusText.contains("not connected")) {
                        OnAirCrimson
                    } else {
                        HeritageBlue
                    },
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (recordings.isEmpty()) {
            item {
                Text(
                    text = "No recordings yet.\nSwipe right to record.",
                    color = MutedText,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        } else {
            items(recordings, key = { it.stem }) { item ->
                val isBusy = sendingStem == item.stem
                Card(
                    onClick = {},
                    backgroundPainter = CardDefaults.cardBackgroundPainter(
                        startBackgroundColor = SurfaceCard,
                        endBackgroundColor = SurfaceCard,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = formatTimestamp(item.createdAtMs),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${formatDuration(item.durationMs)} · ${formatSizeMb(item.sizeBytes)} · ${item.formatLabel}",
                            color = MutedText,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.isSent) {
                            Spacer(Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(SentGreen.copy(alpha = 0.18f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "Sent",
                                    color = SentGreen,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        if (isBusy && transferProgress != null) {
                            val pct = (transferProgress.fraction * 100f).toInt().coerceIn(0, 100)
                            Text(
                                text = "${transferProgress.phaseLabel} $pct%",
                                color = HeritageBlue,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(Color(0xFF27272A)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(transferProgress.fraction.coerceIn(0.03f, 1f))
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(HeritageBlue),
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = onCancelSend,
                                colors = ButtonDefaults.buttonColors(
                                    backgroundColor = Color(0xFF3F3F46),
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(34.dp),
                            ) {
                                Text("Cancel", fontSize = 11.sp, maxLines = 1)
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { onSend(item) },
                                    enabled = sendingStem == null,
                                    colors = ButtonDefaults.buttonColors(
                                        backgroundColor = HeritageBlue,
                                        contentColor = Color.White,
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp),
                                ) {
                                    Text(
                                        text = if (item.isSent) "Resend" else "Send",
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                }
                                Button(
                                    onClick = { onDeleteRequest(item) },
                                    enabled = sendingStem == null,
                                    colors = ButtonDefaults.buttonColors(
                                        backgroundColor = OnAirCrimson,
                                        contentColor = Color.White,
                                    ),
                                    modifier = Modifier
                                        .width(42.dp)
                                        .height(34.dp),
                                ) {
                                    TrashIcon(modifier = Modifier.size(16.dp), color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteConfirmOverlay(
    stem: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    ConfirmActionOverlay(
        title = "Delete recording?",
        subtitle = stem,
        confirmLabel = "Delete",
        confirmColor = OnAirCrimson,
        onCancel = onCancel,
        onConfirm = onConfirm,
    )
}

@Composable
private fun ConfirmActionOverlay(
    title: String,
    subtitle: String,
    confirmLabel: String,
    confirmColor: Color,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xEE000000))
            .padding(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Text(
                text = subtitle,
                color = MutedText,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onCancel,
                    colors = ButtonDefaults.buttonColors(
                        backgroundColor = Color(0xFF27272A),
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.height(36.dp),
                ) {
                    Text("Cancel", fontSize = 11.sp)
                }
                Button(
                    onClick = onConfirm,
                    colors = ButtonDefaults.buttonColors(
                        backgroundColor = confirmColor,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.height(36.dp),
                ) {
                    Text(confirmLabel, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun TrashIcon(modifier: Modifier = Modifier, color: Color = Color.White) {
    Canvas(modifier = modifier) {
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(
            width = 1.6.dp.toPx(),
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            join = androidx.compose.ui.graphics.StrokeJoin.Round,
        )
        val w = size.width
        val h = size.height
        // Handle
        drawLine(color, Offset(w * 0.36f, h * 0.14f), Offset(w * 0.64f, h * 0.14f), strokeWidth = 1.6.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        // Lid
        drawLine(color, Offset(w * 0.16f, h * 0.27f), Offset(w * 0.84f, h * 0.27f), strokeWidth = 1.6.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        // Body
        val body = Path().apply {
            moveTo(w * 0.24f, h * 0.27f)
            lineTo(w * 0.29f, h * 0.86f)
            lineTo(w * 0.71f, h * 0.86f)
            lineTo(w * 0.76f, h * 0.27f)
        }
        drawPath(body, color = color, style = stroke)
        // Inner vertical lines
        drawLine(color, Offset(w * 0.43f, h * 0.43f), Offset(w * 0.44f, h * 0.73f), strokeWidth = 1.3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(color, Offset(w * 0.57f, h * 0.43f), Offset(w * 0.56f, h * 0.73f), strokeWidth = 1.3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", min, sec)
}

private fun formatTimestamp(ms: Long): String =
    SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(ms))

private fun formatSizeMb(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) String.format(Locale.US, "%.1fMB", mb) else "${bytes / 1024}KB"
}
