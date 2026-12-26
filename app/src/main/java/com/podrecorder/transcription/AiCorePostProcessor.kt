package com.podrecorder.transcription

import android.content.Context
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.proofreading.ProofreaderOptions
import com.google.mlkit.genai.proofreading.Proofreading
import com.google.mlkit.genai.proofreading.ProofreadingRequest
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.SummarizerOptions
import kotlinx.coroutines.guava.await

data class PostProcessResult(
    val segments: List<TranscriptSegment>,
    val titleDraft: String? = null,
    val summaryDraft: String? = null,
    val diagnostic: String? = null,
)

data class DraftResult(
    val titleDraft: String? = null,
    val summaryDraft: String? = null,
    val diagnostic: String? = null,
)

/** Strips WEBVTT/SRT headers, cue numbers, and timestamp lines, returning plain spoken text. */
fun stripTranscriptCues(rawText: String): String {
    val cueLine = Regex("""^\d{2}:\d{2}:\d{2}[,.]\d{3}\s+-->\s+\d{2}:\d{2}:\d{2}[,.]\d{3}.*$""")
    return rawText
        .lineSequence()
        .map { it.trim() }
        .filter { line ->
            line.isNotEmpty() &&
                !line.startsWith("WEBVTT") &&
                !cueLine.matches(line) &&
                line.toIntOrNull() == null
        }
        .joinToString(" ")
        .trim()
}

/** Derives a concise suggested title (up to ~8 words / 60 chars) from a summary or transcript. */
fun deriveTitleDraft(summary: String?, segments: List<TranscriptSegment> = emptyList()): String? {
    val source = summary?.takeIf { it.isNotBlank() }
        ?: segments.firstOrNull { it.text.isNotBlank() }?.text
        ?: return null
    val firstLine = source
        .lineSequence()
        .map { it.trim().trimStart('-', '*', '•', ' ', '1', '2', '3', '.', ')') }
        .firstOrNull { it.isNotBlank() }
        ?: return null
    val sentence = firstLine.substringBefore('.').substringBefore('!').substringBefore('?').trim()
    val words = sentence.split(Regex("\\s+")).filter { it.isNotBlank() }
    if (words.isEmpty()) return null
    val candidate = words.take(8).joinToString(" ")
    return if (candidate.length <= 60) candidate else candidate.take(57).trimEnd() + "..."
}

/** Optional on-device post-pass for punctuation/casing cleanup and episode summary drafting. */
interface AiCorePostProcessor {
    suspend fun isAvailable(): Boolean
    suspend fun process(segments: List<TranscriptSegment>): PostProcessResult
}

/** Safe fallback used when AICore / Gemini Nano is disabled or unavailable on the device. */
class NoOpAiCorePostProcessor : AiCorePostProcessor {
    override suspend fun isAvailable(): Boolean = false
    override suspend fun process(segments: List<TranscriptSegment>): PostProcessResult =
        PostProcessResult(segments = segments, summaryDraft = null)
}

/**
 * Guarded AICore / Gemini Nano adapter that enforces immutable Whisper timestamps
 * and gracefully skips cleanup if the on-device model is unavailable or errors.
 */
class GuardedAiCorePostProcessor(
    private val availabilityCheck: suspend () -> Boolean = { hasAiCorePackage() },
    private val refineText: (suspend (String) -> String)? = null,
    private val summarize: (suspend (String) -> String?)? = null,
) : AiCorePostProcessor {

    override suspend fun isAvailable(): Boolean =
        runCatching { availabilityCheck() }.getOrDefault(false)

    override suspend fun process(segments: List<TranscriptSegment>): PostProcessResult {
        if (segments.isEmpty() || !isAvailable()) {
            return PostProcessResult(segments = segments, summaryDraft = null)
        }
        val refiner = refineText
        val cleaned = if (refiner != null) {
            val refined = segments.map { seg ->
                runCatching { refiner.invoke(seg.text) }.getOrDefault(seg.text)
            }
            mergeCleanedTexts(segments, refined)
        } else {
            segments
        }
        val summarizer = summarize
        val summary = if (summarizer != null) {
            val fullText = cleaned.joinToString(" ") { it.text }
            runCatching { summarizer.invoke(fullText)?.trim()?.ifEmpty { null } }.getOrNull()
        } else {
            null
        }
        return PostProcessResult(
            segments = cleaned,
            titleDraft = deriveTitleDraft(summary, cleaned),
            summaryDraft = summary,
        )
    }

    companion object {
        /**
         * Replaces only segment text while strictly preserving every original `startMs`/`endMs`.
         * Blank or missing replacements keep the original Whisper text intact.
         */
        fun mergeCleanedTexts(
            original: List<TranscriptSegment>,
            cleanedTexts: List<String>,
        ): List<TranscriptSegment> = original.mapIndexed { idx, seg ->
            val replacement = cleanedTexts.getOrNull(idx)?.trim()
            if (replacement.isNullOrEmpty()) seg else seg.copy(text = replacement)
        }

        private fun hasAiCorePackage(): Boolean = try {
            Class.forName("com.google.mlkit.genai.summarization.Summarization")
            true
        } catch (_: ClassNotFoundException) {
            false
        }
    }
}

/**
 * On-device ML Kit GenAI (AICore / Gemini Nano) post-processor.
 * Handles `AVAILABLE`, `DOWNLOADABLE`, `DOWNLOADING`, and `UNAVAILABLE` feature states,
 * runs Proofreading (`InputType.VOICE`) per segment preserving original timestamps,
 * and runs Summarization (`THREE_BULLETS`, auto-truncated) for an episode description draft.
 */
class MlKitAiCorePostProcessor(
    context: Context,
    private val languageCode: String = "auto",
) : AiCorePostProcessor {
    private val appContext = context.applicationContext

    override suspend fun isAvailable(): Boolean = runCatching {
        val proofreader = Proofreading.getClient(buildProofreaderOptions())
        val summarizer = Summarization.getClient(buildSummarizerOptions())
        try {
            val pStatus = proofreader.checkFeatureStatus().await()
            val sStatus = summarizer.checkFeatureStatus().await()
            pStatus == FeatureStatus.AVAILABLE || sStatus == FeatureStatus.AVAILABLE
        } finally {
            proofreader.close()
            summarizer.close()
        }
    }.getOrDefault(false)

    /**
     * Checks status and triggers AICore on-demand download for Proofreading and Summarization
     * when either reports `DOWNLOADABLE`. Returns a human-readable status summary.
     */
    suspend fun prepareModels(onStatus: (String) -> Unit = {}): String {
        val proofReady = runCatching {
            val client = Proofreading.getClient(buildProofreaderOptions())
            try {
                ensureReady(
                    label = "Proofreading",
                    status = client.checkFeatureStatus().await(),
                    download = { cb -> client.downloadFeature(cb).await() },
                    onStatus = onStatus,
                )
            } finally {
                client.close()
            }
        }.getOrElse { e ->
            val detail = formatError(e)
            onStatus("Proofreading error: $detail")
            "Proofreading: error ($detail)"
        }

        val sumReady = runCatching {
            val client = Summarization.getClient(buildSummarizerOptions())
            try {
                ensureReady(
                    label = "Summarization",
                    status = client.checkFeatureStatus().await(),
                    download = { cb -> client.downloadFeature(cb).await() },
                    onStatus = onStatus,
                )
            } finally {
                client.close()
            }
        }.getOrElse { e ->
            val detail = formatError(e)
            onStatus("Summarization error: $detail")
            "Summarization: error ($detail)"
        }

        return "$proofReady • $sumReady"
    }

    /** Generates a title + summary draft directly from plain transcript text without proofreading segments. */
    suspend fun generateDraftsFromText(fullText: String): DraftResult {
        val trimmed = fullText.trim()
        if (trimmed.isBlank()) return DraftResult(diagnostic = "Transcript is empty")
        var note: String? = null
        val summary = runCatching {
            val client = Summarization.getClient(buildSummarizerOptions())
            try {
                val status = client.checkFeatureStatus().await()
                val ready = awaitReady(
                    status = status,
                    download = { cb -> client.downloadFeature(cb).await() },
                )
                if (!ready) {
                    note = "Summarization unavailable (${statusLabel(status)})"
                    null
                } else {
                    runCatching { client.prepareInferenceEngine().await() }
                    val req = SummarizationRequest.builder(trimmed).build()
                    val text = client.runInference(req).await().summary.trim().ifEmpty { null }
                    if (text == null) note = "Summarization returned empty text"
                    text
                }
            } finally {
                client.close()
            }
        }.getOrElse { e ->
            note = "Summarization error (${formatError(e)})"
            null
        }
        return DraftResult(
            titleDraft = deriveTitleDraft(summary, listOf(TranscriptSegment(0L, 0L, trimmed))),
            summaryDraft = summary,
            diagnostic = note,
        )
    }

    override suspend fun process(segments: List<TranscriptSegment>): PostProcessResult {
        if (segments.isEmpty()) return PostProcessResult(segments = segments, summaryDraft = null)

        val notes = mutableListOf<String>()
        val cleaned = runCatching {
            val client = Proofreading.getClient(buildProofreaderOptions())
            try {
                val status = client.checkFeatureStatus().await()
                val ready = awaitReady(
                    status = status,
                    download = { cb -> client.downloadFeature(cb).await() },
                )
                if (!ready) {
                    notes += "Proofreading unavailable (${statusLabel(status)})"
                    segments
                } else {
                    runCatching { client.prepareInferenceEngine().await() }
                    val refined = segments.map { seg ->
                        runCatching {
                            val req = ProofreadingRequest.builder(seg.text).build()
                            client.runInference(req).await().results.firstOrNull()?.text ?: seg.text
                        }.getOrDefault(seg.text)
                    }
                    GuardedAiCorePostProcessor.mergeCleanedTexts(segments, refined)
                }
            } finally {
                client.close()
            }
        }.getOrElse { e ->
            notes += "Proofreading error (${formatError(e)})"
            segments
        }

        val summary = runCatching {
            val client = Summarization.getClient(buildSummarizerOptions())
            try {
                val status = client.checkFeatureStatus().await()
                val ready = awaitReady(
                    status = status,
                    download = { cb -> client.downloadFeature(cb).await() },
                )
                if (!ready) {
                    notes += "Summarization unavailable (${statusLabel(status)})"
                    null
                } else {
                    runCatching { client.prepareInferenceEngine().await() }
                    val fullText = cleaned.joinToString(" ") { it.text }.trim()
                    if (fullText.isBlank()) {
                        notes += "Summarization skipped (empty transcript)"
                        null
                    } else {
                        val req = SummarizationRequest.builder(fullText).build()
                        val text = client.runInference(req).await().summary.trim().ifEmpty { null }
                        if (text == null) notes += "Summarization returned empty text"
                        text
                    }
                }
            } finally {
                client.close()
            }
        }.getOrElse { e ->
            notes += "Summarization error (${formatError(e)})"
            null
        }

        return PostProcessResult(
            segments = cleaned,
            titleDraft = deriveTitleDraft(summary, cleaned),
            summaryDraft = summary,
            diagnostic = notes.takeIf { it.isNotEmpty() }?.joinToString(" • "),
        )
    }

    private fun statusLabel(status: Int): String = when (status) {
        FeatureStatus.AVAILABLE -> "available"
        FeatureStatus.DOWNLOADABLE -> "downloadable"
        FeatureStatus.DOWNLOADING -> "downloading"
        else -> "unavailable"
    }

    private suspend fun ensureReady(
        label: String,
        status: Int,
        download: suspend (DownloadCallback) -> Unit,
        onStatus: (String) -> Unit,
    ): String = when (status) {
        FeatureStatus.AVAILABLE -> "$label: ready"
        FeatureStatus.DOWNLOADING -> "$label: downloading..."
        FeatureStatus.DOWNLOADABLE -> {
            onStatus("Downloading Gemini Nano ($label)...")
            val ok = runDownload(label, download, onStatus)
            if (ok) "$label: ready" else "$label: download failed"
        }
        else -> "$label: unavailable on this device"
    }

    private suspend fun awaitReady(
        status: Int,
        download: suspend (DownloadCallback) -> Unit,
    ): Boolean = when (status) {
        FeatureStatus.AVAILABLE -> true
        FeatureStatus.DOWNLOADABLE -> runDownload("Gemini Nano", download) {}
        else -> false
    }

    private suspend fun runDownload(
        label: String,
        download: suspend (DownloadCallback) -> Unit,
        onStatus: (String) -> Unit,
    ): Boolean {
        val callback = object : DownloadCallback {
            override fun onDownloadStarted(bytesToDownload: Long) {
                val mb = bytesToDownload / (1024 * 1024)
                onStatus("Downloading $label ($mb MB)...")
            }

            override fun onDownloadProgress(totalBytesDownloaded: Long) {
                val mb = totalBytesDownloaded / (1024 * 1024)
                onStatus("Downloading $label ($mb MB downloaded)...")
            }

            override fun onDownloadCompleted() {
                onStatus("$label download complete.")
            }

            override fun onDownloadFailed(e: GenAiException) {
                onStatus("$label download failed (${formatError(e)})")
            }
        }
        return runCatching {
            download(callback)
            true
        }.getOrElse { e ->
            onStatus("$label download failed: ${formatError(e)}")
            false
        }
    }

    private fun formatError(e: Throwable): String {
        val cause = e.cause
        val causeDetail = cause?.let { c ->
            c.message?.takeIf { it.isNotBlank() }?.let { "${c::class.java.simpleName}: $it" }
                ?: c::class.java.simpleName
        }
        return if (e is GenAiException) {
            val msg = e.message?.takeIf { it.isNotBlank() } ?: causeDetail
            if (msg != null) "code ${e.errorCode}: $msg" else "code ${e.errorCode}"
        } else {
            val msg = e.message?.takeIf { it.isNotBlank() } ?: causeDetail ?: "no message"
            "${e::class.java.simpleName}: $msg"
        }
    }

    private fun buildProofreaderOptions(): ProofreaderOptions {
        val lang = when (languageCode.lowercase()) {
            "es" -> ProofreaderOptions.Language.SPANISH
            "de" -> ProofreaderOptions.Language.GERMAN
            "fr" -> ProofreaderOptions.Language.FRENCH
            else -> ProofreaderOptions.Language.ENGLISH
        }
        return ProofreaderOptions.builder(appContext)
            .setInputType(ProofreaderOptions.InputType.VOICE)
            .setLanguage(lang)
            .build()
    }

    private fun buildSummarizerOptions(): SummarizerOptions =
        SummarizerOptions.builder(appContext)
            .setInputType(SummarizerOptions.InputType.ARTICLE)
            .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
            .setLanguage(SummarizerOptions.Language.ENGLISH)
            .setLongInputAutoTruncationEnabled(true)
            .build()
}
