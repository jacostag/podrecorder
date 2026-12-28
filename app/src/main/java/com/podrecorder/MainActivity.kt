package com.podrecorder

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.podrecorder.capture.MicTestPhase
import com.podrecorder.capture.MicTester
import com.podrecorder.capture.MicrophoneSelector
import com.podrecorder.capture.RecordingService
import com.podrecorder.capture.RecordingStatus
import com.podrecorder.capture.WavWriter
import com.podrecorder.data.AppSettings
import com.podrecorder.data.AppStorage
import com.podrecorder.data.CredentialStore
import com.podrecorder.data.RecordingDatabase
import com.podrecorder.data.RecordingEntity
import com.podrecorder.data.ServerConfig
import com.podrecorder.data.ServerType
import com.podrecorder.data.SettingsPreferences
import com.podrecorder.data.VuMeterMode
import com.podrecorder.processing.DeepFilterNet3ModelManager
import com.podrecorder.processing.ProcessingWorker
import com.podrecorder.transcription.AttachmentValidationResult
import com.podrecorder.transcription.MetadataAttachmentValidator
import com.podrecorder.transcription.MlKitAiCorePostProcessor
import com.podrecorder.transcription.TranscriptionWorker
import com.podrecorder.transcription.WhisperModelManager
import com.podrecorder.transcription.WhisperModelPreset
import com.podrecorder.ui.AudioAbPlayer
import com.podrecorder.ui.LibraryScreen
import com.podrecorder.ui.RecordScreen
import com.podrecorder.ui.SettingsScreen
import com.podrecorder.ui.theme.GoszColors
import com.podrecorder.ui.theme.MidnightTerminalTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class AppScreen(val label: String) {
    RECORD("Record"),
    LIBRARY("Library"),
    SETTINGS("Settings"),
}

class MainActivity : ComponentActivity() {

    private lateinit var db: RecordingDatabase
    private lateinit var settingsPrefs: SettingsPreferences
    private lateinit var credentialStore: CredentialStore
    private lateinit var micSelector: MicrophoneSelector
    private lateinit var modelManager: WhisperModelManager
    private lateinit var audioManager: AudioManager
    private lateinit var abPlayer: AudioAbPlayer
    private val micRefreshTrigger = MutableStateFlow(0)
    private val quickRecordTrigger = MutableStateFlow(0)
    private var micTestJob: Job? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_QUICK_RECORD || intent.getBooleanExtra(EXTRA_QUICK_RECORD, false)) {
            quickRecordTrigger.value++
        }
    }

    private val micDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            micRefreshTrigger.value++
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            micRefreshTrigger.value++
        }
    }

    override fun onDestroy() {
        micTestJob?.cancel()
        if (::abPlayer.isInitialized) abPlayer.release()
        if (::audioManager.isInitialized) {
            audioManager.unregisterAudioDeviceCallback(micDeviceCallback)
        }
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = RecordingDatabase.getInstance(this)
        settingsPrefs = SettingsPreferences(this)
        credentialStore = CredentialStore(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        micSelector = MicrophoneSelector(audioManager)
        modelManager = WhisperModelManager(AppStorage.modelsDir(this))
        abPlayer = AudioAbPlayer(lifecycleScope)
        audioManager.registerAudioDeviceCallback(micDeviceCallback, Handler(Looper.getMainLooper()))

        // Crash-safe startup: repair truncated WAV headers and copy bundled Silero VAD model offline.
        lifecycleScope.launch(Dispatchers.IO) {
            File(filesDir, RecordingService.RECORDINGS_DIR).listFiles { f -> f.extension == "wav" }
                ?.forEach { WavWriter.repairHeader(it) }
            val sileroDest = File(filesDir, "models/silero_vad.onnx")
            if (!sileroDest.exists()) {
                sileroDest.parentFile?.mkdirs()
                runCatching {
                    assets.open("models/silero_vad.onnx").use { input ->
                        sileroDest.outputStream().use { out -> input.copyTo(out) }
                    }
                }
            }
            // One-time migration from legacy single Castopod/KutPod fields into servers list.
            val current = settingsPrefs.settings.first()
            if (current.servers.isEmpty() && (current.castopodBaseUrl.isNotBlank() || current.kutpodBaseUrl.isNotBlank())) {
                val migrated = buildList {
                    if (current.castopodBaseUrl.isNotBlank()) {
                        val srv = ServerConfig(
                            name = "Castopod",
                            type = ServerType.CASTOPOD.storageValue,
                            baseUrl = current.castopodBaseUrl,
                            podcastId = current.castopodPodcastId,
                        )
                        credentialStore.getSecret(CredentialStore.KEY_CASTOPOD_USERNAME)?.let {
                            credentialStore.putSecret(CredentialStore.serverUserKey(srv.id), it)
                        }
                        credentialStore.getSecret(CredentialStore.KEY_CASTOPOD_PASSWORD)?.let {
                            credentialStore.putSecret(CredentialStore.serverPassKey(srv.id), it)
                        }
                        add(srv)
                    }
                    if (current.kutpodBaseUrl.isNotBlank()) {
                        val srv = ServerConfig(
                            name = "KutPod",
                            type = ServerType.KUTPOD.storageValue,
                            baseUrl = current.kutpodBaseUrl,
                        )
                        credentialStore.getSecret(CredentialStore.KEY_KUTPOD_BEARER_TOKEN)?.let {
                            credentialStore.putSecret(CredentialStore.serverTokenKey(srv.id), it)
                        }
                        add(srv)
                    }
                }
                settingsPrefs.update {
                    it.copy(
                        servers = migrated,
                        defaultServerId = migrated.firstOrNull()?.id,
                    )
                }
            }
        }

        if (intent?.action == ACTION_QUICK_RECORD || intent?.getBooleanExtra(EXTRA_QUICK_RECORD, false) == true) {
            quickRecordTrigger.value++
        }

        setContent {
            MidnightTerminalTheme {
                val scope = rememberCoroutineScope()
                var currentScreen by remember { mutableStateOf(AppScreen.RECORD) }
                val quickRecordTick by quickRecordTrigger.collectAsState()
                var libraryStatus by remember { mutableStateOf<String?>(null) }
                var errorDialog by remember { mutableStateOf<Pair<String, String>?>(null) }
                var modelStatus by remember { mutableStateOf<String?>(null) }
                var denoiserStatus by remember { mutableStateOf<String?>(null) }
                var geminiNanoStatus by remember { mutableStateOf<String?>(null) }
                androidx.compose.runtime.LaunchedEffect(libraryStatus) {
                    if (libraryStatus != null) {
                        kotlinx.coroutines.delay(5_000L)
                        libraryStatus = null
                    }
                }
                androidx.compose.runtime.LaunchedEffect(modelStatus) {
                    val cur = modelStatus
                    if (cur != null && !cur.startsWith("Downloading") && !cur.startsWith("Extracting")) {
                        kotlinx.coroutines.delay(5_000L)
                        modelStatus = null
                    }
                }
                androidx.compose.runtime.LaunchedEffect(denoiserStatus) {
                    val cur = denoiserStatus
                    if (cur != null && !cur.startsWith("Downloading") && !cur.startsWith("Extracting")) {
                        kotlinx.coroutines.delay(5_000L)
                        denoiserStatus = null
                    }
                }
                androidx.compose.runtime.LaunchedEffect(geminiNanoStatus) {
                    if (geminiNanoStatus != null) {
                        kotlinx.coroutines.delay(5_000L)
                        geminiNanoStatus = null
                    }
                }
                var modelVersion by remember { mutableStateOf(0) }
                var storageVersion by remember { mutableStateOf(0) }
                val uploadProgress = remember { androidx.compose.runtime.mutableStateMapOf<Long, Int>() }
                var attachmentTarget by remember { mutableStateOf<RecordingEntity?>(null) }
                var attachmentKind by remember { mutableStateOf("transcript") }

                val recordingState by RecordingService.state.collectAsState()
                val playbackState by abPlayer.state.collectAsState()
                val settings by settingsPrefs.settings.collectAsState(initial = AppSettings())
                val recordings by db.recordingDao().observeAll().collectAsState(initial = emptyList())
                val micTick by micRefreshTrigger.collectAsState()
                val availableMics = remember(micTick) { micSelector.listInputDevices() }
                val selectedMic = availableMics.firstOrNull { it.id.toString() == settings.preferredMicId }
                var testingMicId by remember { mutableStateOf<Int?>(null) }
                var micTestPhase by remember { mutableStateOf<MicTestPhase?>(null) }
                var micTestLevel by remember { mutableStateOf(0f) }
                var isCheckingMic by remember { mutableStateOf(false) }
                var micCheckProgress by remember { mutableStateOf(0f) }
                var micCheckLiveDbfs by remember { mutableStateOf(-96f) }
                var micCheckResult by remember { mutableStateOf<com.podrecorder.capture.MicCheckResult?>(null) }

                val folderPickerLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree(),
                ) { uri: Uri? ->
                    if (uri != null) {
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                            )
                        }
                        scope.launch { settingsPrefs.update { it.copy(exportFolderUri = uri.toString()) } }
                        modelStatus = "Export folder updated"
                    }
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions(),
                ) { grants ->
                    if (grants[Manifest.permission.RECORD_AUDIO] == true) {
                        sendServiceAction(
                            action = RecordingService.ACTION_START,
                            micId = selectedMic?.id,
                            allowScreenOff = settings.allowScreenOffRecording,
                        )
                    }
                }

                androidx.compose.runtime.LaunchedEffect(quickRecordTick) {
                    if (quickRecordTick > 0) {
                        currentScreen = AppScreen.RECORD
                        val status = RecordingService.state.value.status
                        if (status == com.podrecorder.capture.RecordingStatus.IDLE ||
                            status == com.podrecorder.capture.RecordingStatus.ERROR
                        ) {
                            val perms = buildList {
                                add(Manifest.permission.RECORD_AUDIO)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    add(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }.toTypedArray()
                            permissionLauncher.launch(perms)
                        }
                    }
                }

                DisposableEffect(settings.keepScreenOnWhileRecording, recordingState.status) {
                    val keepOn = settings.keepScreenOnWhileRecording &&
                        recordingState.status == RecordingStatus.RECORDING
                    if (keepOn) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    onDispose {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                val importAudioLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument(),
                ) { uri ->
                    if (uri != null) {
                        libraryStatus = "Importing audio..."
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    val recDir = File(filesDir, RecordingService.RECORDINGS_DIR)
                                    val imported = com.podrecorder.capture.AudioImporter.importToCanonicalWav(
                                        context = this@MainActivity,
                                        uri = uri,
                                        recordingsDir = recDir,
                                    )
                                    val entity = RecordingEntity(
                                        stem = imported.stem,
                                        rawWavPath = imported.wavFile.absolutePath,
                                        durationMs = imported.durationMs,
                                        micLabel = "Imported",
                                        exportFormat = settings.exportFormat,
                                        bitrateKbps = if (settings.exportFormat == "FLAME_MP3") settings.flameBitrateKbps else null,
                                        audioSha256 = com.podrecorder.capture.AudioImporter.sha256Hex(imported.wavFile),
                                    )
                                    db.recordingDao().upsert(entity)
                                    imported
                                }
                            }
                            res.onSuccess { imported ->
                                libraryStatus = "Imported ${imported.stem}"
                            }.onFailure { err ->
                                libraryStatus = null
                                errorDialog = "Import Failed" to (err.message ?: "Could not import audio file.")
                            }
                        }
                    }
                }
                val openDocLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument(),
                ) { uri: Uri? ->
                    val target = attachmentTarget ?: return@rememberLauncherForActivityResult
                    if (uri == null) return@rememberLauncherForActivityResult
                    scope.launch {
                        val msg = importAttachment(uri, target, attachmentKind)
                        libraryStatus = msg
                    }
                }

                val snackbarHostState = remember { SnackbarHostState() }
                LaunchedEffect(libraryStatus) {
                    val msg = libraryStatus ?: return@LaunchedEffect
                    snackbarHostState.showSnackbar(msg)
                }

                Scaffold(
                    snackbarHost = {
                        SnackbarHost(snackbarHostState) { data ->
                            Snackbar(
                                snackbarData = data,
                                containerColor = GoszColors.CardGraphite,
                                contentColor = GoszColors.CloudWhite,
                            )
                        }
                    },
                    bottomBar = {
                        NavigationBar(
                            containerColor = GoszColors.CardGraphite,
                            contentColor = GoszColors.CloudWhite,
                        ) {
                            val navColors = NavigationBarItemDefaults.colors(
                                selectedIconColor = GoszColors.CloudWhite,
                                selectedTextColor = GoszColors.HeritageBlue,
                                indicatorColor = GoszColors.HeritageBlue,
                                unselectedIconColor = GoszColors.CoolAsh,
                                unselectedTextColor = GoszColors.CoolAsh,
                            )
                            AppScreen.entries.forEach { screen ->
                                NavigationBarItem(
                                    selected = currentScreen == screen,
                                    onClick = { currentScreen = screen },
                                    label = { Text(screen.label) },
                                    icon = { NavTabIcon(screen = screen) },
                                    colors = navColors,
                                )
                            }
                        }
                    },
                ) { padding ->
                    Box(modifier = Modifier.padding(padding)) {
                        Crossfade(
                            targetState = currentScreen,
                            animationSpec = tween(180),
                            label = "screenCrossfade",
                        ) { screen ->
                        when (screen) {
                            AppScreen.RECORD -> {
                                val freeBytes = remember(storageVersion, recordings.size) {
                                    AppStorage.availableBytes(this@MainActivity)
                                }
                                val dfnInstalledForRecord = remember(currentScreen) {
                                    DeepFilterNet3ModelManager(File(filesDir, "models")).isInstalled()
                                }
                                RecordScreen(
                                    state = recordingState,
                                    selectedMic = selectedMic,
                                    vuMeterMode = VuMeterMode.fromStorage(settings.vuMeterMode),
                                    availableMics = availableMics,
                                    isCheckingMic = isCheckingMic,
                                    micCheckProgress = micCheckProgress,
                                    micCheckLiveDbfs = micCheckLiveDbfs,
                                    micCheckResult = micCheckResult,
                                    headroomLabel = AppStorage.formatHeadroomLabel(
                                        freeBytes = 0L,
                                        isLowResBt = selectedMic?.isLowResWarning == true,
                                    ),
                                    denoiserEnabled = settings.enableDenoiser,
                                    denoiserInstalled = dfnInstalledForRecord,
                                    onDismissMicCheck = { micCheckResult = null },
                                    onEnableDenoiser = {
                                        scope.launch {
                                            settingsPrefs.update { it.copy(enableDenoiser = true) }
                                        }
                                    },
                                    onOpenSettings = { currentScreen = AppScreen.SETTINGS },
                                onCheckMic = {
                                    val hasMicPerm = ContextCompat.checkSelfPermission(
                                        this@MainActivity,
                                        Manifest.permission.RECORD_AUDIO,
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (!hasMicPerm) {
                                        permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                    } else if (isCheckingMic) {
                                        micTestJob?.cancel()
                                        isCheckingMic = false
                                        micCheckProgress = 0f
                                    } else {
                                        micTestJob?.cancel()
                                        testingMicId = null
                                        isCheckingMic = true
                                        micCheckResult = null
                                        micCheckProgress = 0f
                                        micCheckLiveDbfs = -96f
                                        micTestJob = scope.launch {
                                            val res = MicTester.measureNoiseFloor(
                                                preferredDevice = selectedMic?.let { micSelector.findDeviceById(it.id) },
                                                isCancelled = { !isCheckingMic },
                                                onProgress = { progress, dbfs ->
                                                    micCheckProgress = progress
                                                    micCheckLiveDbfs = dbfs
                                                },
                                            )
                                            if (isCheckingMic) {
                                                micCheckResult = res.getOrNull()
                                                isCheckingMic = false
                                                micCheckProgress = 0f
                                            }
                                        }
                                    }
                                },
                                onSelectMic = { mic ->
                                    scope.launch {
                                        settingsPrefs.update { it.copy(preferredMicId = mic.id.toString()) }
                                    }
                                },
                                onStartRecording = {
                                    micTestJob?.cancel()
                                    isCheckingMic = false
                                    micCheckResult = null
                                    val perms = buildList {
                                        add(Manifest.permission.RECORD_AUDIO)
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    }.toTypedArray()
                                    permissionLauncher.launch(perms)
                                },
                                onPause = { sendServiceAction(RecordingService.ACTION_PAUSE) },
                                onResume = { sendServiceAction(RecordingService.ACTION_RESUME) },
                                onStop = { sendServiceAction(RecordingService.ACTION_STOP) },
                            )
                            }

                            AppScreen.LIBRARY -> LibraryScreen(
                                recordings = recordings,
                                servers = settings.servers,
                                defaultServerId = settings.defaultServerId,
                                statusMessage = libraryStatus,
                                playbackState = playbackState,
                                uploadProgress = uploadProgress,
                                showSwipeHint = !settings.swipeHintDismissed,
                                onDismissSwipeHint = {
                                    scope.launch { settingsPrefs.update { it.copy(swipeHintDismissed = true) } }
                                },
                                onGoToRecord = { currentScreen = AppScreen.RECORD },
                                onImportAudio = { importAudioLauncher.launch(arrayOf("audio/*")) },
                                onTogglePlay = { item, mode -> abPlayer.togglePlay(item, mode) },
                                onSwitchAudioMode = { item, mode -> abPlayer.switchMode(item, mode) },
                                onSeekTo = { ms -> abPlayer.seekTo(ms) },
                                onSetPlaybackSpeed = { speed -> abPlayer.setSpeed(speed) },
                                onDismissPlayback = { abPlayer.release() },
                                onRename = { item, newTitle ->
                                    scope.launch(Dispatchers.IO) {
                                        db.recordingDao().upsert(item.copy(title = newTitle))
                                    }
                                    libraryStatus = "Renamed to $newTitle"
                                },
                                onApplyAiDrafts = { item, newTitle, newDesc ->
                                    scope.launch(Dispatchers.IO) {
                                        db.recordingDao().upsert(
                                            item.copy(
                                                title = newTitle?.takeIf { it.isNotBlank() } ?: item.title,
                                                description = newDesc?.takeIf { it.isNotBlank() } ?: item.description,
                                            ),
                                        )
                                    }
                                    libraryStatus = "Applied AI draft to ${item.stem}"
                                },
                                onGenerateAiDrafts = { item, onDone ->
                                    scope.launch {
                                        val path = item.transcriptPath
                                        if (path.isNullOrBlank() || !File(path).exists()) {
                                            onDone("Transcript file not found")
                                            return@launch
                                        }
                                        val processor = MlKitAiCorePostProcessor(
                                            context = this@MainActivity,
                                            languageCode = settings.transcriptionLanguage,
                                        )
                                        val res = processor.proofreadTranscriptFile(File(path))
                                        if (res.titleDraft != null) {
                                            withContext(Dispatchers.IO) {
                                                val fresh = db.recordingDao().getById(item.id) ?: item
                                                db.recordingDao().upsert(
                                                    fresh.copy(
                                                        titleDraft = res.titleDraft ?: fresh.titleDraft,
                                                    ),
                                                )
                                            }
                                        }
                                        onDone(res.diagnostic ?: "Transcript proofread & title updated")
                                    }
                                },
                                onDelete = { item ->
                                    abPlayer.stopIfPlaying(item.id)
                                    scope.launch(Dispatchers.IO) {
                                        AppStorage.deleteRecordingArtifacts(
                                            context = this@MainActivity,
                                            item = item,
                                            safTreeUriString = settings.exportFolderUri,
                                        )
                                        db.recordingDao().delete(item)
                                    }
                                    libraryStatus = "Deleted ${item.stem}"
                                },
                                onShare = { item ->
                                    val file = File(item.processedPath ?: item.rawWavPath)
                                    if (file.exists()) {
                                        val uri = FileProvider.getUriForFile(
                                            this@MainActivity,
                                            "${packageName}.fileprovider",
                                            file,
                                        )
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = if (file.extension == "mp3") "audio/mpeg" else "audio/wav"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        startActivity(Intent.createChooser(shareIntent, "Share recording"))
                                    }
                                },
                                onProcess = { item ->
                                    val work = OneTimeWorkRequestBuilder<ProcessingWorker>()
                                        .setInputData(
                                            workDataOf(
                                                ProcessingWorker.KEY_RAW_WAV_PATH to item.rawWavPath,
                                                ProcessingWorker.KEY_ENABLE_HPF to settings.enableHighPass,
                                                ProcessingWorker.KEY_ENABLE_DENOISER to settings.enableDenoiser,
                                                ProcessingWorker.KEY_ENABLE_VOICE_EQ to settings.enableVoiceEq,
                                                ProcessingWorker.KEY_ENABLE_DE_ESSER to settings.enableDeEsser,
                                                ProcessingWorker.KEY_ENABLE_SPEECH_LEVELER to settings.enableSpeechLeveler,
                                                ProcessingWorker.KEY_ENABLE_COMPRESSOR to settings.enableCompressor,
                                                ProcessingWorker.KEY_ENABLE_LOUDNESS_NORM to settings.enableLoudnessNorm,
                                                ProcessingWorker.KEY_TARGET_LUFS to settings.targetLufs,
                                                ProcessingWorker.KEY_ENABLE_LIMITER to settings.enableLimiter,
                                                ProcessingWorker.KEY_ENABLE_SILENCE_TRIM to settings.enableSilenceTrim,
                                                ProcessingWorker.KEY_EXPORT_FORMAT to settings.exportFormat,
                                                ProcessingWorker.KEY_FLAME_BITRATE_KBPS to settings.flameBitrateKbps,
                                            ),
                                        ).build()
                                    val wm = WorkManager.getInstance(this@MainActivity)
                                    val autoPreset = WhisperModelPreset.fromId(settings.transcriptionModelId)
                                    val shouldAutoTranscribe = settings.autoTranscribeAfterProcessing &&
                                        WhisperModelManager(AppStorage.modelsDir(this@MainActivity), autoPreset).isInstalled()
                                    if (shouldAutoTranscribe) {
                                        val transcribeWork = TranscriptionWorker.buildRequest(item.id)
                                        wm.beginWith(work)
                                            .then(transcribeWork)
                                            .enqueue()
                                        wm.getWorkInfoByIdLiveData(transcribeWork.id).observe(this@MainActivity) { tInfo ->
                                            when (tInfo?.state) {
                                                WorkInfo.State.SUCCEEDED -> {
                                                    val outPath = tInfo.outputData.getString(TranscriptionWorker.KEY_TRANSCRIPT_PATH)
                                                    val aiNote = tInfo.outputData.getString(TranscriptionWorker.KEY_AI_NOTE)?.takeIf { it.isNotBlank() }
                                                    val name = outPath?.let { File(it).name } ?: "transcript"
                                                    libraryStatus = if (aiNote != null) "Transcript saved: $name ($aiNote)" else "Transcript saved: $name"
                                                }
                                                WorkInfo.State.FAILED -> {
                                                    val err = tInfo.outputData.getString(TranscriptionWorker.KEY_ERROR) ?: "Unknown error"
                                                    errorDialog = "Transcription Failed" to err
                                                }
                                                else -> Unit
                                            }
                                        }
                                    } else {
                                        wm.enqueue(work)
                                    }
                                    val chosenFormat = settings.exportFormat
                                    val chosenBitrate = if (chosenFormat == "FLAME_MP3") settings.flameBitrateKbps else null
                                    wm.getWorkInfoByIdLiveData(work.id).observe(this@MainActivity) { info ->
                                        if (info?.state == WorkInfo.State.SUCCEEDED) {
                                            val outPath = info.outputData.getString(ProcessingWorker.KEY_OUTPUT_PATH)
                                            val statsSummary = info.outputData.getString(ProcessingWorker.KEY_STATS_SUMMARY)
                                            if (outPath != null) {
                                                abPlayer.stopIfPlaying(item.id)
                                                scope.launch(Dispatchers.IO) {
                                                    val outFile = File(outPath)
                                                    val fresh = db.recordingDao().getById(item.id) ?: item
                                                    db.recordingDao().upsert(
                                                        fresh.copy(
                                                            processedPath = outPath,
                                                            exportFormat = chosenFormat,
                                                            bitrateKbps = chosenBitrate,
                                                        ),
                                                    )
                                                    AppStorage.syncExport(this@MainActivity, outFile, AppStorage.SUB_PROCESSED, settings.exportFolderUri)
                                                }
                                                libraryStatus = if (statsSummary != null) {
                                                    "Enhanced ${File(outPath).name}: $statsSummary"
                                                } else {
                                                    "Enhanced: ${File(outPath).name}"
                                                }
                                            }
                                        } else if (info?.state == WorkInfo.State.FAILED) {
                                            val err = info.outputData.getString(ProcessingWorker.KEY_ERROR) ?: "Unknown error"
                                            libraryStatus = null
                                            errorDialog = "Enhancement Failed" to err
                                        }
                                    }
                                    libraryStatus = "Processing queued for ${item.stem}"
                                },
                                onTranscribe = { item ->
                                    val preset = WhisperModelPreset.fromId(settings.transcriptionModelId)
                                    val mgr = WhisperModelManager(AppStorage.modelsDir(this@MainActivity), preset)
                                    if (!mgr.isInstalled()) {
                                        libraryStatus = "Install ${preset.label} in Settings or attach SRT/VTT."
                                    } else {
                                        val workId = TranscriptionWorker.enqueue(this@MainActivity, item.id)
                                        WorkManager.getInstance(this@MainActivity)
                                            .getWorkInfoByIdLiveData(workId)
                                            .observe(this@MainActivity) { info ->
                                                when (info?.state) {
                                                    WorkInfo.State.SUCCEEDED -> {
                                                        val outPath = info.outputData.getString(TranscriptionWorker.KEY_TRANSCRIPT_PATH)
                                                        val aiNote = info.outputData.getString(TranscriptionWorker.KEY_AI_NOTE)?.takeIf { it.isNotBlank() }
                                                        val name = outPath?.let { File(it).name } ?: "transcript"
                                                        libraryStatus = if (aiNote != null) {
                                                            "Transcript saved: $name ($aiNote)"
                                                        } else {
                                                            "Transcript saved: $name"
                                                        }
                                                    }
                                                    WorkInfo.State.FAILED -> {
                                                        val err = info.outputData.getString(TranscriptionWorker.KEY_ERROR) ?: "Unknown error"
                                                        libraryStatus = null
                                                        errorDialog = "Transcription Failed" to err
                                                    }
                                                    else -> Unit
                                                }
                                            }
                                        libraryStatus = "Transcription queued for ${item.stem}"
                                    }
                                },
                                onAttachTranscript = { item ->
                                    attachmentTarget = item
                                    attachmentKind = "transcript"
                                    openDocLauncher.launch(arrayOf("text/vtt", "application/x-subrip", "text/plain"))
                                },
                                onAttachCover = { item ->
                                    attachmentTarget = item
                                    attachmentKind = "cover"
                                    openDocLauncher.launch(arrayOf("image/jpeg", "image/png"))
                                },
                                onClearTranscript = { item ->
                                    scope.launch(Dispatchers.IO) {
                                        db.recordingDao().upsert(item.copy(transcriptPath = null))
                                    }
                                },
                                onClearCover = { item ->
                                    scope.launch(Dispatchers.IO) {
                                        db.recordingDao().upsert(item.copy(coverPath = null))
                                    }
                                },
                                onUpload = { item, form ->
                                    val server = settings.servers.firstOrNull { it.id == form.serverId }
                                    if (server == null) {
                                        libraryStatus = "Selected server not found"
                                    } else {
                                        val workId = com.podrecorder.publish.UploadWorker.enqueue(
                                            context = this@MainActivity,
                                            recordingId = item.id,
                                            serverId = server.id,
                                            title = form.title,
                                            description = form.description,
                                            useProcessed = form.useProcessedAudio,
                                            saveAsDraft = form.saveAsDraft,
                                        )
                                        uploadProgress[item.id] = 0
                                        WorkManager.getInstance(this@MainActivity)
                                            .getWorkInfoByIdLiveData(workId)
                                            .observe(this@MainActivity) { info ->
                                                when (info?.state) {
                                                    WorkInfo.State.RUNNING -> {
                                                        val pct = info.progress.getInt(com.podrecorder.publish.UploadWorker.KEY_PROGRESS, 0)
                                                        uploadProgress[item.id] = pct
                                                    }
                                                    WorkInfo.State.SUCCEEDED -> {
                                                        uploadProgress.remove(item.id)
                                                        val stateLabel = info.outputData.getString(com.podrecorder.publish.UploadWorker.KEY_STATUS) ?: "UPLOADED"
                                                        libraryStatus = "Uploaded to ${server.name} as $stateLabel"
                                                    }
                                                    WorkInfo.State.FAILED -> {
                                                        uploadProgress.remove(item.id)
                                                        val err = info.outputData.getString(com.podrecorder.publish.UploadWorker.KEY_ERROR)
                                                        libraryStatus = "Upload failed: ${err ?: "unknown error"}"
                                                    }
                                                    WorkInfo.State.CANCELLED -> {
                                                        uploadProgress.remove(item.id)
                                                    }
                                                    else -> Unit
                                                }
                                            }
                                        libraryStatus = "Upload queued for ${server.name}"
                                    }
                                },
                            )

                            AppScreen.SETTINGS -> {
                                val dfnManager = remember { DeepFilterNet3ModelManager(File(filesDir, "models")) }
                                val dfnInstalled = remember(modelVersion) { dfnManager.isInstalled() }
                                val dfnSize = remember(modelVersion) { dfnManager.installedSizeBytes() }
                                val activePreset = WhisperModelPreset.fromId(settings.transcriptionModelId)
                                val activeWhisperManager = remember(activePreset) {
                                    WhisperModelManager(AppStorage.modelsDir(this@MainActivity), activePreset)
                                }
                                val whisperInstalled = remember(modelVersion, activePreset) { activeWhisperManager.isInstalled() }
                                val whisperSize = remember(modelVersion, activePreset) { activeWhisperManager.installedSizeBytes() }
                                SettingsScreen(
                                    settings = settings,
                                    availableMics = availableMics,
                                    isRecordingActive = recordingState.status == RecordingStatus.RECORDING,
                                    testingMicId = testingMicId,
                                    micTestPhase = micTestPhase,
                                    micTestLevel = micTestLevel,
                                    modelInstalled = whisperInstalled,
                                    modelSizeBytes = whisperSize,
                                    denoiserInstalled = dfnInstalled,
                                    denoiserSizeBytes = dfnSize,
                                    modelStatusMessage = modelStatus,
                                    onUpdateSettings = { transform ->
                                        val prevAllowScreenOff = settings.allowScreenOffRecording
                                        val nextAllowScreenOff = transform(settings).allowScreenOffRecording
                                        scope.launch { settingsPrefs.update(transform) }
                                        if (prevAllowScreenOff != nextAllowScreenOff &&
                                            recordingState.status != RecordingStatus.IDLE
                                        ) {
                                            sendServiceAction(
                                                action = RecordingService.ACTION_UPDATE_SCREEN_OFF,
                                                allowScreenOff = nextAllowScreenOff,
                                            )
                                        }
                                    },
                                    onTestMic = { mic ->
                                        val hasMicPerm = ContextCompat.checkSelfPermission(
                                            this@MainActivity,
                                            Manifest.permission.RECORD_AUDIO,
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (!hasMicPerm) {
                                            modelStatus = "Grant microphone permission to test mic."
                                            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                        } else if (testingMicId == mic.id) {
                                            micTestJob?.cancel()
                                            testingMicId = null
                                            micTestPhase = null
                                            micTestLevel = 0f
                                        } else {
                                            micTestJob?.cancel()
                                            testingMicId = mic.id
                                            micTestPhase = MicTestPhase.RECORDING
                                            micTestLevel = 0f
                                            micTestJob = scope.launch {
                                                val res = MicTester.recordAndPlayback(
                                                    preferredDevice = micSelector.findDeviceById(mic.id),
                                                    isCancelled = { testingMicId != mic.id },
                                                    onProgress = { phase, level ->
                                                        micTestPhase = phase
                                                        micTestLevel = level
                                                    },
                                                )
                                                if (res.isFailure) {
                                                    modelStatus = "Mic test failed: ${res.exceptionOrNull()?.message}"
                                                }
                                                if (testingMicId == mic.id) {
                                                    testingMicId = null
                                                    micTestPhase = null
                                                    micTestLevel = 0f
                                                }
                                            }
                                        }
                                    },
                                    onChooseExportFolder = { folderPickerLauncher.launch(null) },
                                    onResetExportFolder = {
                                        scope.launch { settingsPrefs.update { it.copy(exportFolderUri = null) } }
                                        modelStatus = "Reset to Downloads/PodRecorder/"
                                    },
                                    onSaveServer = { config, creds ->
                                        if (config.serverType == ServerType.CASTOPOD) {
                                            if (creds.username.isNotBlank()) {
                                                credentialStore.putSecret(CredentialStore.serverUserKey(config.id), creds.username)
                                            }
                                            if (creds.password.isNotEmpty()) {
                                                credentialStore.putSecret(CredentialStore.serverPassKey(config.id), creds.password)
                                            }
                                        } else {
                                            if (creds.bearerToken.isNotBlank()) {
                                                credentialStore.putSecret(CredentialStore.serverTokenKey(config.id), creds.bearerToken)
                                            }
                                        }
                                        scope.launch {
                                            settingsPrefs.update { cur ->
                                                val exists = cur.servers.any { it.id == config.id }
                                                val updated = if (exists) {
                                                    cur.servers.map { if (it.id == config.id) config else it }
                                                } else {
                                                    cur.servers + config
                                                }
                                                cur.copy(
                                                    servers = updated,
                                                    defaultServerId = cur.defaultServerId ?: config.id,
                                                )
                                            }
                                        }
                                        modelStatus = "Saved server: ${config.name}"
                                    },
                                    onDeleteServer = { config ->
                                        credentialStore.removeServerSecrets(config.id)
                                        scope.launch {
                                            settingsPrefs.update { cur ->
                                                val remaining = cur.servers.filterNot { it.id == config.id }
                                                val nextDefault = if (cur.defaultServerId == config.id) {
                                                    remaining.firstOrNull()?.id
                                                } else {
                                                    cur.defaultServerId
                                                }
                                                cur.copy(servers = remaining, defaultServerId = nextDefault)
                                            }
                                        }
                                        modelStatus = "Deleted server: ${config.name}"
                                    },
                                    onSetDefaultServer = { serverId ->
                                        scope.launch {
                                            settingsPrefs.update { it.copy(defaultServerId = serverId) }
                                        }
                                    },
                                    onLoadServerCredentials = { server ->
                                        if (server.serverType == ServerType.CASTOPOD) {
                                            com.podrecorder.ui.ServerCredentialsInput(
                                                username = credentialStore.getSecret(CredentialStore.serverUserKey(server.id)).orEmpty(),
                                                password = credentialStore.getSecret(CredentialStore.serverPassKey(server.id)).orEmpty(),
                                            )
                                        } else {
                                            com.podrecorder.ui.ServerCredentialsInput(
                                                bearerToken = credentialStore.getSecret(CredentialStore.serverTokenKey(server.id)).orEmpty(),
                                            )
                                        }
                                    },
                                    onTestServer = { server, creds ->
                                        val dest: com.podrecorder.publish.UploadDestination =
                                            if (server.serverType == ServerType.CASTOPOD) {
                                                com.podrecorder.publish.CastopodDestination(
                                                    baseUrl = server.baseUrl,
                                                    podcastId = server.podcastId,
                                                    username = creds.username,
                                                    password = creds.password,
                                                )
                                            } else {
                                                com.podrecorder.publish.KutPodDestination(
                                                    baseUrl = server.baseUrl,
                                                    bearerToken = creds.bearerToken,
                                                )
                                            }
                                        dest.testConnection()
                                    },
                                    onDownloadDenoiserModel = { url ->
                                        scope.launch {
                                            denoiserStatus = "Downloading DeepFilterNet3..."
                                            val archive = File(dfnManager.modelDir(), "DeepFilterNet3_onnx.tar.gz")
                                            val dlRes = modelManager.downloadAsset(url, archive)
                                            if (dlRes.isFailure) {
                                                denoiserStatus = "Download failed: ${dlRes.exceptionOrNull()?.message}"
                                                return@launch
                                            }
                                            denoiserStatus = "Extracting DeepFilterNet3..."
                                            val exRes = withContext(Dispatchers.IO) {
                                                dfnManager.extractModelArchive(archive)
                                            }
                                            denoiserStatus = exRes.fold(
                                                onSuccess = {
                                                    "DeepFilterNet3 ready (${dfnManager.installedSizeBytes() / (1024 * 1024)} MB)"
                                                },
                                                onFailure = { "Extraction failed: ${it.message}" },
                                            )
                                            modelVersion++
                                        }
                                    },
                                    onCheckDenoiserModel = {
                                        val ok = dfnManager.isInstalled()
                                        denoiserStatus = if (ok) {
                                            "DeepFilterNet3 verified OK (${dfnManager.installedSizeBytes() / (1024 * 1024)} MB)"
                                        } else {
                                            "DeepFilterNet3 incomplete — delete and re-download"
                                        }
                                        modelVersion++
                                    },
                                    onDeleteDenoiserModel = {
                                        dfnManager.deleteModel()
                                        denoiserStatus = "DeepFilterNet3 deleted"
                                        modelVersion++
                                    },
                                    onDownloadTranscriptionModel = { url ->
                                        scope.launch {
                                            modelStatus = "Downloading ${activePreset.label}..."
                                            val archive = File(activeWhisperManager.modelDir(), "whisper-bundle.tar.bz2")
                                            val downloadRes = activeWhisperManager.downloadAsset(
                                                urlString = url,
                                                targetFile = archive,
                                                onProgress = { read, total ->
                                                    val mbRead = read / (1024 * 1024)
                                                    val mbTotal = if (total > 0) " / ${total / (1024 * 1024)} MB" else " MB"
                                                    runOnUiThread {
                                                        modelStatus = "Downloading ${activePreset.label}: $mbRead$mbTotal"
                                                    }
                                                },
                                            )
                                            if (downloadRes.isFailure) {
                                                modelStatus = "Download failed: ${downloadRes.exceptionOrNull()?.message}"
                                                return@launch
                                            }
                                            modelStatus = "Extracting ${activePreset.label}..."
                                            val extractRes = withContext(Dispatchers.IO) {
                                                activeWhisperManager.extractModelArchive(archive)
                                            }
                                            modelStatus = extractRes.fold(
                                                onSuccess = {
                                                    "${activePreset.label} ready (${activeWhisperManager.installedSizeBytes() / (1024 * 1024)} MB)"
                                                },
                                                onFailure = { "Extraction failed: ${it.message}" },
                                            )
                                            modelVersion++
                                        }
                                    },
                                    onCheckTranscriptionModel = {
                                        val ok = activeWhisperManager.isInstalled()
                                        modelStatus = if (ok) {
                                            "${activePreset.label} verified OK (${activeWhisperManager.installedSizeBytes() / (1024 * 1024)} MB)"
                                        } else {
                                            "${activePreset.label} incomplete — delete and re-download"
                                        }
                                        modelVersion++
                                    },
                                    onDeleteTranscriptionModel = {
                                        activeWhisperManager.deleteModel()
                                        modelStatus = "${activePreset.label} deleted"
                                        modelVersion++
                                    },
                                    denoiserStatusMessage = denoiserStatus,
                                    geminiNanoStatusMessage = geminiNanoStatus,
                                    storageUsage = remember(storageVersion, modelVersion, recordings.size) {
                                        AppStorage.computeUsage(this@MainActivity)
                                    },
                                    onCleanupRawWavs = {
                                        scope.launch {
                                            val (count, freed) = withContext(Dispatchers.IO) {
                                                AppStorage.deleteProcessedRawWavs(recordings)
                                            }
                                            storageVersion++
                                            val mb = String.format(java.util.Locale.US, "%.1f MB", freed / (1024.0 * 1024.0))
                                            libraryStatus = if (count > 0) {
                                                "Deleted $count raw WAV(s), freed $mb"
                                            } else {
                                                "No processed raw WAVs to clean up"
                                            }
                                        }
                                    },
                                    onPrepareGeminiNano = {
                                        scope.launch {
                                            geminiNanoStatus = "Checking Gemini Nano status..."
                                            val processor = MlKitAiCorePostProcessor(
                                                context = this@MainActivity,
                                                languageCode = settings.transcriptionLanguage,
                                            )
                                            geminiNanoStatus = processor.prepareModels { msg ->
                                                runOnUiThread { geminiNanoStatus = msg }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                        }
                        errorDialog?.let { (title, message) ->
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { errorDialog = null },
                                title = { androidx.compose.material3.Text(title) },
                                text = { androidx.compose.material3.Text(message) },
                                confirmButton = {
                                    androidx.compose.material3.TextButton(onClick = { errorDialog = null }) {
                                        androidx.compose.material3.Text("OK")
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun sendServiceAction(
        action: String,
        micId: Int? = null,
        allowScreenOff: Boolean? = null,
    ) {
        val intent = Intent(this, RecordingService::class.java).apply {
            this.action = action
            if (micId != null) putExtra(RecordingService.EXTRA_MIC_ID, micId)
            if (allowScreenOff != null) putExtra(RecordingService.EXTRA_ALLOW_SCREEN_OFF, allowScreenOff)
        }
        if (action == RecordingService.ACTION_START) {
            ContextCompat.startForegroundService(this, intent)
        } else {
            startService(intent)
        }
    }

    private suspend fun importAttachment(uri: Uri, target: RecordingEntity, kind: String): String =
        withContext(Dispatchers.IO) {
            val metaDir = File(filesDir, "metadata").apply { mkdirs() }
            if (kind == "cover") {
                val mime = contentResolver.getType(uri).orEmpty()
                val ext = if (mime == "image/png") "png" else "jpg"
                val dest = File(metaDir, "${target.stem}_cover.$ext")
                val temp = File(metaDir, ".tmp_${dest.name}")
                return@withContext try {
                    contentResolver.openInputStream(uri)?.use { input ->
                        temp.outputStream().use { out -> input.copyTo(out) }
                    } ?: return@withContext "Unable to open selected cover image"
                    if (dest.exists()) dest.delete()
                    check(temp.renameTo(dest)) { "Failed to save cover image" }
                    val safUri = settingsPrefs.settings.first().exportFolderUri
                    AppStorage.syncExport(this@MainActivity, dest, AppStorage.SUB_METADATA, safUri)
                    db.recordingDao().upsert(target.copy(coverPath = dest.absolutePath))
                    "Attached cover: ${dest.name}"
                } catch (e: Exception) {
                    temp.delete()
                    "Invalid cover image: ${e.message ?: "error"}"
                }
            }

            val temp = File(cacheDir, "import_${System.currentTimeMillis()}.vtt")
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { out -> input.copyTo(out) }
                } ?: return@withContext "Unable to open selected file"
                val result = MetadataAttachmentValidator.importTranscriptFile(temp, metaDir, target.stem)
                when (result) {
                    is AttachmentValidationResult.Valid -> {
                        val updated = target.copy(transcriptPath = result.file.absolutePath)
                        val safUri = settingsPrefs.settings.first().exportFolderUri
                        AppStorage.syncExport(this@MainActivity, result.file, AppStorage.SUB_TRANSCRIPTS, safUri)
                        db.recordingDao().upsert(updated)
                        "Attached ${result.file.name}"
                    }
                    is AttachmentValidationResult.Invalid -> "Invalid file: ${result.reason}"
                }
            } finally {
                temp.delete()
            }
        }

    companion object {
        const val ACTION_QUICK_RECORD = "com.podrecorder.ACTION_QUICK_RECORD"
        const val EXTRA_QUICK_RECORD = "extra_quick_record"
    }
}

@androidx.compose.runtime.Composable
private fun NavTabIcon(screen: AppScreen) {
    val tint = androidx.compose.material3.LocalContentColor.current
    androidx.compose.foundation.Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.085f
        when (screen) {
            AppScreen.RECORD -> {
                // Microphone capsule + stand
                drawRoundRect(
                    color = tint,
                    topLeft = androidx.compose.ui.geometry.Offset(w * 0.34f, h * 0.1f),
                    size = androidx.compose.ui.geometry.Size(w * 0.32f, h * 0.46f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.16f, w * 0.16f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
                )
                drawArc(
                    color = tint,
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(w * 0.2f, h * 0.28f),
                    size = androidx.compose.ui.geometry.Size(w * 0.6f, h * 0.42f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
                drawLine(color = tint, start = androidx.compose.ui.geometry.Offset(w * 0.5f, h * 0.7f), end = androidx.compose.ui.geometry.Offset(w * 0.5f, h * 0.9f), strokeWidth = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawLine(color = tint, start = androidx.compose.ui.geometry.Offset(w * 0.32f, h * 0.9f), end = androidx.compose.ui.geometry.Offset(w * 0.68f, h * 0.9f), strokeWidth = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
            AppScreen.LIBRARY -> {
                // Three horizontal list lines with bullets
                listOf(0.24f, 0.5f, 0.76f).forEach { y ->
                    drawCircle(color = tint, radius = w * 0.06f, center = androidx.compose.ui.geometry.Offset(w * 0.18f, h * y))
                    drawLine(
                        color = tint,
                        start = androidx.compose.ui.geometry.Offset(w * 0.34f, h * y),
                        end = androidx.compose.ui.geometry.Offset(w * 0.86f, h * y),
                        strokeWidth = stroke,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }
            }
            AppScreen.SETTINGS -> {
                // Gear ring + teeth + center hole
                val center = androidx.compose.ui.geometry.Offset(w * 0.5f, h * 0.5f)
                drawCircle(color = tint, radius = w * 0.26f, center = center, style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke))
                drawCircle(color = tint, radius = w * 0.09f, center = center, style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke))
                for (i in 0 until 8) {
                    val angle = i * (Math.PI / 4.0)
                    val sx = center.x + (kotlin.math.cos(angle) * w * 0.29f).toFloat()
                    val sy = center.y + (kotlin.math.sin(angle) * h * 0.29f).toFloat()
                    val ex = center.x + (kotlin.math.cos(angle) * w * 0.43f).toFloat()
                    val ey = center.y + (kotlin.math.sin(angle) * h * 0.43f).toFloat()
                    drawLine(color = tint, start = androidx.compose.ui.geometry.Offset(sx, sy), end = androidx.compose.ui.geometry.Offset(ex, ey), strokeWidth = stroke * 1.2f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
        }
    }
}
