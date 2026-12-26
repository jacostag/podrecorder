package com.podrecorder.transcription

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.podrecorder.data.AppStorage
import com.podrecorder.data.RecordingDatabase
import com.podrecorder.data.SettingsPreferences
import com.podrecorder.data.TranscriptFormatMode
import com.podrecorder.processing.ProcessingWorker
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.UUID

/**
 * Background WorkManager job that runs offline Whisper transcription on a recording's
 * processed audio (falling back to raw WAV), optionally runs guarded AICore cleanup,
 * writes VTT/SRT under `transcripts/`, mirrors to the export folder, and updates Room.
 */
class TranscriptionWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val recordingId = inputData.getLong(KEY_RECORDING_ID, -1L)
        if (recordingId <= 0L) return Result.failure(workDataOf(KEY_ERROR to "Missing recording ID"))

        val db = RecordingDatabase.getInstance(applicationContext)
        val recording = db.recordingDao().getById(recordingId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "Recording not found"))

        val settings = SettingsPreferences(applicationContext).settings.first()
        val preset = WhisperModelPreset.fromId(settings.transcriptionModelId)
        val modelManager = WhisperModelManager(AppStorage.modelsDir(applicationContext), preset)
        if (!modelManager.isInstalled()) {
            return Result.failure(workDataOf(KEY_ERROR to "Install ${preset.label} in Settings first."))
        }

        val chainedProcessedPath = inputData.getString(ProcessingWorker.KEY_OUTPUT_PATH)
        val targetAudio = TranscriptFormatter.targetAudioFile(
            File(recording.rawWavPath),
            chainedProcessedPath ?: recording.processedPath,
        )
        if (!targetAudio.exists()) {
            return Result.failure(workDataOf(KEY_ERROR to "Audio file not found: ${targetAudio.name}"))
        }

        return try {
            val transcriber = SherpaOnnxTranscriber(modelManager)
            val rawSegments = transcriber.transcribe(
                audioFile = targetAudio,
                language = settings.transcriptionLanguage,
                isCancelled = { isStopped },
            )
            if (isStopped) return Result.failure(workDataOf(KEY_ERROR to "Transcription cancelled"))

            val postProcessor: AiCorePostProcessor = if (settings.enableAiCoreCleanup) {
                MlKitAiCorePostProcessor(
                    context = applicationContext,
                    languageCode = settings.transcriptionLanguage,
                )
            } else {
                NoOpAiCorePostProcessor()
            }
            val postResult = postProcessor.process(rawSegments)

            val formats = when (TranscriptFormatMode.fromStorage(settings.transcriptFormatMode)) {
                TranscriptFormatMode.VTT -> listOf(TranscriptFormat.VTT)
                TranscriptFormatMode.SRT -> listOf(TranscriptFormat.SRT)
                TranscriptFormatMode.BOTH -> listOf(TranscriptFormat.VTT, TranscriptFormat.SRT)
            }

            val transcriptsDir = File(applicationContext.filesDir, AppStorage.SUB_TRANSCRIPTS).apply { mkdirs() }
            val durationMs = recording.durationMs.coerceAtLeast(
                postResult.segments.maxOfOrNull { it.endMs } ?: 0L,
            )
            val writtenFiles = formats.map { fmt ->
                val outFile = TranscriptFormatter.writeTranscriptFile(
                    outputDir = transcriptsDir,
                    stem = recording.stem,
                    format = fmt,
                    segments = postResult.segments,
                    audioDurationMs = durationMs,
                )
                AppStorage.syncExport(
                    context = applicationContext,
                    file = outFile,
                    subfolder = AppStorage.SUB_TRANSCRIPTS,
                    safTreeUriString = settings.exportFolderUri,
                )
                outFile
            }

            val primaryFile = writtenFiles.first()
            val fresh = db.recordingDao().getById(recordingId) ?: recording
            db.recordingDao().upsert(
                fresh.copy(
                    processedPath = fresh.processedPath ?: chainedProcessedPath,
                    transcriptPath = primaryFile.absolutePath,
                    titleDraft = postResult.titleDraft ?: fresh.titleDraft,
                ),
            )

            Result.success(
                workDataOf(
                    KEY_TRANSCRIPT_PATH to primaryFile.absolutePath,
                    KEY_TITLE_DRAFT to (postResult.titleDraft ?: ""),
                    KEY_SUMMARY_DRAFT to (postResult.summaryDraft ?: ""),
                    KEY_AI_NOTE to (postResult.diagnostic ?: ""),
                ),
            )
        } catch (t: Throwable) {
            Result.failure(workDataOf(KEY_ERROR to (t.message ?: "Transcription failed")))
        }
    }

    companion object {
        const val KEY_RECORDING_ID = "recording_id"
        const val KEY_TRANSCRIPT_PATH = "transcript_path"
        const val KEY_TITLE_DRAFT = "title_draft"
        const val KEY_SUMMARY_DRAFT = "summary_draft"
        const val KEY_AI_NOTE = "ai_note"
        const val KEY_ERROR = "error"

        fun buildRequest(recordingId: Long): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<TranscriptionWorker>()
                .setInputData(workDataOf(KEY_RECORDING_ID to recordingId))
                .build()

        fun enqueue(context: Context, recordingId: Long): UUID {
            val req = buildRequest(recordingId)
            WorkManager.getInstance(context).enqueue(req)
            return req.id
        }
    }
}
