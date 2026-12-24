package com.basilyok.looprec.voiceprint

import android.content.Context
import com.basilyok.looprec.transcription.TranscriptionHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Downloads and verifies the ~28 MB 3D-Speaker CAM++ ONNX voice-embedding model on demand.
 */
class VoiceprintModelManager(
    private val modelFile: File,
    private val httpClient: OkHttpClient = TranscriptionHttp.sharedClient
) {
    constructor(context: Context) : this(
        modelFile = File(File(context.filesDir, "models"), MODEL_FILE_NAME)
    )

    sealed interface ModelState {
        data object NotDownloaded : ModelState
        data class Downloading(val progress: Float) : ModelState
        data class Ready(val sizeBytes: Long) : ModelState
        data class Error(val message: String) : ModelState
    }

    private val _state = MutableStateFlow(currentDiskState())
    val state: StateFlow<ModelState> = _state.asStateFlow()

    fun getModelFileOrNull(): File? = modelFile.takeIf { it.exists() && it.length() > 1_000_000L }

    fun isReady(): Boolean = getModelFileOrNull() != null

    suspend fun downloadModel(): Result<File> = withContext(Dispatchers.IO) {
        if (_state.value is ModelState.Downloading) {
            return@withContext Result.failure(IllegalStateException("Model download already in progress."))
        }
        _state.value = ModelState.Downloading(0f)
        modelFile.parentFile?.mkdirs()
        val tmpFile = File(modelFile.parentFile, "$MODEL_FILE_NAME.download")

        runCatching {
            val req = Request.Builder().url(MODEL_DOWNLOAD_URL).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Failed to download voice model (HTTP ${resp.code}).")
                }
                val body = resp.body ?: throw IOException("Empty response while downloading voice model.")
                val totalBytes = body.contentLength()
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                _state.value = ModelState.Downloading(
                                    (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f)
                                )
                            }
                        }
                    }
                }

                val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
                if (!sha256.equals(EXPECTED_SHA256, ignoreCase = true)) {
                    tmpFile.delete()
                    throw IOException("Downloaded voice model checksum mismatch.")
                }
            }

            if (modelFile.exists()) modelFile.delete()
            if (!tmpFile.renameTo(modelFile)) {
                tmpFile.copyTo(modelFile, overwrite = true)
                tmpFile.delete()
            }
            _state.value = ModelState.Ready(modelFile.length())
            modelFile
        }.onFailure { err ->
            tmpFile.delete()
            _state.value = ModelState.Error(err.message ?: "Model download failed.")
        }
    }

    fun deleteModel() {
        runCatching { modelFile.delete() }
        _state.value = currentDiskState()
    }

    private fun currentDiskState(): ModelState {
        return if (modelFile.exists() && modelFile.length() > 1_000_000L) {
            ModelState.Ready(modelFile.length())
        } else {
            ModelState.NotDownloaded
        }
    }

    companion object {
        const val MODEL_FILE_NAME = "speaker_campplus.onnx"
        const val MODEL_SIZE_LABEL = "~28 MB"
        const val MODEL_DOWNLOAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
        const val EXPECTED_SHA256 =
            "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b"
    }
}
