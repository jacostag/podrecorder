package com.podrecorder.capture

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.podrecorder.MainActivity
import com.podrecorder.data.AppStorage
import com.podrecorder.data.RecordingDatabase
import com.podrecorder.data.RecordingEntity
import com.podrecorder.data.SettingsPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

enum class RecordingStatus {
    IDLE,
    RECORDING,
    PAUSED,
    ERROR,
}

data class RecordingState(
    val status: RecordingStatus = RecordingStatus.IDLE,
    val elapsedMs: Long = 0L,
    val peakLevel: Float = 0f,
    val peakDbfs: Float = -96f,
    val rmsDbfs: Float = -96f,
    val isClipping: Boolean = false,
    val waveformSamples: List<Float> = emptyList(),
    val activeMicLabel: String = "",
    val activeMicLowResWarning: Boolean = false,
    val currentWavPath: String? = null,
    val errorMessage: String? = null,
)

class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var captureJob: Job? = null
    private var writerJob: Job? = null
    private var timerJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var wavWriter: WavWriter? = null
    private var selectedDeviceId: Int? = null
    private var selectedIsExternal: Boolean = false
    private var accumulatedMs: Long = 0L
    private var segmentStartMs: Long = 0L
    private var allowScreenOffRecording: Boolean = true
    private var vuMeanSquare: Float = 0f
    private var wakeLock: PowerManager.WakeLock? = null

    private val pcmQueue = ArrayBlockingQueue<ByteArray>(QUEUE_CAPACITY)
    private lateinit var audioManager: AudioManager
    private lateinit var micSelector: MicrophoneSelector
    private lateinit var powerManager: PowerManager

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF &&
                !allowScreenOffRecording &&
                _state.value.status == RecordingStatus.RECORDING
            ) {
                pauseRecording(reason = "Screen turned off — recording paused")
            }
        }
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            val activeId = selectedDeviceId ?: return
            if (!selectedIsExternal) return
            if (removedDevices.any { it.id == activeId } && _state.value.status == RecordingStatus.RECORDING) {
                pauseRecording(reason = "External microphone disconnected — recording paused")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        powerManager = getSystemService(POWER_SERVICE) as PowerManager
        micSelector = MicrophoneSelector(audioManager)
        ensureNotificationChannel()
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val micId = intent.getIntExtra(EXTRA_MIC_ID, -1).takeIf { it > 0 }
                val slug = intent.getStringExtra(EXTRA_SLUG).orEmpty().ifBlank { "recording" }
                allowScreenOffRecording = intent.getBooleanExtra(EXTRA_ALLOW_SCREEN_OFF, true)
                startRecording(micId, slug)
            }
            ACTION_PAUSE -> pauseRecording(reason = null)
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopRecording()
            ACTION_UPDATE_SCREEN_OFF -> {
                allowScreenOffRecording = intent.getBooleanExtra(EXTRA_ALLOW_SCREEN_OFF, true)
                if (_state.value.status == RecordingStatus.RECORDING) {
                    if (allowScreenOffRecording) acquireWakeLock() else releaseWakeLock()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        releaseWakeLock()
        stopCaptureLoops()
        wavWriter?.close()
        wavWriter = null
        scope.cancel()
        super.onDestroy()
    }

    private fun startRecording(micId: Int?, slug: String) {
        if (_state.value.status == RecordingStatus.RECORDING) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _state.update { it.copy(status = RecordingStatus.ERROR, errorMessage = "Microphone permission required") }
            stopSelf()
            return
        }
        val outputDir = File(filesDir, RECORDINGS_DIR).apply { mkdirs() }
        if (availableBytes(outputDir) < MIN_FREE_BYTES) {
            _state.update { it.copy(status = RecordingStatus.ERROR, errorMessage = "Insufficient storage space") }
            stopSelf()
            return
        }

        val device = micId?.let { micSelector.findDeviceById(it) }
        val category = device?.let { MicrophoneSelector.classifyDeviceType(it.type) } ?: MicCategory.INTERNAL
        selectedDeviceId = device?.id
        selectedIsExternal = category == MicCategory.USB_OR_WIRED || category == MicCategory.BLUETOOTH
        val micLabel = micSelector.listInputDevices().firstOrNull { it.id == device?.id }?.label
            ?: device?.productName?.toString()?.takeIf { it.isNotBlank() }
            ?: "Default Microphone"
        val lowRes = MicrophoneSelector.isLowResCategory(category)

        val file = File(outputDir, buildFileName(slug))
        wavWriter = WavWriter(file, SAMPLE_RATE, CHANNELS, BITS_PER_SAMPLE)
        accumulatedMs = 0L
        vuMeanSquare = 0f

        startForegroundNotification(isPaused = false)
        if (allowScreenOffRecording) acquireWakeLock() else releaseWakeLock()
        _state.value = RecordingState(
            status = RecordingStatus.RECORDING,
            elapsedMs = 0L,
            peakLevel = 0f,
            peakDbfs = -96f,
            rmsDbfs = -96f,
            isClipping = false,
            waveformSamples = emptyList(),
            activeMicLabel = micLabel,
            activeMicLowResWarning = lowRes,
            currentWavPath = file.absolutePath,
            errorMessage = null,
        )
        beginCaptureLoop(device)
    }

    private fun resumeRecording() {
        if (_state.value.status != RecordingStatus.PAUSED) return
        val device = selectedDeviceId?.let { micSelector.findDeviceById(it) }
        vuMeanSquare = 0f
        if (allowScreenOffRecording) acquireWakeLock() else releaseWakeLock()
        updateNotification(isPaused = false)
        _state.update { it.copy(status = RecordingStatus.RECORDING, errorMessage = null) }
        beginCaptureLoop(device)
    }

    private fun pauseRecording(reason: String?) {
        if (_state.value.status != RecordingStatus.RECORDING) return
        accumulatedMs += (System.currentTimeMillis() - segmentStartMs).coerceAtLeast(0L)
        releaseWakeLock()
        stopCaptureLoops()
        vuMeanSquare = 0f
        wavWriter?.flushHeader()
        updateNotification(isPaused = true)
        _state.update {
            it.copy(
                status = RecordingStatus.PAUSED,
                elapsedMs = accumulatedMs,
                peakLevel = 0f,
                peakDbfs = -96f,
                rmsDbfs = -96f,
                isClipping = false,
                errorMessage = reason,
            )
        }
    }

    private fun stopRecording() {
        if (_state.value.status == RecordingStatus.RECORDING) {
            accumulatedMs += (System.currentTimeMillis() - segmentStartMs).coerceAtLeast(0L)
        }
        val durationMs = accumulatedMs
        val micLabel = _state.value.activeMicLabel
        releaseWakeLock()
        stopCaptureLoops()
        vuMeanSquare = 0f
        wavWriter?.close()
        wavWriter = null
        val finalPath = _state.value.currentWavPath
        _state.value = RecordingState(
            status = RecordingStatus.IDLE,
            currentWavPath = finalPath,
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (finalPath != null) {
            val appCtx = applicationContext
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val f = File(finalPath)
                    if (f.exists() && f.length() > 44L) {
                        val db = RecordingDatabase.getInstance(appCtx)
                        db.recordingDao().upsert(
                            RecordingEntity(
                                stem = f.nameWithoutExtension,
                                rawWavPath = f.absolutePath,
                                durationMs = durationMs,
                                micLabel = micLabel,
                            ),
                        )
                        val exportUri = SettingsPreferences(appCtx).settings.first().exportFolderUri
                        AppStorage.syncExport(appCtx, f, AppStorage.SUB_RAW, exportUri)
                    }
                }
                stopSelf()
            }
        } else {
            stopSelf()
        }
    }

    private fun beginCaptureLoop(preferredDevice: AudioDeviceInfo?) {
        val (record, encoding) = openAudioRecord(preferredDevice) ?: run {
            _state.update { it.copy(status = RecordingStatus.ERROR, errorMessage = "Unable to initialize AudioRecord") }
            stopRecording()
            return
        }
        audioRecord = record
        segmentStartMs = System.currentTimeMillis()
        pcmQueue.clear()

        // Independent 100 ms timer keeps the UI clock live even if AudioRecord.read() blocks briefly.
        timerJob = scope.launch {
            while (_state.value.status == RecordingStatus.RECORDING) {
                val elapsed = accumulatedMs + (System.currentTimeMillis() - segmentStartMs)
                _state.update { it.copy(elapsedMs = elapsed) }
                delay(100L)
            }
        }

        // Dedicated disk writer coroutine keeps AudioRecord read loop completely free of disk I/O.
        writerJob = scope.launch {
            while (true) {
                val chunk = pcmQueue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                if (chunk.isEmpty()) break // poison pill
                wavWriter?.writePcm(chunk, chunk.size)
            }
        }

        captureJob = scope.launch {
            val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) 3 else 2
            val bufferSize = maxOf(
                AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, encoding),
                4096 * bytesPerSample,
            )
            val readBuf = ByteArray(bufferSize)
            record.startRecording()
            var lastSpaceCheckMs = System.currentTimeMillis()
            while (_state.value.status == RecordingStatus.RECORDING) {
                val read = record.read(readBuf, 0, readBuf.size)
                if (read <= 0) continue

                val pcm24 = if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) {
                    readBuf.copyOf(read)
                } else {
                    pcm16ToPcm24(readBuf, read)
                }
                if (!pcmQueue.offer(pcm24)) {
                    // Drop oldest frame only under extreme disk stall to keep capture loop non-blocking.
                    pcmQueue.poll()
                    pcmQueue.offer(pcm24)
                }

                val (peak, rms) = computePeakAndRms24(pcm24)
                val dbfs = linearToDbfs(peak)
                val dtSec = (pcm24.size / 3).toFloat() / SAMPLE_RATE.toFloat()
                vuMeanSquare = integrateVuMeanSquare(vuMeanSquare, rms, dtSec)
                val rmsDbfs = linearToDbfs(sqrt(vuMeanSquare.coerceAtLeast(0f)))
                val normalized = dbfsToBarHeight(dbfs)
                val now = System.currentTimeMillis()
                _state.update { current ->
                    val nextWave = (current.waveformSamples + normalized).takeLast(WAVEFORM_BARS)
                    current.copy(
                        elapsedMs = accumulatedMs + (now - segmentStartMs),
                        peakLevel = normalized,
                        peakDbfs = dbfs,
                        rmsDbfs = rmsDbfs,
                        isClipping = dbfs >= CLIPPING_DBFS,
                        waveformSamples = nextWave,
                    )
                }

                if (now - lastSpaceCheckMs >= SPACE_CHECK_INTERVAL_MS) {
                    lastSpaceCheckMs = now
                    val dir = wavWriter?.file?.parentFile
                    if (dir != null && availableBytes(dir) < MIN_FREE_BYTES) {
                        _state.update { it.copy(errorMessage = "Storage nearly full — recording stopped") }
                        stopRecording()
                        break
                    }
                }
            }
        }
    }

    private fun stopCaptureLoops() {
        audioRecord?.let { rec ->
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
        audioRecord = null
        timerJob?.cancel()
        timerJob = null
        captureJob?.cancel()
        captureJob = null
        pcmQueue.offer(ByteArray(0))
        writerJob?.let { job ->
            runCatching {
                kotlinx.coroutines.runBlocking { job.join() }
            }
        }
        writerJob = null
    }

    private fun openAudioRecord(preferredDevice: AudioDeviceInfo?): Pair<AudioRecord, Int>? {
        val sources = listOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        val encodings = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(AudioFormat.ENCODING_PCM_24BIT_PACKED)
            }
            add(AudioFormat.ENCODING_PCM_16BIT)
        }
        for (source in sources) {
            for (encoding in encodings) {
                val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, encoding)
                if (minBuf <= 0) continue
                val format = AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(encoding)
                    .build()
                val rec = try {
                    AudioRecord.Builder()
                        .setAudioSource(source)
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(minBuf * 2)
                        .build()
                } catch (_: Exception) {
                    continue
                }
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    if (preferredDevice != null) rec.setPreferredDevice(preferredDevice)
                    return rec to encoding
                }
                rec.release()
            }
        }
        return null
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "PodRecorder:RecordingWakeLock",
        ).also {
            it.setReferenceCounted(false)
            wakeLock = it
        }
        if (!wl.isHeld) {
            wl.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { wl ->
            if (wl.isHeld) runCatching { wl.release() }
        }
    }

    private fun buildNotification(isPaused: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggleAction = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = if (isPaused) "Resume" else "Pause"
        val togglePending = PendingIntent.getService(
            this,
            1,
            Intent(this, RecordingService::class.java).setAction(toggleAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPending = PendingIntent.getService(
            this,
            2,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (isPaused) "PodRecorder (Paused)" else "PodRecorder")
            .setContentText(
                if (isPaused) "Recording paused — tap to resume" else "Recording 48 kHz / 24-bit PCM",
            )
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(contentPending)
            .setOngoing(true)
            .addAction(0, toggleLabel, togglePending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun startForegroundNotification(isPaused: Boolean) {
        val notification = buildNotification(isPaused)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun updateNotification(isPaused: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(isPaused))
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW)
        manager.createNotificationChannel(channel)
    }

    private fun availableBytes(dir: File): Long = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    companion object {
        const val ACTION_START = "com.podrecorder.action.START"
        const val ACTION_PAUSE = "com.podrecorder.action.PAUSE"
        const val ACTION_RESUME = "com.podrecorder.action.RESUME"
        const val ACTION_STOP = "com.podrecorder.action.STOP"
        const val ACTION_UPDATE_SCREEN_OFF = "com.podrecorder.action.UPDATE_SCREEN_OFF"
        const val EXTRA_MIC_ID = "extra_mic_id"
        const val EXTRA_SLUG = "extra_slug"
        const val EXTRA_ALLOW_SCREEN_OFF = "extra_allow_screen_off"

        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 24
        const val RECORDINGS_DIR = "recordings"
        const val VU_REFERENCE_DBFS = -14f
        const val VU_TIME_CONSTANT_SEC = 0.300f

        private const val CHANNEL_ID = "podrecorder_recording"
        private const val NOTIFICATION_ID = 1001
        private const val QUEUE_CAPACITY = 64
        private const val MIN_FREE_BYTES = 50L * 1024L * 1024L
        private const val SPACE_CHECK_INTERVAL_MS = 5_000L
        private const val WAKE_LOCK_TIMEOUT_MS = 4L * 60L * 60L * 1000L
        private const val WAVEFORM_BARS = 72
        private const val MIN_DBFS = -60f
        private const val CLIPPING_DBFS = -0.5f

        /** Converts linear peak/RMS [0, 1] to dBFS (clamped at -96 dBFS floor). */
        fun linearToDbfs(peak: Float): Float =
            if (peak <= 1e-5f) -96f else (20f * (ln(peak) / ln(10f))).coerceIn(-96f, 0f)

        /** Maps [-60 dBFS, 0 dBFS] logarithmically to [0, 1] for visible speech waveforms. */
        fun dbfsToBarHeight(dbfs: Float): Float =
            ((dbfs - MIN_DBFS) / (0f - MIN_DBFS)).coerceIn(0f, 1f)

        /** 300 ms exponential RMS integrator for true VU meter ballistics. */
        fun integrateVuMeanSquare(previousMeanSquare: Float, chunkRms: Float, dtSec: Float): Float {
            if (dtSec <= 0f) return previousMeanSquare
            val alpha = 1f - exp(-dtSec / VU_TIME_CONSTANT_SEC)
            val currentSq = chunkRms * chunkRms
            return (previousMeanSquare + alpha * (currentSq - previousMeanSquare)).coerceIn(0f, 1f)
        }

        /** Converts RMS dBFS to VU scale (-20..+3 VU) calibrated so [referenceDbfs] = 0 VU. */
        fun dbfsToVu(rmsDbfs: Float, referenceDbfs: Float = VU_REFERENCE_DBFS): Float =
            (rmsDbfs - referenceDbfs).coerceIn(-20f, 3f)

        private val _state = MutableStateFlow(RecordingState())
        val state: StateFlow<RecordingState> = _state.asStateFlow()

        fun buildFileName(slug: String, now: Date = Date()): String {
            val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(now)
            val safeSlug = slug.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .ifBlank { "recording" }
                .take(40)
            return "${stamp}_${safeSlug}.wav"
        }

        private fun pcm16ToPcm24(src: ByteArray, length: Int): ByteArray {
            val samples = length / 2
            val dst = ByteArray(samples * 3)
            var s = 0
            var d = 0
            while (s + 1 < length) {
                dst[d] = 0 // LSB padding preserves 16-bit signed value in 24-bit container
                dst[d + 1] = src[s]
                dst[d + 2] = src[s + 1]
                s += 2
                d += 3
            }
            return dst
        }

        internal fun computePeakAndRms24(pcm24: ByteArray): Pair<Float, Float> {
            var maxAbs = 0
            var sumSq = 0.0
            var count = 0
            var i = 0
            while (i + 2 < pcm24.size) {
                val sample = ((pcm24[i].toInt() and 0xFF)) or
                    ((pcm24[i + 1].toInt() and 0xFF) shl 8) or
                    (pcm24[i + 2].toInt() shl 16)
                val mag = abs(sample)
                if (mag > maxAbs) maxAbs = mag
                val norm = sample / 8_388_608.0
                sumSq += norm * norm
                count++
                i += 3
            }
            val peak = (maxAbs / 8_388_608f).coerceIn(0f, 1f)
            val rms = if (count > 0) sqrt(sumSq / count).toFloat().coerceIn(0f, 1f) else 0f
            return peak to rms
        }
    }
}
