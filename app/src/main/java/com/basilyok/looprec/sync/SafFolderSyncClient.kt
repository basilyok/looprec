package com.basilyok.looprec.sync

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * Storage Access Framework (SAF) two-way folder sync client using the exact same
 * `LoopRec/<slug>__<clipId>/` folder layout as Google Drive (`audio.m4a`, `transcript.md`,
 * `clip.looprec.json`) plus `LoopRec/known_speakers.json`.
 */
class SafFolderSyncClient(private val context: Context) {

    data class SafClipFolder(
        val folder: DocumentFile,
        val folderName: String,
        val jsonFile: DocumentFile?,
        val audioFile: DocumentFile?
    )

    suspend fun ensureRootFolder(treeUriString: String): DocumentFile = withContext(Dispatchers.IO) {
        val treeUri = Uri.parse(treeUriString)
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Selected backup folder is no longer accessible.")
        if (!tree.exists() || !tree.canWrite()) {
            throw IOException("Backup folder permission expired. Please pick the folder again.")
        }
        tree.findFile(ROOT_FOLDER_NAME)?.takeIf { it.isDirectory }
            ?: tree.createDirectory(ROOT_FOLDER_NAME)
            ?: throw IOException("Could not create LoopRec folder inside selected backup directory.")
    }

    suspend fun listClipFolders(treeUriString: String): List<SafClipFolder> = withContext(Dispatchers.IO) {
        val root = ensureRootFolder(treeUriString)
        root.listFiles().mapNotNull { entry ->
            if (!entry.isDirectory) return@mapNotNull null
            val name = entry.name ?: return@mapNotNull null
            val files = entry.listFiles()
            SafClipFolder(
                folder = entry,
                folderName = name,
                jsonFile = files.firstOrNull { it.isFile && it.name == CLIP_JSON_NAME },
                audioFile = files.firstOrNull { it.isFile && it.name == AUDIO_FILE_NAME }
            )
        }
    }

    suspend fun findOrCreateClipFolder(
        treeUriString: String,
        clipId: String,
        preferredFolderName: String,
        knownFolderName: String? = null
    ): DocumentFile = withContext(Dispatchers.IO) {
        val root = ensureRootFolder(treeUriString)
        val suffix = "__$clipId"
        val existing = root.listFiles().firstOrNull { f ->
            f.isDirectory && (
                (knownFolderName != null && f.name == knownFolderName) ||
                    f.name?.endsWith(suffix) == true
                )
        }
        if (existing != null) {
            if (existing.name != preferredFolderName) {
                runCatching { existing.renameTo(preferredFolderName) }
            }
            return@withContext existing
        }
        root.createDirectory(preferredFolderName)
            ?: throw IOException("Could not create clip folder $preferredFolderName in backup folder.")
    }

    suspend fun writeSmallFile(
        parentFolder: DocumentFile,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ) = withContext(Dispatchers.IO) {
        val target = parentFolder.findFile(fileName)?.takeIf { it.isFile }
            ?: parentFolder.createFile(mimeType, fileName)
            ?: throw IOException("Could not create $fileName in backup folder.")
        val out = context.contentResolver.openOutputStream(target.uri, "wt")
            ?: throw IOException("Could not open $fileName for writing.")
        out.use { it.write(bytes) }
    }

    suspend fun writeAudioFile(
        parentFolder: DocumentFile,
        audioFile: File
    ) = withContext(Dispatchers.IO) {
        val target = parentFolder.findFile(AUDIO_FILE_NAME)?.takeIf { it.isFile }
            ?: parentFolder.createFile("audio/mp4", AUDIO_FILE_NAME)
            ?: throw IOException("Could not create $AUDIO_FILE_NAME in backup folder.")
        val out = context.contentResolver.openOutputStream(target.uri, "wt")
            ?: throw IOException("Could not open $AUDIO_FILE_NAME for writing.")
        out.use { output ->
            FileInputStream(audioFile).use { input ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }
    }

    suspend fun readSmallFileOrNull(parentFolder: DocumentFile, fileName: String): ByteArray? =
        withContext(Dispatchers.IO) {
            val file = parentFolder.findFile(fileName)?.takeIf { it.isFile } ?: return@withContext null
            readDocumentBytes(file)
        }

    suspend fun readDocumentBytes(doc: DocumentFile): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() }
        }.getOrNull()
    }

    suspend fun copyAudioToLocal(
        treeUriString: String,
        clipId: String,
        knownFolderName: String?,
        destination: File
    ) = withContext(Dispatchers.IO) {
        val root = ensureRootFolder(treeUriString)
        val suffix = "__$clipId"
        val folder = root.listFiles().firstOrNull { f ->
            f.isDirectory && (
                (knownFolderName != null && f.name == knownFolderName) ||
                    f.name?.endsWith(suffix) == true
                )
        } ?: throw IOException("Clip folder not found in backup directory.")
        val audioDoc = folder.findFile(AUDIO_FILE_NAME)?.takeIf { it.isFile }
            ?: throw IOException("audio.m4a missing from backup directory.")

        destination.parentFile?.mkdirs()
        val tmp = File(destination.parentFile, "${destination.name}.part")
        val input = context.contentResolver.openInputStream(audioDoc.uri)
            ?: throw IOException("Could not open backed-up audio file.")
        input.use { stream ->
            FileOutputStream(tmp).use { output ->
                stream.copyTo(output, bufferSize = 64 * 1024)
            }
        }
        if (destination.exists()) destination.delete()
        if (!tmp.renameTo(destination)) {
            tmp.copyTo(destination, overwrite = true)
            tmp.delete()
        }
    }

    suspend fun deleteClipFolder(
        treeUriString: String,
        clipId: String,
        knownFolderName: String?
    ) = withContext(Dispatchers.IO) {
        val root = ensureRootFolder(treeUriString)
        val suffix = "__$clipId"
        val matches = root.listFiles().filter { f ->
            f.isDirectory && (
                (knownFolderName != null && f.name == knownFolderName) ||
                    f.name?.endsWith(suffix) == true
                )
        }
        matches.forEach { runCatching { it.delete() } }
    }

    companion object {
        const val ROOT_FOLDER_NAME = "LoopRec"
        const val AUDIO_FILE_NAME = "audio.m4a"
        const val CLIP_JSON_NAME = "clip.looprec.json"
        const val TRANSCRIPT_MD_NAME = "transcript.md"
        const val KNOWN_SPEAKERS_NAME = "known_speakers.json"
    }
}
