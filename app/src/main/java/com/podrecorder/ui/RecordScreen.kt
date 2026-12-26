package com.podrecorder.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.podrecorder.capture.MicCheckResult
import com.podrecorder.capture.MicOption
import com.podrecorder.capture.RecordingService
import com.podrecorder.capture.RecordingState
import com.podrecorder.capture.RecordingStatus
import com.podrecorder.data.VuMeterMode
import com.podrecorder.ui.theme.GoszColors
import com.podrecorder.ui.theme.JetBrainsMonoFamily
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun RecordScreen(
    state: RecordingState,
    selectedMic: MicOption?,
    vuMeterMode: VuMeterMode = VuMeterMode.OFF,
    availableMics: List<MicOption> = emptyList(),
    isCheckingMic: Boolean = false,
    micCheckProgress: Float = 0f,
    micCheckLiveDbfs: Float = -96f,
    micCheckResult: MicCheckResult? = null,
    headroomLabel: String = "",
    denoiserEnabled: Boolean = false,
    denoiserInstalled: Boolean = false,
    onCheckMic: () -> Unit = {},
    onDismissMicCheck: () -> Unit = {},
    onEnableDenoiser: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onSelectMic: (MicOption) -> Unit = {},
    onStartRecording: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val showLiveMeters = state.status == RecordingStatus.RECORDING || state.status == RecordingStatus.PAUSED
    val isActive = state.status == RecordingStatus.RECORDING
    var showBtWarning by remember { mutableStateOf(false) }
    var showMicPicker by remember { mutableStateOf(false) }
    var showHoldToStopHint by remember { mutableStateOf(false) }
    var clipLatched by remember { mutableStateOf(false) }
    var latchedPeakDbfs by remember { mutableFloatStateOf(-96f) }
    val haptics = LocalHapticFeedback.current

    LaunchedEffect(state.status) {
        if (state.status == RecordingStatus.IDLE || state.status == RecordingStatus.ERROR) {
            clipLatched = false
            latchedPeakDbfs = -96f
        }
    }
    LaunchedEffect(state.isClipping, state.peakDbfs) {
        if (state.isClipping && isActive) {
            if (!clipLatched) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            clipLatched = true
            if (state.peakDbfs > latchedPeakDbfs) {
                latchedPeakDbfs = state.peakDbfs
            }
        }
    }
    LaunchedEffect(micCheckResult) {
        if (micCheckResult != null) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    LaunchedEffect(showHoldToStopHint) {
        if (showHoldToStopHint) {
            delay(1800L)
            showHoldToStopHint = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Text(
            text = when (state.status) {
                RecordingStatus.IDLE -> "Ready"
                RecordingStatus.RECORDING -> "Recording"
                RecordingStatus.PAUSED -> "Paused"
                RecordingStatus.ERROR -> "Error"
            },
            style = MaterialTheme.typography.headlineMedium,
            color = when (state.status) {
                RecordingStatus.RECORDING -> GoszColors.OnAirCrimson
                RecordingStatus.PAUSED -> GoszColors.HeritageBlue
                else -> GoszColors.CloudWhite
            },
        )
        AnimatedVisibility(visible = showLiveMeters) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = GoszColors.CardGraphite,
                border = BorderStroke(1.dp, GoszColors.HeritageBlue.copy(alpha = 0.65f)),
            ) {
                Text(
                    text = formatElapsed(state.elapsedMs),
                    style = MaterialTheme.typography.displayMedium.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = GoszColors.CloudWhite,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
            if (isActive || clipLatched) {
                val showClip = state.isClipping || clipLatched
                val displayPeak = if (clipLatched && latchedPeakDbfs > state.peakDbfs) latchedPeakDbfs else state.peakDbfs
                Text(
                    text = if (showClip) {
                        "CLIP • ${String.format(Locale.US, "%.1f", displayPeak)} dBFS (tap to clear)"
                    } else {
                        "${String.format(Locale.US, "%.1f", state.peakDbfs)} dBFS"
                    },
                    color = if (showClip) GoszColors.OnAirCrimson else GoszColors.HeritageBlue,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontFeatureSettings = "tnum",
                    ),
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .clickable(enabled = clipLatched) {
                            clipLatched = false
                            latchedPeakDbfs = -96f
                        },
                )
            }
            Spacer(Modifier.height(16.dp))
            when (vuMeterMode) {
                VuMeterMode.ANALOG -> {
                    AnalogVuMeter(
                        rmsDbfs = if (isActive) state.rmsDbfs else -96f,
                        peakDbfs = if (isActive) state.peakDbfs else -96f,
                        isActive = isActive,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(116.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                }
                VuMeterMode.LED_BAR -> {
                    LedBarVuMeter(
                        rmsDbfs = if (isActive) state.rmsDbfs else -96f,
                        peakDbfs = if (isActive) state.peakDbfs else -96f,
                        isActive = isActive,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                }
                VuMeterMode.OFF -> Unit
            }
            LiveWaveform(
                samples = state.waveformSamples,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp),
            )
            }
        }
        Spacer(Modifier.height(20.dp))

        state.errorMessage?.let { msg ->
            Text(
                text = msg,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
        }

        Spacer(Modifier.height(36.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (state.status) {
                RecordingStatus.IDLE, RecordingStatus.ERROR -> {
                    RoundRecordButton(
                        contentDescription = "Record",
                        isStopShape = false,
                        onClick = {
                            if (selectedMic?.isLowResWarning == true) {
                                showBtWarning = true
                            } else {
                                onStartRecording()
                            }
                        },
                    )
                }
                RecordingStatus.RECORDING -> {
                    RoundRecordButton(
                        contentDescription = "Stop (hold to stop)",
                        isStopShape = true,
                        holdToTrigger = true,
                        onEarlyRelease = { showHoldToStopHint = true },
                        onClick = onStop,
                    )
                    SecondaryRoundButton(
                        label = "II",
                        contentDescription = "Pause",
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPause()
                        },
                    )
                }
                RecordingStatus.PAUSED -> {
                    RoundRecordButton(
                        contentDescription = "Stop (hold to stop)",
                        isStopShape = true,
                        holdToTrigger = true,
                        onEarlyRelease = { showHoldToStopHint = true },
                        onClick = onStop,
                    )
                    SecondaryRoundButton(
                        label = "▶",
                        contentDescription = "Resume",
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onResume()
                        },
                    )
                }
            }
        }
        AnimatedVisibility(visible = showHoldToStopHint && showLiveMeters) {
            Text(
                text = "Hold to stop",
                style = MaterialTheme.typography.labelSmall,
                color = GoszColors.CoolAsh,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        if (!showLiveMeters) {
            if (headroomLabel.isNotBlank()) {
                Text(
                    text = headroomLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontFeatureSettings = "tnum",
                    ),
                    color = GoszColors.CoolAsh,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            if (isCheckingMic) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 10.dp),
                ) {
                    Text(
                        text = "Checking room... ${String.format(Locale.US, "%.1f", micCheckLiveDbfs)} dBFS",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = JetBrainsMonoFamily,
                            fontFeatureSettings = "tnum",
                        ),
                        color = GoszColors.HeritageBlue,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    LinearProgressIndicator(
                        progress = { micCheckProgress.coerceIn(0f, 1f) },
                        color = GoszColors.HeritageBlue,
                        trackColor = GoszColors.MutedSteel,
                        modifier = Modifier.fillMaxWidth(0.55f),
                    )
                }
            }
            AssistChip(
                onClick = onCheckMic,
                border = BorderStroke(1.dp, GoszColors.ElectricViolet.copy(alpha = 0.65f)),
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = GoszColors.CardGraphite,
                    labelColor = GoszColors.CloudWhite,
                ),
                label = { Text(if (isCheckingMic) "Cancel Check" else "Check Mic") },
            )
            Spacer(Modifier.height(6.dp))
        }
        val micText = state.activeMicLabel.ifBlank { selectedMic?.label ?: "Default Microphone" }
        val canPickMic = !showLiveMeters && availableMics.isNotEmpty()
        AssistChip(
            onClick = { if (canPickMic) showMicPicker = true },
            modifier = Modifier.semantics {
                contentDescription = if (canPickMic) {
                    "Microphone: $micText, tap to change"
                } else {
                    "Microphone: $micText"
                }
            },
            border = BorderStroke(1.dp, GoszColors.HeritageBlue.copy(alpha = 0.7f)),
            colors = AssistChipDefaults.assistChipColors(
                containerColor = GoszColors.CardGraphite,
                labelColor = GoszColors.CloudWhite,
            ),
            label = {
                Text(
                    if (selectedMic?.isLowResWarning == true || state.activeMicLowResWarning) {
                        "$micText (Low-Res BT)"
                    } else {
                        micText
                    },
                )
            },
        )
    }

    micCheckResult?.let { res ->
        val isNoisy = res.rmsDbfs > -42f
        val accentColor = when {
            res.isClipping -> GoszColors.OnAirCrimson
            isNoisy -> GoszColors.ElectricViolet
            else -> GoszColors.AcidLime
        }
        val showDenoiserOffer = isNoisy && !denoiserEnabled
        AlertDialog(
            onDismissRequest = onDismissMicCheck,
            title = { Text("Mic Check Result") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = res.verdict,
                        style = MaterialTheme.typography.titleSmall,
                        color = accentColor,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "Noise floor: %.1f dBFS  •  Peak: %.1f dBFS",
                            res.rmsDbfs,
                            res.peakDbfs,
                        ),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = JetBrainsMonoFamily,
                            fontFeatureSettings = "tnum",
                        ),
                        color = GoszColors.CloudWhite,
                    )
                    if (showDenoiserOffer) {
                        Text(
                            text = if (denoiserInstalled) {
                                "Background noise is high. Would you like to enable AI Speech Enhancement (DeepFilterNet3)?"
                            } else {
                                "Background noise is high. Download DeepFilterNet3 in Settings to reduce noise during processing."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = GoszColors.CoolAsh,
                        )
                    }
                }
            },
            confirmButton = {
                if (showDenoiserOffer) {
                    TextButton(
                        onClick = {
                            if (denoiserInstalled) onEnableDenoiser() else onOpenSettings()
                            onDismissMicCheck()
                        },
                    ) {
                        Text(
                            if (denoiserInstalled) "Enable DeepFilterNet3" else "Open Settings",
                            color = GoszColors.AcidLime,
                        )
                    }
                } else {
                    TextButton(onClick = onDismissMicCheck) {
                        Text("OK", color = GoszColors.HeritageBlue)
                    }
                }
            },
            dismissButton = if (showDenoiserOffer) {
                {
                    TextButton(onClick = onDismissMicCheck) {
                        Text("Dismiss")
                    }
                }
            } else {
                null
            },
        )
    }

    if (showMicPicker) {
        AlertDialog(
            onDismissRequest = { showMicPicker = false },
            title = { Text("Select Microphone") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    availableMics.forEach { mic ->
                        val isSelected = mic.id == selectedMic?.id
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) GoszColors.HeritageBlue.copy(alpha = 0.2f) else Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectMic(mic)
                                    showMicPicker = false
                                },
                        ) {
                            Text(
                                text = if (mic.isLowResWarning) "${mic.label} (Low-Res BT)" else mic.label,
                                color = if (isSelected) GoszColors.HeritageBlue else GoszColors.CloudWhite,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMicPicker = false }) { Text("Close") }
            },
        )
    }

    if (showBtWarning) {
        AlertDialog(
            onDismissRequest = { showBtWarning = false },
            title = { Text("Low-resolution Bluetooth mic") },
            text = {
                Text("Bluetooth microphones cap capture at 8–16 kHz mono instead of 48 kHz / 24-bit PCM. Record anyway?")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBtWarning = false
                        onStartRecording()
                    },
                ) {
                    Text("Record Anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBtWarning = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun AnalogVuMeter(
    rmsDbfs: Float,
    peakDbfs: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    // Map -20..+3 VU (0 VU = -14 dBFS) to normalized [0, 1].
    val vu = if (isActive) RecordingService.dbfsToVu(rmsDbfs) else -20f
    val targetNorm = ((vu + 20f) / 23f).coerceIn(0f, 1f)
    val animatedNorm by animateFloatAsState(
        targetValue = targetNorm,
        animationSpec = tween(durationMillis = 80),
        label = "vu_needle",
    )
    val peakLit = isActive && peakDbfs >= -1.0f
    val dialSurface = Color(0xFFFDF6E3)
    val inkColor = Color(0xFF2B2B2B)
    val redZoneColor = Color(0xFFD32F2F)
    val ledOffColor = Color(0xFF5A2A2A)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = dialSurface,
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("VU  (0 VU = -14 dBFS)", style = MaterialTheme.typography.labelSmall, color = inkColor)
                Text(
                    text = if (peakLit) "● PEAK" else "○ PEAK",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (peakLit) redZoneColor else ledOffColor,
                )
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                val pivot = Offset(size.width / 2f, size.height * 1.18f)
                val radius = minOf(size.width * 0.44f, size.height * 1.05f)
                val arcRectTopLeft = Offset(pivot.x - radius, pivot.y - radius)
                val arcSize = Size(radius * 2f, radius * 2f)

                // Sweep from -135 deg (left, -20 VU) to -45 deg (right, +3 VU): 90 deg total.
                val startAngle = -135f
                val totalSweep = 90f
                val zeroVuFrac = 20f / 23f // 0 VU position on -20..+3 scale

                drawArc(
                    color = inkColor,
                    startAngle = startAngle,
                    sweepAngle = totalSweep * zeroVuFrac,
                    useCenter = false,
                    topLeft = arcRectTopLeft,
                    size = arcSize,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
                drawArc(
                    color = redZoneColor,
                    startAngle = startAngle + totalSweep * zeroVuFrac,
                    sweepAngle = totalSweep * (1f - zeroVuFrac),
                    useCenter = false,
                    topLeft = arcRectTopLeft,
                    size = arcSize,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                )

                // Tick marks at -20, -10, -7, -5, -3, 0, +3 VU.
                val ticks = listOf(-20f, -10f, -7f, -5f, -3f, 0f, 3f)
                for (tickVu in ticks) {
                    val frac = (tickVu + 20f) / 23f
                    val deg = startAngle + totalSweep * frac
                    val rad = deg * (PI / 180.0)
                    val inner = radius - 8.dp.toPx()
                    val outer = radius + 2.dp.toPx()
                    val tickColor = if (tickVu >= 0f) redZoneColor else inkColor
                    drawLine(
                        color = tickColor,
                        start = Offset(
                            pivot.x + (cos(rad) * inner).toFloat(),
                            pivot.y + (sin(rad) * inner).toFloat(),
                        ),
                        end = Offset(
                            pivot.x + (cos(rad) * outer).toFloat(),
                            pivot.y + (sin(rad) * outer).toFloat(),
                        ),
                        strokeWidth = if (tickVu == 0f) 2.5.dp.toPx() else 1.5.dp.toPx(),
                    )
                }

                // Needle
                val needleDeg = startAngle + totalSweep * animatedNorm
                val needleRad = needleDeg * (PI / 180.0)
                val needleLen = radius - 2.dp.toPx()
                drawLine(
                    color = if (vu >= 0f) redZoneColor else inkColor,
                    start = pivot,
                    end = Offset(
                        pivot.x + (cos(needleRad) * needleLen).toFloat(),
                        pivot.y + (sin(needleRad) * needleLen).toFloat(),
                    ),
                    strokeWidth = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawCircle(color = inkColor, radius = 5.dp.toPx(), center = pivot)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("-20", style = MaterialTheme.typography.labelSmall, color = inkColor)
                Text("-10", style = MaterialTheme.typography.labelSmall, color = inkColor)
                Text("-5", style = MaterialTheme.typography.labelSmall, color = inkColor)
                Text("0", style = MaterialTheme.typography.labelSmall, color = redZoneColor)
                Text("+3", style = MaterialTheme.typography.labelSmall, color = redZoneColor)
            }
        }
    }
}

@Composable
private fun LedBarVuMeter(
    rmsDbfs: Float,
    peakDbfs: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val segments = 30
    val rmsNorm = if (isActive) RecordingService.dbfsToBarHeight(rmsDbfs) else 0f
    val peakNorm = if (isActive) RecordingService.dbfsToBarHeight(peakDbfs) else 0f

    var heldPeakNorm by remember { mutableFloatStateOf(0f) }
    var heldPeakTimeMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(isActive, peakNorm) {
        if (!isActive) {
            heldPeakNorm = 0f
            heldPeakTimeMs = 0L
        } else if (peakNorm >= heldPeakNorm) {
            heldPeakNorm = peakNorm
            heldPeakTimeMs = System.currentTimeMillis()
        }
    }

    // 1.5-second hold followed by smooth decay.
    LaunchedEffect(isActive) {
        while (isActive) {
            delay(50L)
            val ageMs = System.currentTimeMillis() - heldPeakTimeMs
            if (ageMs > 1_500L && heldPeakNorm > rmsNorm) {
                heldPeakNorm = (heldPeakNorm - 0.03f).coerceAtLeast(rmsNorm)
            }
        }
    }

    val greenOn = Color(0xFF2E7D32)
    val yellowOn = Color(0xFFF9A825)
    val redOn = Color(0xFFD32F2F)
    val offColor = MaterialTheme.colorScheme.surfaceVariant

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp),
        ) {
            val gap = 2.dp.toPx()
            val segWidth = ((size.width - gap * (segments - 1)) / segments).coerceAtLeast(1f)
            val litCount = (rmsNorm * segments).toInt().coerceIn(0, segments)
            val peakIdx = if (heldPeakNorm > 0.02f) {
                ((heldPeakNorm * segments).toInt() - 1).coerceIn(0, segments - 1)
            } else {
                -1
            }

            for (i in 0 until segments) {
                // Segment dBFS midpoint across [-60, 0]
                val segDbfs = -60f + ((i + 0.5f) / segments) * 60f
                val activeColor = when {
                    segDbfs > -3f -> redOn
                    segDbfs > -12f -> yellowOn
                    else -> greenOn
                }
                val isLit = i < litCount || i == peakIdx
                drawRoundRect(
                    color = if (isLit) activeColor else offColor,
                    topLeft = Offset(i * (segWidth + gap), 0f),
                    size = Size(segWidth, size.height),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("-60", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("-36", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("-18", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("-12", style = MaterialTheme.typography.labelSmall, color = yellowOn)
            Text("-3", style = MaterialTheme.typography.labelSmall, color = redOn)
            Text("0 dB", style = MaterialTheme.typography.labelSmall, color = redOn)
        }
    }
}

@Composable
private fun LiveWaveform(samples: List<Float>, modifier: Modifier = Modifier) {
    val barCount = 72
    val normalColor = GoszColors.HeritageBlue
    val hotColor = GoszColors.AcidLime
    val clipColor = GoszColors.OnAirCrimson
    val idleColor = GoszColors.GraphiteHover

    Canvas(modifier = modifier) {
        val gap = 2.dp.toPx()
        val barWidth = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(1f)
        val centerY = size.height / 2f
        val pad = barCount - samples.size

        for (i in 0 until barCount) {
            val amp = if (i < pad) 0f else samples[i - pad].coerceIn(0f, 1f)
            val barHeight = (amp * size.height).coerceAtLeast(4.dp.toPx())
            val color = when {
                amp >= 0.99f -> clipColor // >= -0.5 dBFS
                amp >= 0.90f -> hotColor  // >= -6 dBFS
                amp > 0.02f -> normalColor
                else -> idleColor
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(i * (barWidth + gap), centerY - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

@Composable
private fun RoundRecordButton(
    contentDescription: String,
    isStopShape: Boolean,
    holdToTrigger: Boolean = false,
    holdDurationMs: Long = 450L,
    onEarlyRelease: () -> Unit = {},
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var holdProgress by remember { mutableFloatStateOf(0f) }

    val baseModifier = Modifier
        .size(96.dp)
        .clip(CircleShape)
        .semantics {
            this.contentDescription = contentDescription
            this.role = Role.Button
            if (holdToTrigger) {
                onClick {
                    onClick()
                    true
                }
            }
        }
    val interactiveModifier = if (holdToTrigger) {
        baseModifier.pointerInput(holdDurationMs) {
            detectTapGestures(
                onPress = {
                    var completed = false
                    val progressJob: Job = scope.launch {
                        val stepMs = 16L
                        var elapsed = 0L
                        while (elapsed < holdDurationMs) {
                            delay(stepMs)
                            elapsed += stepMs
                            holdProgress = (elapsed.toFloat() / holdDurationMs).coerceIn(0f, 1f)
                        }
                        completed = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onClick()
                    }
                    tryAwaitRelease()
                    progressJob.cancel()
                    holdProgress = 0f
                    if (!completed) onEarlyRelease()
                },
            )
        }
    } else {
        baseModifier.clickable {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        }
    }

    Surface(
        modifier = interactiveModifier,
        shape = CircleShape,
        color = GoszColors.CardGraphite,
        border = BorderStroke(4.dp, GoszColors.OnAirCrimson.copy(alpha = 0.85f)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (holdToTrigger && holdProgress > 0f) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeWidth = 4.dp.toPx()
                    drawArc(
                        color = GoszColors.AcidLime,
                        startAngle = -90f,
                        sweepAngle = 360f * holdProgress,
                        useCenter = false,
                        topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f),
                        size = Size(size.width - strokeWidth, size.height - strokeWidth),
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                    )
                }
            }
            if (isStopShape) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(GoszColors.OnAirCrimson),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(GoszColors.OnAirCrimson),
                )
            }
        }
    }
}

@Composable
private fun SecondaryRoundButton(
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .semantics {
                this.contentDescription = contentDescription
                this.role = Role.Button
            }
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = GoszColors.CardGraphite,
        border = BorderStroke(2.dp, GoszColors.HeritageBlue),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                ),
                color = GoszColors.HeritageBlue,
            )
        }
    }
}

private fun formatElapsed(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}
