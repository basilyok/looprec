package com.basilyok.looprec.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.basilyok.looprec.LoopRecApplication
import com.basilyok.looprec.model.TranscriptionProvider
import com.basilyok.looprec.model.TranscriptionStatus
import com.basilyok.looprec.transcription.AssemblyAiClient
import com.basilyok.looprec.transcription.DeepgramClient
import com.basilyok.looprec.transcription.GeminiTranscribeClient
import com.basilyok.looprec.transcription.OpenAiDiarizeClient
import com.basilyok.looprec.transcription.SummaryGenerator
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.IOException

class TranscribeClipWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val clipId = inputData.getString(KEY_CLIP_ID) ?: return Result.failure()
        val app = applicationContext as LoopRecApplication
        val clipsRepo = app.savedClipsRepository
        val settings = app.settingsRepository.settingsFlow.first()
        val creds = app.secureCredentialsStore

        val clip = clipsRepo.getClipById(clipId) ?: return Result.success()
        if (!clip.file.exists() || clip.file.length() <= 0L) {
            // Attempt on-demand download first if this clip is remote-only
            if (clip.isCloudBackedUp) {
                val dl = app.syncEngine.downloadRemoteAudio(clipId)
                if (dl.isFailure) {
                    clipsRepo.updateTranscriptionStatus(
                        clipId,
                        TranscriptionStatus.FAILED,
                        "Download the audio clip first before transcribing."
                    )
                    return Result.failure()
                }
            } else {
                return Result.failure()
            }
        }

        val provider = settings.transcriptionProvider
        val apiKey = creds.getApiKey(provider)
        if (apiKey.isBlank()) {
            clipsRepo.updateTranscriptionStatus(
                clipId,
                TranscriptionStatus.FAILED,
                "Add your ${provider.title} API key in Settings to transcribe."
            )
            return Result.failure()
        }

        clipsRepo.updateTranscriptionStatus(clipId, TranscriptionStatus.IN_PROGRESS, null)
        val chunkDir = File(applicationContext.cacheDir, "transcribe_chunks")

        return try {
            val client = when (provider) {
                TranscriptionProvider.DEEPGRAM -> DeepgramClient()
                TranscriptionProvider.ASSEMBLY_AI -> AssemblyAiClient()
                TranscriptionProvider.OPENAI -> OpenAiDiarizeClient(chunkTempDir = chunkDir)
                TranscriptionProvider.GEMINI -> GeminiTranscribeClient(chunkTempDir = chunkDir)
            }

            var transcript = client.transcribe(
                audioFile = clip.file,
                durationMs = clip.durationMs,
                apiKey = apiKey,
                languageCode = settings.transcriptionLanguageCode
            )

            // Cross-clip automatic speaker voiceprint matching (runs lazily on-device)
            if (settings.speakerVoiceprintsEnabled && app.voiceprintModelManager.isReady()) {
                transcript = app.speakerVoiceprintEngine.matchSpeakersInTranscript(
                    audioFile = clip.file,
                    transcript = transcript,
                    knownRepo = app.knownSpeakersRepository
                )
            }

            // Optional AI title + bullet summary
            if (settings.aiSummaryEnabled) {
                val summary = runCatching {
                    SummaryGenerator().generate(
                        transcript = transcript,
                        activeProvider = provider,
                        summaryProvider = settings.summaryProvider,
                        credentialsStore = creds
                    )
                }.getOrNull()
                if (summary != null) {
                    transcript = transcript.copy(
                        aiTitle = summary.title,
                        summaryBullets = summary.bullets
                    )
                }
            }

            clipsRepo.applyTranscriptionResult(clipId, transcript)

            // Push updated transcript, AI title, and summary to cloud immediately
            if (settings.googleDriveSyncEnabled || settings.safSyncEnabled) {
                app.cloudWorkScheduler.enqueuePushClip(clipId, settings)
            }
            Result.success()
        } catch (io: IOException) {
            val msg = io.message ?: "Network error during transcription."
            if (runAttemptCount < 2 && isTransientHttpError(msg)) {
                Result.retry()
            } else {
                clipsRepo.updateTranscriptionStatus(clipId, TranscriptionStatus.FAILED, msg)
                Result.failure()
            }
        } catch (t: Throwable) {
            clipsRepo.updateTranscriptionStatus(
                clipId,
                TranscriptionStatus.FAILED,
                t.message ?: "Transcription failed."
            )
            Result.failure()
        }
    }

    private fun isTransientHttpError(message: String): Boolean {
        return message.contains("HTTP 429") ||
            message.contains("HTTP 500") ||
            message.contains("HTTP 502") ||
            message.contains("HTTP 503") ||
            message.contains("HTTP 504") ||
            message.contains("timed out", ignoreCase = true) ||
            message.contains("Unable to resolve host", ignoreCase = true)
    }

    companion object {
        const val KEY_CLIP_ID = "clip_id"
    }
}
