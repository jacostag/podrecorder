package com.podrecorder.wear

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

enum class RecorderPhase { IDLE, RECORDING, PAUSED }

data class WearRecordingState(
    val phase: RecorderPhase = RecorderPhase.IDLE,
    val elapsedMs: Long = 0L,
    val formatLabel: String = "48kHz / 24b",
    val activeStem: String? = null,
    val error: String? = null,
)

/**
 * Microphone Foreground Service for Wear OS that probes the highest uncompressed mono PCM
 * format supported by the watch hardware (48 kHz 24-bit -> 48 kHz 16-bit -> 44.1 kHz 16-bit)
 * and keeps recording reliably when the screen turns off or the wrist is lowered.
 */
class WearRecordingService : Service() {

    private var recordThread: Thread? = null
    private val isRunning = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_PAUSE -> togglePause(true)
            ACTION_RESUME -> togglePause(false)
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (isRunning.get()) return
        ensureChannel()
        val notif = buildNotification("Recording...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "podrecorder:wear_rec")?.apply {
            acquire(2 * 60 * 60 * 1000L) // 2h safety cap
        }

        isRunning.set(true)
        isPaused.set(false)

        val stem = WearRecordingsStore.newStem()
        val outFile = File(WearRecordingsStore.recordingsDir(this), "$stem.wav")

        recordThread = Thread({
            runCaptureLoop(stem, outFile)
        }, "WearAudioCapture").apply { start() }
    }

    private fun togglePause(pause: Boolean) {
        if (!isRunning.get()) return
        isPaused.set(pause)
        _state.value = _state.value.copy(
            phase = if (pause) RecorderPhase.PAUSED else RecorderPhase.RECORDING,
        )
        updateNotification(if (pause) "Paused" else "Recording...")
        runCatching {
            androidx.wear.tiles.TileService.getUpdater(this)
                .requestUpdate(PodRecorderTileService::class.java)
        }
    }

    private fun stopRecording() {
        if (!isRunning.get()) {
            stopSelf()
            return
        }
        isRunning.set(false)
        isPaused.set(false)
        recordThread?.join(1500L)
        recordThread = null
        releaseWakeLock()
        _state.value = _state.value.copy(
            phase = RecorderPhase.IDLE,
            elapsedMs = 0L,
            activeStem = null,
        )
        _lastSavedEvent.value = System.currentTimeMillis()
        runCatching {
            androidx.wear.tiles.TileService.getUpdater(this)
                .requestUpdate(PodRecorderTileService::class.java)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @SuppressLint("MissingPermission")
    private fun runCaptureLoop(stem: String, outFile: File) {
        val selected = probeBestAudioRecord()
        if (selected == null) {
            Log.e(TAG, "No supported AudioRecord configuration found")
            _state.value = WearRecordingState(error = "Mic unavailable")
            isRunning.set(false)
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val (recorder, cfg, bufferSize) = selected
        val formatLabel = if (cfg.sampleRate == 44_100) "44.1kHz / ${cfg.bits}b" else "${cfg.sampleRate / 1000}kHz / ${cfg.bits}b"
        val byteRate = cfg.sampleRate * (cfg.bits / 8)

        _state.value = WearRecordingState(
            phase = RecorderPhase.RECORDING,
            elapsedMs = 0L,
            formatLabel = formatLabel,
            activeStem = stem,
        )
        runCatching {
            androidx.wear.tiles.TileService.getUpdater(this)
                .requestUpdate(PodRecorderTileService::class.java)
        }

        var writer: WearWavWriter? = null
        try {
            writer = WearWavWriter(
                file = outFile,
                sampleRate = cfg.sampleRate,
                channels = 1,
                bitsPerSample = cfg.bits,
            )
            val buffer = ByteArray(bufferSize)
            recorder.startRecording()
            var lastTickMs = 0L

            while (isRunning.get()) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0 && !isPaused.get()) {
                    writer.writePcm(buffer, read)
                    val elapsedMs = (writer.totalDataBytes() * 1000L) / byteRate
                    if (elapsedMs - lastTickMs >= 100L) {
                        lastTickMs = elapsedMs
                        _state.value = _state.value.copy(elapsedMs = elapsedMs)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Capture loop failed", t)
            _state.value = _state.value.copy(error = t.message ?: "Recording failed")
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { writer?.close() }
            if (!outFile.exists() || outFile.length() <= WearWavWriter.HEADER_SIZE) {
                outFile.delete()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun probeBestAudioRecord(): Triple<AudioRecord, AudioConfig, Int>? {
        val candidates = listOf(
            AudioConfig(48_000, AudioFormat.ENCODING_PCM_24BIT_PACKED, 24),
            AudioConfig(48_000, AudioFormat.ENCODING_PCM_16BIT, 16),
            AudioConfig(44_100, AudioFormat.ENCODING_PCM_16BIT, 16),
        )
        for (cfg in candidates) {
            val minBuf = AudioRecord.getMinBufferSize(cfg.sampleRate, AudioFormat.CHANNEL_IN_MONO, cfg.encoding)
            if (minBuf <= 0) continue
            val bufSize = (minBuf * 2).coerceAtLeast(4096)
            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    cfg.sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    cfg.encoding,
                    bufSize,
                )
            }.getOrNull() ?: continue
            if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                return Triple(recorder, cfg, bufSize)
            }
            recorder.release()
        }
        return null
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Watch Recording", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pauseOrResumeAction = if (isPaused.get()) ACTION_RESUME else ACTION_PAUSE
        val pauseOrResumeLabel = if (isPaused.get()) "Resume" else "Pause"
        val pauseOrResumePi = PendingIntent.getService(
            this,
            1,
            Intent(this, WearRecordingService::class.java).apply { action = pauseOrResumeAction },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPi = PendingIntent.getService(
            this,
            2,
            Intent(this, WearRecordingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("PodRecorder")
            .setContentText(text)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setContentIntent(openIntent)
            .addAction(0, pauseOrResumeLabel, pauseOrResumePi)
            .addAction(0, "Stop", stopPi)

        // Attach Wear OS Ongoing Activity so a watch-face indicator returns straight to the app.
        runCatching {
            val status = Status.Builder()
                .addTemplate(text)
                .build()
            OngoingActivity.Builder(applicationContext, NOTIF_ID, builder)
                .setAnimatedIcon(android.R.drawable.ic_btn_speak_now)
                .setStaticIcon(android.R.drawable.ic_btn_speak_now)
                .setTouchIntent(openIntent)
                .setStatus(status)
                .build()
                .apply(applicationContext)
        }
        return builder.build()
    }

    override fun onDestroy() {
        if (isRunning.get()) stopRecording()
        releaseWakeLock()
        super.onDestroy()
    }

    private data class AudioConfig(val sampleRate: Int, val encoding: Int, val bits: Int)

    companion object {
        private const val TAG = "WearRecordingService"
        private const val CHANNEL_ID = "wear_recording"
        private const val NOTIF_ID = 4201

        const val ACTION_START = "com.podrecorder.wear.ACTION_START"
        const val ACTION_PAUSE = "com.podrecorder.wear.ACTION_PAUSE"
        const val ACTION_RESUME = "com.podrecorder.wear.ACTION_RESUME"
        const val ACTION_STOP = "com.podrecorder.wear.ACTION_STOP"

        private val _state = MutableStateFlow(WearRecordingState())
        val state: StateFlow<WearRecordingState> = _state.asStateFlow()

        private val _lastSavedEvent = MutableStateFlow(0L)
        val lastSavedEvent: StateFlow<Long> = _lastSavedEvent.asStateFlow()
    }
}
