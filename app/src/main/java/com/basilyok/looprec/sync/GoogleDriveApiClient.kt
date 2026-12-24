package com.basilyok.looprec.sync

import com.basilyok.looprec.transcription.TranscriptionHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

data class DriveFileEntry(
    val id: String,
    val name: String,
    val mimeType: String,
    val modifiedTime: String? = null,
    val sizeBytes: Long = 0L,
    val clipIdProperty: String? = null
)

/**
 * Lightweight Google Drive REST API v3 client using the non-sensitive `drive.file` scope.
 * Automatically retries once after forcing a token refresh on HTTP 401.
 */
class GoogleDriveApiClient(
    private val authManager: GoogleDriveAuthManager,
    private val httpClient: OkHttpClient = TranscriptionHttp.sharedClient,
    private val apiBaseUrl: String = DEFAULT_API_BASE,
    private val uploadBaseUrl: String = DEFAULT_UPLOAD_BASE
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun ensureRootFolder(folderName: String = ROOT_FOLDER_NAME): String {
        val query = "name = '${escapeQuery(folderName)}' and mimeType = '$FOLDER_MIME' and trashed = false"
        val existing = listFiles(query).firstOrNull()
        if (existing != null) return existing.id

        val payload = buildJsonObject {
            put("name", folderName)
            put("mimeType", FOLDER_MIME)
            putJsonObject("appProperties") {
                put("looprecRoot", "true")
            }
        }
        val body = executeWithAuth { token ->
            Request.Builder()
                .url("$apiBaseUrl/files?fields=id,name")
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
        }
        return json.parseToJsonElement(body).jsonObject["id"]?.jsonPrimitive?.content
            ?: throw IOException("Google Drive failed to create $folderName folder.")
    }

    suspend fun listClipFolders(rootFolderId: String): List<DriveFileEntry> {
        val query = "'$rootFolderId' in parents and mimeType = '$FOLDER_MIME' and trashed = false"
        return listFiles(query)
    }

    suspend fun listFilesInFolder(folderId: String): List<DriveFileEntry> {
        val query = "'$folderId' in parents and trashed = false"
        return listFiles(query)
    }

    suspend fun findOrCreateClipFolder(
        rootFolderId: String,
        clipId: String,
        preferredFolderName: String,
        knownFolderId: String? = null
    ): DriveFileEntry {
        // 1. Check cached ID first
        if (!knownFolderId.isNullOrBlank()) {
            val found = runCatching { getFileMetadata(knownFolderId) }.getOrNull()
            if (found != null) {
                if (found.name != preferredFolderName) {
                    renameFile(found.id, preferredFolderName)
                }
                return found.copy(name = preferredFolderName)
            }
        }

        // 2. Match via appProperties (works cleanly even across renames & devices)
        val propQuery = "'$rootFolderId' in parents and mimeType = '$FOLDER_MIME' and trashed = false " +
            "and appProperties has { key='looprecClipId' and value='${escapeQuery(clipId)}' }"
        val byProp = listFiles(propQuery).firstOrNull()
        if (byProp != null) {
            if (byProp.name != preferredFolderName) {
                renameFile(byProp.id, preferredFolderName)
            }
            return byProp.copy(name = preferredFolderName)
        }

        // 3. Fallback match by name suffix `__<clipId>`
        val suffix = "__$clipId"
        val bySuffix = listClipFolders(rootFolderId).firstOrNull { it.name.endsWith(suffix) }
        if (bySuffix != null) {
            if (bySuffix.name != preferredFolderName) {
                renameFile(bySuffix.id, preferredFolderName)
            }
            return bySuffix.copy(name = preferredFolderName)
        }

        // 4. Create new folder
        val payload = buildJsonObject {
            put("name", preferredFolderName)
            put("mimeType", FOLDER_MIME)
            put("parents", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(rootFolderId)) })
            putJsonObject("appProperties") {
                put("looprecClipId", clipId)
            }
        }
        val body = executeWithAuth { token ->
            Request.Builder()
                .url("$apiBaseUrl/files?fields=id,name,mimeType")
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
        }
        val obj = json.parseToJsonElement(body).jsonObject
        val id = obj["id"]?.jsonPrimitive?.content
            ?: throw IOException("Google Drive did not return clip folder ID.")
        return DriveFileEntry(id = id, name = preferredFolderName, mimeType = FOLDER_MIME, clipIdProperty = clipId)
    }

    suspend fun uploadSmallFile(
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        content: ByteArray,
        existingFileId: String? = null
    ): DriveFileEntry {
        val targetId = existingFileId?.takeIf { it.isNotBlank() }
            ?: listFiles("'$parentFolderId' in parents and name = '${escapeQuery(fileName)}' and trashed = false")
                .firstOrNull()?.id

        val boundary = "looprec_boundary_${System.nanoTime()}"
        val metadata = buildJsonObject {
            put("name", fileName)
            if (targetId == null) {
                put("parents", buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive(parentFolderId))
                })
            }
        }.toString()

        val multipartBytes = buildMultipartBytes(boundary, metadata, mimeType, content)
        val url = if (targetId == null) {
            "$uploadBaseUrl/files?uploadType=multipart&fields=id,name,mimeType,size"
        } else {
            "$uploadBaseUrl/files/$targetId?uploadType=multipart&fields=id,name,mimeType,size"
        }

        val body = executeWithAuth { token ->
            val builder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
            val reqBody = multipartBytes.toRequestBody("multipart/related; boundary=$boundary".toMediaType())
            if (targetId == null) builder.post(reqBody) else builder.patch(reqBody)
            builder.build()
        }
        val obj = json.parseToJsonElement(body).jsonObject
        return DriveFileEntry(
            id = obj["id"]?.jsonPrimitive?.content ?: throw IOException("Upload missing file id."),
            name = obj["name"]?.jsonPrimitive?.content ?: fileName,
            mimeType = obj["mimeType"]?.jsonPrimitive?.content ?: mimeType,
            sizeBytes = obj["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: content.size.toLong()
        )
    }

    /**
     * Streams a potentially large M4A audio file to Google Drive via resumable upload in 2 MB chunks.
     */
    suspend fun uploadAudioResumable(
        parentFolderId: String,
        fileName: String,
        audioFile: File,
        existingFileId: String? = null
    ): DriveFileEntry = withContext(Dispatchers.IO) {
        val totalSize = audioFile.length()
        require(totalSize > 0L) { "Audio file is empty: ${audioFile.name}" }

        val targetId = existingFileId?.takeIf { it.isNotBlank() }
            ?: listFiles("'$parentFolderId' in parents and name = '${escapeQuery(fileName)}' and trashed = false")
                .firstOrNull()?.id

        val initPayload = buildJsonObject {
            put("name", fileName)
            if (targetId == null) {
                put("parents", buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive(parentFolderId))
                })
            }
        }.toString()

        val initUrl = if (targetId == null) {
            "$uploadBaseUrl/files?uploadType=resumable&fields=id,name,mimeType,size"
        } else {
            "$uploadBaseUrl/files/$targetId?uploadType=resumable&fields=id,name,mimeType,size"
        }

        val sessionUrl = executeForHeaderWithAuth("Location") { token ->
            val builder = Request.Builder()
                .url(initUrl)
                .header("Authorization", "Bearer $token")
                .header("X-Upload-Content-Type", "audio/mp4")
                .header("X-Upload-Content-Length", totalSize.toString())
            val reqBody = initPayload.toRequestBody("application/json; charset=UTF-8".toMediaType())
            if (targetId == null) builder.post(reqBody) else builder.patch(reqBody)
            builder.build()
        }

        val chunkSize = 2 * 1024 * 1024 // 2 MB (multiple of 256 KB required by Drive)
        val buffer = ByteArray(chunkSize)
        var uploaded = 0L
        var finalJson = ""

        FileInputStream(audioFile).use { input ->
            while (uploaded < totalSize) {
                val toRead = minOf(chunkSize.toLong(), totalSize - uploaded).toInt()
                var offset = 0
                while (offset < toRead) {
                    val read = input.read(buffer, offset, toRead - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset <= 0) break
                val endByte = uploaded + offset - 1L
                val req = Request.Builder()
                    .url(sessionUrl)
                    .header("Content-Range", "bytes $uploaded-$endByte/$totalSize")
                    .put(buffer.toRequestBody("audio/mp4".toMediaType(), 0, offset))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    val code = resp.code
                    val respText = resp.body?.string().orEmpty()
                    when (code) {
                        308 -> uploaded += offset
                        in 200..299 -> {
                            uploaded += offset
                            finalJson = respText
                        }
                        else -> throw IOException("Drive resumable upload failed (HTTP $code): ${respText.take(200)}")
                    }
                }
            }
        }

        val obj = json.parseToJsonElement(finalJson).jsonObject
        DriveFileEntry(
            id = obj["id"]?.jsonPrimitive?.content ?: throw IOException("Drive upload missing id."),
            name = obj["name"]?.jsonPrimitive?.content ?: fileName,
            mimeType = obj["mimeType"]?.jsonPrimitive?.content ?: "audio/mp4",
            sizeBytes = obj["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: totalSize
        )
    }

    suspend fun downloadBytes(fileId: String): ByteArray = withContext(Dispatchers.IO) {
        for (attempt in 0..1) {
            val token = authManager.getAccessTokenSilently(forceRefresh = attempt > 0)
            val req = Request.Builder()
                .url("$apiBaseUrl/files/$fileId?alt=media")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 401 && attempt == 0) {
                    // Retry once with refreshed token
                } else {
                    if (!resp.isSuccessful) {
                        throw IOException("Drive download failed (HTTP ${resp.code}): ${resp.message}")
                    }
                    return@withContext resp.body?.bytes() ?: ByteArray(0)
                }
            }
        }
        throw IOException("Drive download failed after token refresh.")
    }

    suspend fun downloadToFile(fileId: String, destination: File) = withContext(Dispatchers.IO) {
        destination.parentFile?.mkdirs()
        val tmp = File(destination.parentFile, "${destination.name}.part")
        var attempt = 0
        while (true) {
            val token = authManager.getAccessTokenSilently(forceRefresh = attempt > 0)
            val req = Request.Builder()
                .url("$apiBaseUrl/files/$fileId?alt=media")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 401 && attempt == 0) {
                    attempt++
                } else {
                    if (!resp.isSuccessful) {
                        tmp.delete()
                        throw IOException("Drive audio download failed (HTTP ${resp.code}): ${resp.message}")
                    }
                    val stream = resp.body?.byteStream()
                        ?: throw IOException("Empty Drive audio stream.")
                    stream.use { input ->
                        FileOutputStream(tmp).use { output ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                        }
                    }
                    if (destination.exists()) destination.delete()
                    if (!tmp.renameTo(destination)) {
                        tmp.copyTo(destination, overwrite = true)
                        tmp.delete()
                    }
                    return@withContext
                }
            }
        }
    }

    suspend fun trashFile(fileId: String) {
        val payload = """{"trashed":true}"""
        executeWithAuth { token ->
            Request.Builder()
                .url("$apiBaseUrl/files/$fileId")
                .header("Authorization", "Bearer $token")
                .patch(payload.toRequestBody("application/json".toMediaType()))
                .build()
        }
    }

    private suspend fun renameFile(fileId: String, newName: String) {
        val payload = buildJsonObject { put("name", newName) }.toString()
        runCatching {
            executeWithAuth { token ->
                Request.Builder()
                    .url("$apiBaseUrl/files/$fileId")
                    .header("Authorization", "Bearer $token")
                    .patch(payload.toRequestBody("application/json".toMediaType()))
                    .build()
            }
        }
    }

    private suspend fun getFileMetadata(fileId: String): DriveFileEntry {
        val body = executeWithAuth { token ->
            Request.Builder()
                .url("$apiBaseUrl/files/$fileId?fields=id,name,mimeType,trashed,appProperties")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
        }
        val obj = json.parseToJsonElement(body).jsonObject
        val trashed = obj["trashed"]?.jsonPrimitive?.content?.toBoolean() ?: false
        if (trashed) throw IOException("Drive file is trashed.")
        return DriveFileEntry(
            id = obj["id"]?.jsonPrimitive?.content ?: throw IOException("Missing id"),
            name = obj["name"]?.jsonPrimitive?.content.orEmpty(),
            mimeType = obj["mimeType"]?.jsonPrimitive?.content.orEmpty(),
            clipIdProperty = obj["appProperties"]?.jsonObject?.get("looprecClipId")?.jsonPrimitive?.content
        )
    }

    private suspend fun listFiles(query: String): List<DriveFileEntry> {
        val results = mutableListOf<DriveFileEntry>()
        var pageToken: String? = null
        do {
            val urlBuilder = "$apiBaseUrl/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("pageSize", "100")
                .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType,modifiedTime,size,appProperties)")
            if (!pageToken.isNullOrBlank()) {
                urlBuilder.addQueryParameter("pageToken", pageToken)
            }
            val builtUrl = urlBuilder.build()
            val body = executeWithAuth { token ->
                Request.Builder()
                    .url(builtUrl)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
            }
            val root = json.parseToJsonElement(body).jsonObject
            root["files"]?.jsonArray?.forEach { elem ->
                val obj = elem.jsonObject
                val id = obj["id"]?.jsonPrimitive?.content ?: return@forEach
                results.add(
                    DriveFileEntry(
                        id = id,
                        name = obj["name"]?.jsonPrimitive?.content.orEmpty(),
                        mimeType = obj["mimeType"]?.jsonPrimitive?.content.orEmpty(),
                        modifiedTime = obj["modifiedTime"]?.jsonPrimitive?.content,
                        sizeBytes = obj["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
                        clipIdProperty = obj["appProperties"]?.jsonObject
                            ?.get("looprecClipId")?.jsonPrimitive?.content
                    )
                )
            }
            pageToken = root["nextPageToken"]?.jsonPrimitive?.content
        } while (!pageToken.isNullOrBlank())
        return results
    }

    private suspend fun executeWithAuth(requestFactory: (String) -> Request): String =
        withContext(Dispatchers.IO) {
            for (attempt in 0..1) {
                val token = authManager.getAccessTokenSilently(forceRefresh = attempt > 0)
                val req = requestFactory(token)
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.code == 401 && attempt == 0) {
                        // Retry once with refreshed token
                    } else {
                        return@withContext TranscriptionHttp.requireSuccessfulBody(resp, "Google Drive")
                    }
                }
            }
            throw IOException("Google Drive request failed after token refresh.")
        }

    private suspend fun executeForHeaderWithAuth(
        headerName: String,
        requestFactory: (String) -> Request
    ): String = withContext(Dispatchers.IO) {
        for (attempt in 0..1) {
            val token = authManager.getAccessTokenSilently(forceRefresh = attempt > 0)
            val req = requestFactory(token)
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 401 && attempt == 0) {
                    // Retry once with refreshed token
                } else {
                    if (!resp.isSuccessful) {
                        val snippet = resp.body?.string().orEmpty().take(220)
                        throw IOException("Google Drive error (HTTP ${resp.code}): $snippet")
                    }
                    return@withContext resp.header(headerName)
                        ?: throw IOException("Google Drive response missing $headerName header.")
                }
            }
        }
        throw IOException("Google Drive request failed after token refresh.")
    }

    private fun buildMultipartBytes(
        boundary: String,
        metadataJson: String,
        contentMime: String,
        content: ByteArray
    ): ByteArray {
        val header = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadataJson).append("\r\n")
            append("--").append(boundary).append("\r\n")
            append("Content-Type: ").append(contentMime).append("\r\n\r\n")
        }.encodeToByteArray()
        val footer = "\r\n--$boundary--\r\n".encodeToByteArray()
        return ByteArray(header.size + content.size + footer.size).apply {
            System.arraycopy(header, 0, this, 0, header.size)
            System.arraycopy(content, 0, this, header.size, content.size)
            System.arraycopy(footer, 0, this, header.size + content.size, footer.size)
        }
    }

    private fun escapeQuery(raw: String): String =
        raw.replace("\\", "\\\\").replace("'", "\\'")

    companion object {
        const val ROOT_FOLDER_NAME = "LoopRec"
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        const val DEFAULT_API_BASE = "https://www.googleapis.com/drive/v3"
        const val DEFAULT_UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"
    }
}
