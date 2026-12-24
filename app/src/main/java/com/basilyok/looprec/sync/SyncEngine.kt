package com.basilyok.looprec.sync

import com.basilyok.looprec.data.KnownSpeakersRepository
import com.basilyok.looprec.data.LoopSettingsRepository
import com.basilyok.looprec.data.SavedClipsRepository
import com.basilyok.looprec.model.ClipSyncBundle
import com.basilyok.looprec.model.KnownSpeakersStore
import com.basilyok.looprec.model.SyncState
import com.basilyok.looprec.util.TranscriptFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class SyncUiStatus(
    val isSyncing: Boolean = false,
    val lastSyncedAtEpochMs: Long? = null,
    val authExpired: Boolean = false,
    val lastError: String? = null
)

/**
 * Coordinates two-way event-driven sync across Google Drive and/or a Local/SAF folder
 * simultaneously using identical `LoopRec/<slug>__<clipId>/` folder structure and LWW merging.
 */
class SyncEngine(
    private val settingsRepository: LoopSettingsRepository,
    private val clipsRepository: SavedClipsRepository,
    private val knownSpeakersRepository: KnownSpeakersRepository,
    private val driveClient: GoogleDriveApiClient,
    private val safClient: SafFolderSyncClient
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
    private val _status = MutableStateFlow(SyncUiStatus())
    val status: StateFlow<SyncUiStatus> = _status.asStateFlow()

    suspend fun pushClip(clipId: String): Result<Unit> = mutex.withLock {
        val settings = settingsRepository.settingsFlow.first()
        val driveEnabled = settings.googleDriveSyncEnabled
        val safEnabled = settings.safSyncEnabled && settings.safTreeUri.isNotBlank()
        if (!driveEnabled && !safEnabled) return@withLock Result.success(Unit)

        _status.value = _status.value.copy(isSyncing = true, lastError = null)
        try {
            val errors = mutableListOf<String>()
            var authExpired = false

            if (driveEnabled) {
                runCatching { pushClipToDrive(clipId) }.onFailure { err ->
                    if (err is DriveAuthRequiredException) authExpired = true
                    errors.add("Drive: ${err.message ?: "sync failed"}")
                }
            }
            if (safEnabled) {
                runCatching { pushClipToSaf(settings.safTreeUri, clipId) }.onFailure { err ->
                    errors.add("Folder: ${err.message ?: "sync failed"}")
                }
            }

            if (errors.isEmpty()) {
                val now = System.currentTimeMillis()
                _status.value = SyncUiStatus(isSyncing = false, lastSyncedAtEpochMs = now)
                Result.success(Unit)
            } else {
                val msg = errors.joinToString(" · ")
                _status.value = _status.value.copy(
                    isSyncing = false,
                    authExpired = authExpired,
                    lastError = msg
                )
                clipsRepository.updateSyncMetadata(clipId) {
                    it.copy(syncState = SyncState.ERROR.name, syncError = msg)
                }
                Result.failure(Exception(msg))
            }
        } catch (t: Throwable) {
            _status.value = _status.value.copy(isSyncing = false, lastError = t.message)
            Result.failure(t)
        }
    }

    suspend fun pushKnownSpeakers(): Result<Unit> = mutex.withLock {
        val settings = settingsRepository.settingsFlow.first()
        val driveEnabled = settings.googleDriveSyncEnabled
        val safEnabled = settings.safSyncEnabled && settings.safTreeUri.isNotBlank()
        if (!driveEnabled && !safEnabled) return@withLock Result.success(Unit)

        val payload = json.encodeToString(knownSpeakersRepository.getRawStore()).encodeToByteArray()
        val errors = mutableListOf<String>()
        var authExpired = false
        if (driveEnabled) {
            runCatching {
                val rootId = driveClient.ensureRootFolder()
                driveClient.uploadSmallFile(
                    parentFolderId = rootId,
                    fileName = SafFolderSyncClient.KNOWN_SPEAKERS_NAME,
                    mimeType = "application/json",
                    content = payload
                )
            }.onFailure { err ->
                if (err is DriveAuthRequiredException) authExpired = true
                errors.add("Drive speakers: ${err.message}")
            }
        }
        if (safEnabled) {
            runCatching {
                val root = safClient.ensureRootFolder(settings.safTreeUri)
                safClient.writeSmallFile(
                    parentFolder = root,
                    fileName = SafFolderSyncClient.KNOWN_SPEAKERS_NAME,
                    mimeType = "application/json",
                    bytes = payload
                )
            }.onFailure { err ->
                errors.add("Folder speakers: ${err.message}")
            }
        }
        if (errors.isEmpty()) {
            Result.success(Unit)
        } else {
            val msg = errors.joinToString(" · ")
            _status.value = _status.value.copy(authExpired = authExpired, lastError = msg)
            Result.failure(Exception(msg))
        }
    }

    suspend fun syncAll(): Result<Unit> = mutex.withLock {
        val settings = settingsRepository.settingsFlow.first()
        val driveEnabled = settings.googleDriveSyncEnabled
        val safEnabled = settings.safSyncEnabled && settings.safTreeUri.isNotBlank()
        if (!driveEnabled && !safEnabled) return@withLock Result.success(Unit)

        _status.value = _status.value.copy(isSyncing = true, lastError = null)
        val errors = mutableListOf<String>()
        var authExpired = false

        // 1. Pull metadata & transcripts from enabled backends
        if (driveEnabled) {
            runCatching { pullAllFromDrive() }.onFailure { err ->
                if (err is DriveAuthRequiredException) authExpired = true
                errors.add("Drive pull: ${err.message ?: "failed"}")
            }
        }
        if (safEnabled) {
            runCatching { pullAllFromSaf(settings.safTreeUri) }.onFailure { err ->
                errors.add("Folder pull: ${err.message ?: "failed"}")
            }
        }

        // 2. Push any local clips that haven't synced yet or have pending tombstones
        val allBundles = clipsRepository.getAllBundlesIncludingTombstones()
        for (bundle in allBundles) {
            val syncMeta = clipsRepository.getSyncMetadata(bundle.id)
            val needsDrivePush = driveEnabled && !authExpired && (
                (bundle.deletedAtEpochMs != null && !syncMeta.driveFolderId.isNullOrBlank()) ||
                    (bundle.deletedAtEpochMs == null && (
                        syncMeta.driveJsonFileId.isNullOrBlank() ||
                            (syncMeta.lastSyncedAtEpochMs ?: 0L) < bundle.updatedAtEpochMs ||
                            (clipsRepository.audioFileForId(bundle.id).exists() &&
                                syncMeta.driveUploadedAudioSha256 != bundle.audioSha256)
                        ))
                )
            val needsSafPush = safEnabled && (
                (bundle.deletedAtEpochMs != null && !syncMeta.safFolderName.isNullOrBlank()) ||
                    (bundle.deletedAtEpochMs == null && (
                        syncMeta.safFolderName.isNullOrBlank() ||
                            (syncMeta.lastSyncedAtEpochMs ?: 0L) < bundle.updatedAtEpochMs ||
                            (clipsRepository.audioFileForId(bundle.id).exists() &&
                                syncMeta.safUploadedAudioSha256 != bundle.audioSha256)
                        ))
                )
            if (needsDrivePush) {
                runCatching { pushClipToDrive(bundle.id) }.onFailure { err ->
                    if (err is DriveAuthRequiredException) authExpired = true
                    errors.add("Drive push: ${err.message ?: "failed"}")
                }
            }
            if (needsSafPush) {
                runCatching { pushClipToSaf(settings.safTreeUri, bundle.id) }.onFailure { err ->
                    errors.add("Folder push: ${err.message ?: "failed"}")
                }
            }
        }

        // 3. Push merged known speakers if enabled
        val speakersBytes = json.encodeToString(knownSpeakersRepository.getRawStore()).encodeToByteArray()
        if (driveEnabled && !authExpired) {
            runCatching {
                val rootId = driveClient.ensureRootFolder()
                driveClient.uploadSmallFile(
                    parentFolderId = rootId,
                    fileName = SafFolderSyncClient.KNOWN_SPEAKERS_NAME,
                    mimeType = "application/json",
                    content = speakersBytes
                )
            }.onFailure { err ->
                if (err is DriveAuthRequiredException) authExpired = true
                errors.add("Drive speakers: ${err.message}")
            }
        }
        if (safEnabled) {
            runCatching {
                val root = safClient.ensureRootFolder(settings.safTreeUri)
                safClient.writeSmallFile(
                    parentFolder = root,
                    fileName = SafFolderSyncClient.KNOWN_SPEAKERS_NAME,
                    mimeType = "application/json",
                    bytes = speakersBytes
                )
            }.onFailure { err ->
                errors.add("Folder speakers: ${err.message}")
            }
        }

        return@withLock if (errors.isEmpty()) {
            val now = System.currentTimeMillis()
            _status.value = SyncUiStatus(isSyncing = false, lastSyncedAtEpochMs = now, authExpired = false)
            Result.success(Unit)
        } else {
            val msg = errors.distinct().take(2).joinToString(" · ")
            _status.value = _status.value.copy(isSyncing = false, authExpired = authExpired, lastError = msg)
            Result.failure(Exception(msg))
        }
    }

    suspend fun downloadRemoteAudio(clipId: String): Result<Unit> = withContextDownloadLock(clipId)

    private suspend fun withContextDownloadLock(clipId: String): Result<Unit> {
        val settings = settingsRepository.settingsFlow.first()
        val syncMeta = clipsRepository.getSyncMetadata(clipId)
        val destFile = clipsRepository.audioFileForId(clipId)

        if (!syncMeta.driveAudioFileId.isNullOrBlank() && settings.googleDriveSyncEnabled) {
            val driveRes = runCatching {
                driveClient.downloadToFile(syncMeta.driveAudioFileId, destFile)
            }
            if (driveRes.isSuccess) {
                clipsRepository.updateSyncMetadata(clipId) {
                    it.copy(syncState = SyncState.SYNCED.name, syncError = null)
                }
                return Result.success(Unit)
            }
        }

        if (settings.safSyncEnabled && settings.safTreeUri.isNotBlank()) {
            val safRes = runCatching {
                safClient.copyAudioToLocal(
                    treeUriString = settings.safTreeUri,
                    clipId = clipId,
                    knownFolderName = syncMeta.safFolderName,
                    destination = destFile
                )
            }
            if (safRes.isSuccess) {
                clipsRepository.updateSyncMetadata(clipId) {
                    it.copy(syncState = SyncState.SYNCED.name, syncError = null)
                }
                return Result.success(Unit)
            }
            return safRes
        }

        if (!syncMeta.driveAudioFileId.isNullOrBlank()) {
            return runCatching {
                driveClient.downloadToFile(syncMeta.driveAudioFileId, destFile)
                clipsRepository.updateSyncMetadata(clipId) {
                    it.copy(syncState = SyncState.SYNCED.name, syncError = null)
                }
            }
        }

        return Result.failure(Exception("Cloud audio source is not available for this clip."))
    }

    private suspend fun pushClipToDrive(clipId: String) {
        val bundle = clipsRepository.getBundle(clipId) ?: return
        val syncMeta = clipsRepository.getSyncMetadata(clipId)

        if (bundle.deletedAtEpochMs != null) {
            val folderId = syncMeta.driveFolderId
            if (!folderId.isNullOrBlank()) {
                runCatching { driveClient.trashFile(folderId) }
            }
            clipsRepository.purgeTombstoneAfterRemoteDelete(clipId)
            return
        }

        val clip = clipsRepository.getClipById(clipId) ?: return
        val rootId = driveClient.ensureRootFolder()
        val folderName = TranscriptFormatter.folderSlugForClip(clip)
        val folder = driveClient.findOrCreateClipFolder(
            rootFolderId = rootId,
            clipId = clip.id,
            preferredFolderName = folderName,
            knownFolderId = syncMeta.driveFolderId
        )

        var uploadedAudioId = syncMeta.driveAudioFileId
        var uploadedSha = syncMeta.driveUploadedAudioSha256
        val audioFile = clipsRepository.audioFileForId(clip.id)
        if (audioFile.exists() && audioFile.length() > 0L) {
            val currentSha = clipsRepository.ensureAudioSha256(clip.id) ?: bundle.audioSha256
            if (uploadedAudioId.isNullOrBlank() || currentSha != uploadedSha) {
                val uploaded = driveClient.uploadAudioResumable(
                    parentFolderId = folder.id,
                    fileName = SafFolderSyncClient.AUDIO_FILE_NAME,
                    audioFile = audioFile,
                    existingFileId = uploadedAudioId
                )
                uploadedAudioId = uploaded.id
                uploadedSha = currentSha
            }
        }

        val latestBundle = clipsRepository.getBundle(clip.id) ?: bundle
        val latestClip = clipsRepository.getClipById(clip.id) ?: clip
        val jsonEntry = driveClient.uploadSmallFile(
            parentFolderId = folder.id,
            fileName = SafFolderSyncClient.CLIP_JSON_NAME,
            mimeType = "application/json",
            content = json.encodeToString(latestBundle).encodeToByteArray(),
            existingFileId = syncMeta.driveJsonFileId
        )
        val mdEntry = driveClient.uploadSmallFile(
            parentFolderId = folder.id,
            fileName = SafFolderSyncClient.TRANSCRIPT_MD_NAME,
            mimeType = "text/markdown",
            content = TranscriptFormatter.toMarkdown(latestClip).encodeToByteArray(),
            existingFileId = syncMeta.driveMdFileId
        )

        val now = System.currentTimeMillis()
        clipsRepository.updateSyncMetadata(clip.id) {
            it.copy(
                driveFolderId = folder.id,
                driveAudioFileId = uploadedAudioId,
                driveJsonFileId = jsonEntry.id,
                driveMdFileId = mdEntry.id,
                driveUploadedAudioSha256 = uploadedSha,
                syncState = if (audioFile.exists()) SyncState.SYNCED.name else SyncState.REMOTE_ONLY.name,
                lastSyncedAtEpochMs = now,
                syncError = null
            )
        }
    }

    private suspend fun pushClipToSaf(treeUri: String, clipId: String) {
        val bundle = clipsRepository.getBundle(clipId) ?: return
        val syncMeta = clipsRepository.getSyncMetadata(clipId)

        if (bundle.deletedAtEpochMs != null) {
            safClient.deleteClipFolder(treeUri, clipId, syncMeta.safFolderName)
            clipsRepository.purgeTombstoneAfterRemoteDelete(clipId)
            return
        }

        val clip = clipsRepository.getClipById(clipId) ?: return
        val folderName = TranscriptFormatter.folderSlugForClip(clip)
        val folder = safClient.findOrCreateClipFolder(
            treeUriString = treeUri,
            clipId = clip.id,
            preferredFolderName = folderName,
            knownFolderName = syncMeta.safFolderName
        )

        var uploadedSha = syncMeta.safUploadedAudioSha256
        val audioFile = clipsRepository.audioFileForId(clip.id)
        if (audioFile.exists() && audioFile.length() > 0L) {
            val currentSha = clipsRepository.ensureAudioSha256(clip.id) ?: bundle.audioSha256
            if (uploadedSha.isNullOrBlank() || currentSha != uploadedSha) {
                safClient.writeAudioFile(folder, audioFile)
                uploadedSha = currentSha
            }
        }

        val latestBundle = clipsRepository.getBundle(clip.id) ?: bundle
        val latestClip = clipsRepository.getClipById(clip.id) ?: clip
        safClient.writeSmallFile(
            parentFolder = folder,
            fileName = SafFolderSyncClient.CLIP_JSON_NAME,
            mimeType = "application/json",
            bytes = json.encodeToString(latestBundle).encodeToByteArray()
        )
        safClient.writeSmallFile(
            parentFolder = folder,
            fileName = SafFolderSyncClient.TRANSCRIPT_MD_NAME,
            mimeType = "text/markdown",
            bytes = TranscriptFormatter.toMarkdown(latestClip).encodeToByteArray()
        )

        val now = System.currentTimeMillis()
        clipsRepository.updateSyncMetadata(clip.id) {
            it.copy(
                safFolderName = folder.name ?: folderName,
                safUploadedAudioSha256 = uploadedSha,
                syncState = if (audioFile.exists()) SyncState.SYNCED.name else SyncState.REMOTE_ONLY.name,
                lastSyncedAtEpochMs = now,
                syncError = null
            )
        }
    }

    private suspend fun pullAllFromDrive() {
        val rootId = driveClient.ensureRootFolder()
        // Merge known_speakers.json if present
        val rootFiles = driveClient.listFilesInFolder(rootId)
        val speakersEntry = rootFiles.firstOrNull { it.name == SafFolderSyncClient.KNOWN_SPEAKERS_NAME }
        if (speakersEntry != null) {
            runCatching {
                val raw = driveClient.downloadBytes(speakersEntry.id).decodeToString()
                val remoteStore = json.decodeFromString<KnownSpeakersStore>(raw)
                knownSpeakersRepository.mergeRemoteStore(remoteStore)
            }
        }

        val folders = rootFiles.filter { it.mimeType == GoogleDriveApiClient.FOLDER_MIME }
        val now = System.currentTimeMillis()
        for (folder in folders) {
            val files = driveClient.listFilesInFolder(folder.id)
            val jsonFile = files.firstOrNull { it.name == SafFolderSyncClient.CLIP_JSON_NAME } ?: continue
            val audioFile = files.firstOrNull { it.name == SafFolderSyncClient.AUDIO_FILE_NAME }
            val mdFile = files.firstOrNull { it.name == SafFolderSyncClient.TRANSCRIPT_MD_NAME }

            val remoteBundle = runCatching {
                val text = driveClient.downloadBytes(jsonFile.id).decodeToString()
                json.decodeFromString<ClipSyncBundle>(text)
            }.getOrNull() ?: continue

            clipsRepository.upsertRemoteBundle(remoteBundle) { current ->
                current.copy(
                    driveFolderId = folder.id,
                    driveJsonFileId = jsonFile.id,
                    driveMdFileId = mdFile?.id ?: current.driveMdFileId,
                    driveAudioFileId = audioFile?.id ?: current.driveAudioFileId,
                    driveUploadedAudioSha256 = if (audioFile != null) {
                        remoteBundle.audioSha256 ?: current.driveUploadedAudioSha256
                    } else {
                        current.driveUploadedAudioSha256
                    },
                    lastSyncedAtEpochMs = now
                )
            }
        }
    }

    private suspend fun pullAllFromSaf(treeUri: String) {
        val root = safClient.ensureRootFolder(treeUri)
        val speakersBytes = safClient.readSmallFileOrNull(root, SafFolderSyncClient.KNOWN_SPEAKERS_NAME)
        if (speakersBytes != null) {
            runCatching {
                val remoteStore = json.decodeFromString<KnownSpeakersStore>(speakersBytes.decodeToString())
                knownSpeakersRepository.mergeRemoteStore(remoteStore)
            }
        }

        val now = System.currentTimeMillis()
        val folders = safClient.listClipFolders(treeUri)
        for (folder in folders) {
            val jsonDoc = folder.jsonFile ?: continue
            val rawBytes = safClient.readDocumentBytes(jsonDoc) ?: continue
            val remoteBundle = runCatching {
                json.decodeFromString<ClipSyncBundle>(rawBytes.decodeToString())
            }.getOrNull() ?: continue

            clipsRepository.upsertRemoteBundle(remoteBundle) { current ->
                current.copy(
                    safFolderName = folder.folderName,
                    safUploadedAudioSha256 = if (folder.audioFile != null) {
                        remoteBundle.audioSha256 ?: current.safUploadedAudioSha256
                    } else {
                        current.safUploadedAudioSha256
                    },
                    lastSyncedAtEpochMs = now
                )
            }
        }
    }
}
