package com.basilyok.looprec.data

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.content.FileProvider
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.util.FormattingUtils
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.UUID

class SavedClipsRepository(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    private val clipsDir: File = File(context.filesDir, "saved_loops").apply { mkdirs() }
    private val _clipsFlow = MutableStateFlow<List<SavedClip>>(emptyList())
    val clipsFlow: StateFlow<List<SavedClip>> = _clipsFlow.asStateFlow()

    suspend fun refresh() = withContext(ioDispatcher) {
        clipsDir.mkdirs()
        val m4aFiles = clipsDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("m4a", ignoreCase = true) }
            .orEmpty()

        val loaded = m4aFiles.mapNotNull { audioFile ->
            loadClipForFile(audioFile)
        }.sortedByDescending { it.createdAtEpochMs }

        _clipsFlow.value = loaded
    }

    fun allocateNewExportTarget(nowEpochMs: Long = System.currentTimeMillis()): Pair<String, File> {
        clipsDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowEpochMs))
        val shortUid = UUID.randomUUID().toString().take(6)
        val id = "loop_${stamp}_$shortUid"
        val file = File(clipsDir, "$id.m4a")
        return id to file
    }

    suspend fun registerSavedClip(
        id: String,
        audioFile: File,
        createdAtEpochMs: Long,
        durationMs: Long,
        sizeBytes: Long,
        sampleRateHz: Int,
        channelCount: Int,
        bitRateBps: Int,
        customTitle: String? = null
    ): SavedClip = withContext(ioDispatcher) {
        val displayName = customTitle?.takeIf { it.isNotBlank() }
            ?: FormattingUtils.buildDefaultClipTitle(createdAtEpochMs, durationMs)

        val clip = SavedClip(
            id = id,
            file = audioFile,
            displayName = displayName,
            createdAtEpochMs = createdAtEpochMs,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            sampleRateHz = sampleRateHz,
            channelCount = channelCount,
            bitRateBps = bitRateBps
        )
        writeSidecarMetadata(clip)
        refresh()
        clip
    }

    suspend fun renameClip(id: String, newDisplayName: String) = withContext(ioDispatcher) {
        val trimmed = newDisplayName.trim()
        if (trimmed.isEmpty()) return@withContext
        val existing = _clipsFlow.value.firstOrNull { it.id == id } ?: return@withContext
        val updated = existing.copy(displayName = trimmed)
        writeSidecarMetadata(updated)
        refresh()
    }

    suspend fun deleteClip(id: String) = withContext(ioDispatcher) {
        val existing = _clipsFlow.value.firstOrNull { it.id == id }
        val audioFile = existing?.file ?: File(clipsDir, "$id.m4a")
        val metaFile = metadataFileFor(audioFile)
        audioFile.delete()
        metaFile.delete()
        refresh()
    }

    suspend fun exportClipToUri(clip: SavedClip, destinationUri: Uri): Result<Unit> =
        withContext(ioDispatcher) {
            runCatching {
                val outStream = context.contentResolver.openOutputStream(destinationUri)
                    ?: throw IllegalStateException("Unable to open destination file.")
                outStream.use { output ->
                    FileInputStream(clip.file).use { input ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                Unit
            }
        }

    fun createShareIntent(clip: SavedClip): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            clip.file
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, clip.displayName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(shareIntent, clip.displayName)
    }

    private fun metadataFileFor(audioFile: File): File {
        return File(audioFile.parentFile, "${audioFile.nameWithoutExtension}.meta.properties")
    }

    private fun writeSidecarMetadata(clip: SavedClip) {
        val props = Properties().apply {
            setProperty("id", clip.id)
            setProperty("displayName", clip.displayName)
            setProperty("createdAtEpochMs", clip.createdAtEpochMs.toString())
            setProperty("durationMs", clip.durationMs.toString())
            setProperty("sampleRateHz", clip.sampleRateHz.toString())
            setProperty("channelCount", clip.channelCount.toString())
            setProperty("bitRateBps", clip.bitRateBps.toString())
        }
        FileOutputStream(metadataFileFor(clip.file)).use { out ->
            props.store(out, "LoopRec Saved Clip Metadata")
        }
    }

    private fun loadClipForFile(audioFile: File): SavedClip? {
        if (!audioFile.exists() || audioFile.length() <= 0L) return null
        val id = audioFile.nameWithoutExtension
        val metaFile = metadataFileFor(audioFile)
        if (metaFile.exists()) {
            val props = Properties()
            runCatching {
                FileInputStream(metaFile).use { props.load(it) }
            }
            val createdAt = props.getProperty("createdAtEpochMs")?.toLongOrNull()
                ?: audioFile.lastModified()
            val durationMs = props.getProperty("durationMs")?.toLongOrNull() ?: 0L
            val displayName = props.getProperty("displayName")
                ?.takeIf { it.isNotBlank() }
                ?: FormattingUtils.buildDefaultClipTitle(createdAt, durationMs)
            return SavedClip(
                id = id,
                file = audioFile,
                displayName = displayName,
                createdAtEpochMs = createdAt,
                durationMs = durationMs,
                sizeBytes = audioFile.length(),
                sampleRateHz = props.getProperty("sampleRateHz")?.toIntOrNull() ?: 24_000,
                channelCount = props.getProperty("channelCount")?.toIntOrNull() ?: 1,
                bitRateBps = props.getProperty("bitRateBps")?.toIntOrNull() ?: 64_000
            )
        }

        // Fallback metadata probe if sidecar file is missing
        var probedDurationMs = 0L
        var probedBitrate = 64_000
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(audioFile.absolutePath)
            probedDurationMs = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
            probedBitrate = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_BITRATE
            )?.toIntOrNull() ?: 64_000
        } catch (_: Throwable) {
            // Ignore malformed probe
        } finally {
            runCatching { retriever.release() }
        }

        val createdAt = audioFile.lastModified()
        return SavedClip(
            id = id,
            file = audioFile,
            displayName = FormattingUtils.buildDefaultClipTitle(createdAt, probedDurationMs),
            createdAtEpochMs = createdAt,
            durationMs = probedDurationMs,
            sizeBytes = audioFile.length(),
            sampleRateHz = 24_000,
            channelCount = 1,
            bitRateBps = probedBitrate
        )
    }
}
