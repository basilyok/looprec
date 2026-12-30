package com.basilyok.looprec.data

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.content.FileProvider
import com.basilyok.looprec.model.ClipSearchHit
import com.basilyok.looprec.model.ClipSyncBundle
import com.basilyok.looprec.model.ClipTranscript
import com.basilyok.looprec.model.LocalSyncMetadata
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.model.SpeakerMetadata
import com.basilyok.looprec.model.SyncState
import com.basilyok.looprec.model.TranscriptExportFormat
import com.basilyok.looprec.model.TranscriptionStatus
import com.basilyok.looprec.util.FormattingUtils
import com.basilyok.looprec.util.TranscriptFormatter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.UUID

class SavedClipsRepository internal constructor(
    private val context: Context?,
    private val clipsDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val enableMediaRetrieverFallback: Boolean = true
) {
    constructor(
        context: Context,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(
        context = context,
        clipsDir = File(context.filesDir, "saved_loops").apply { mkdirs() },
        ioDispatcher = ioDispatcher,
        enableMediaRetrieverFallback = true
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
    private val _clipsFlow = MutableStateFlow<List<SavedClip>>(emptyList())
    val clipsFlow: StateFlow<List<SavedClip>> = _clipsFlow.asStateFlow()

    suspend fun refresh() = withContext(ioDispatcher) {
        synchronized(lock) {
            clipsDir.mkdirs()
            val files = clipsDir.listFiles().orEmpty()

            // Collect all known clip IDs from .looprec.json, .m4a, and legacy .meta.properties
            val ids = linkedSetOf<String>()
            for (f in files) {
                when {
                    f.isFile && f.name.endsWith(BUNDLE_SUFFIX, ignoreCase = true) ->
                        ids.add(f.name.removeSuffix(BUNDLE_SUFFIX))
                    f.isFile && f.name.endsWith(LEGACY_META_SUFFIX, ignoreCase = true) ->
                        ids.add(f.name.removeSuffix(LEGACY_META_SUFFIX))
                    f.isFile && f.extension.equals("m4a", ignoreCase = true) ->
                        ids.add(f.nameWithoutExtension)
                }
            }

            val loaded = ids.mapNotNull { id ->
                loadOrMigrateClipLocked(id)
            }.sortedByDescending { it.createdAtEpochMs }

            _clipsFlow.value = loaded
        }
    }

    fun allocateNewExportTarget(nowEpochMs: Long = System.currentTimeMillis()): Pair<String, File> {
        clipsDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowEpochMs))
        val shortUid = UUID.randomUUID().toString().take(6)
        val id = "loop_${stamp}_$shortUid"
        val file = File(clipsDir, "$id.m4a")
        return id to file
    }

    fun audioFileForId(id: String): File = File(clipsDir, "$id.m4a")

    suspend fun registerSavedClip(
        id: String,
        audioFile: File,
        createdAtEpochMs: Long,
        durationMs: Long,
        sizeBytes: Long,
        sampleRateHz: Int,
        channelCount: Int,
        bitRateBps: Int,
        customTitle: String? = null,
        titleManuallyEdited: Boolean = false
    ): SavedClip = withContext(ioDispatcher) {
        val displayName = customTitle?.takeIf { it.isNotBlank() }
            ?: FormattingUtils.buildDefaultClipTitle(createdAtEpochMs, durationMs)
        val audioSha = runCatching { TranscriptFormatter.sha256File(audioFile) }.getOrNull()

        val bundle = ClipSyncBundle(
            id = id,
            displayName = displayName,
            titleManuallyEdited = titleManuallyEdited,
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = createdAtEpochMs,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            sampleRateHz = sampleRateHz,
            channelCount = channelCount,
            bitRateBps = bitRateBps,
            audioSha256 = audioSha,
            transcriptionStatus = TranscriptionStatus.NONE.name
        )
        val syncMeta = LocalSyncMetadata(syncState = SyncState.LOCAL_ONLY.name)

        synchronized(lock) {
            writeBundleLocked(bundle)
            writeSyncMetaLocked(id, syncMeta)
        }
        refresh()
        buildSavedClip(bundle, syncMeta, audioFile)
    }

    fun getClipById(id: String): SavedClip? =
        _clipsFlow.value.firstOrNull { it.id == id } ?: synchronized(lock) {
            loadOrMigrateClipLocked(id)
        }

    fun getBundle(id: String): ClipSyncBundle? = synchronized(lock) { readBundleLocked(id) }

    fun getAllBundlesIncludingTombstones(): List<ClipSyncBundle> = synchronized(lock) {
        clipsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(BUNDLE_SUFFIX, ignoreCase = true) }
            ?.mapNotNull { runCatching { json.decodeFromString<ClipSyncBundle>(it.readText()) }.getOrNull() }
            .orEmpty()
    }

    fun getSyncMetadata(id: String): LocalSyncMetadata = synchronized(lock) {
        readSyncMetaLocked(id) ?: LocalSyncMetadata()
    }

    suspend fun updateSyncMetadata(
        id: String,
        transform: (LocalSyncMetadata) -> LocalSyncMetadata
    ): LocalSyncMetadata = withContext(ioDispatcher) {
        val updated = synchronized(lock) {
            val current = readSyncMetaLocked(id) ?: LocalSyncMetadata()
            val next = transform(current)
            writeSyncMetaLocked(id, next)
            next
        }
        refresh()
        updated
    }

    suspend fun ensureAudioSha256(id: String): String? = withContext(ioDispatcher) {
        synchronized(lock) {
            val bundle = readBundleLocked(id) ?: return@withContext null
            if (!bundle.audioSha256.isNullOrBlank()) return@withContext bundle.audioSha256
            val audioFile = audioFileForId(id)
            if (!audioFile.exists() || audioFile.length() <= 0L) return@withContext null
            val sha = runCatching { TranscriptFormatter.sha256File(audioFile) }.getOrNull()
                ?: return@withContext null
            writeBundleLocked(bundle.copy(audioSha256 = sha))
            sha
        }
    }

    suspend fun renameClip(
        id: String,
        newDisplayName: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ) = withContext(ioDispatcher) {
        val trimmed = newDisplayName.trim()
        if (trimmed.isEmpty()) return@withContext
        synchronized(lock) {
            val bundle = readBundleLocked(id) ?: return@withContext
            writeBundleLocked(
                bundle.copy(
                    displayName = trimmed,
                    titleManuallyEdited = true,
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }
        refresh()
    }

    suspend fun updateTranscriptionStatus(
        id: String,
        status: TranscriptionStatus,
        errorMessage: String? = null,
        nowEpochMs: Long = System.currentTimeMillis()
    ) = withContext(ioDispatcher) {
        synchronized(lock) {
            val bundle = readBundleLocked(id) ?: return@withContext
            writeBundleLocked(
                bundle.copy(
                    transcriptionStatus = status.name,
                    transcriptionError = errorMessage,
                    updatedAtEpochMs = maxOf(bundle.updatedAtEpochMs, nowEpochMs)
                )
            )
        }
        refresh()
    }

    /**
     * Persists a completed transcript. Replaces default "Loop …" / "Extended Clip …" titles
     * with [ClipTranscript.aiTitle] ONLY when the user has not manually edited the title.
     */
    suspend fun applyTranscriptionResult(
        id: String,
        transcript: ClipTranscript,
        nowEpochMs: Long = System.currentTimeMillis()
    ): SavedClip? = withContext(ioDispatcher) {
        synchronized(lock) {
            val bundle = readBundleLocked(id) ?: return@withContext null
            val nextTitle = if (!bundle.titleManuallyEdited && !transcript.aiTitle.isNullOrBlank()) {
                transcript.aiTitle.trim()
            } else {
                bundle.displayName
            }
            val updated = bundle.copy(
                displayName = nextTitle,
                transcriptionStatus = TranscriptionStatus.COMPLETED.name,
                transcriptionError = null,
                transcript = transcript.copy(updatedAtEpochMs = nowEpochMs),
                updatedAtEpochMs = nowEpochMs
            )
            writeBundleLocked(updated)
        }
        refresh()
        getClipById(id)
    }

    suspend fun renameSpeakerInClip(
        clipId: String,
        speakerId: String,
        newName: String,
        profileId: String? = null,
        nowEpochMs: Long = System.currentTimeMillis()
    ) = withContext(ioDispatcher) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@withContext
        synchronized(lock) {
            val bundle = readBundleLocked(clipId) ?: return@withContext
            val transcript = bundle.transcript ?: return@withContext
            val existingMeta = transcript.speakers[speakerId] ?: SpeakerMetadata(
                speakerId = speakerId,
                displayName = trimmed
            )
            val updatedMeta = existingMeta.copy(
                displayName = trimmed,
                profileId = profileId ?: existingMeta.profileId,
                isAutoMatched = profileId != null && existingMeta.isAutoMatched,
                suggestion = null
            )
            val updatedTranscript = transcript.copy(
                speakers = transcript.speakers + (speakerId to updatedMeta),
                updatedAtEpochMs = nowEpochMs
            )
            writeBundleLocked(
                bundle.copy(
                    transcript = updatedTranscript,
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }
        refresh()
    }

    /**
     * Reassigns a single transcript segment to [targetSpeakerId], optionally creating a new speaker
     * entry when [newSpeakerDisplayName] is provided.
     */
    suspend fun reassignSegmentSpeaker(
        clipId: String,
        segmentId: String,
        targetSpeakerId: String,
        newSpeakerDisplayName: String? = null,
        nowEpochMs: Long = System.currentTimeMillis()
    ) = withContext(ioDispatcher) {
        synchronized(lock) {
            val bundle = readBundleLocked(clipId) ?: return@withContext
            val transcript = bundle.transcript ?: return@withContext
            val updatedSpeakers = transcript.speakers.toMutableMap()
            if (!updatedSpeakers.containsKey(targetSpeakerId)) {
                updatedSpeakers[targetSpeakerId] = SpeakerMetadata(
                    speakerId = targetSpeakerId,
                    displayName = newSpeakerDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                        ?: targetSpeakerId
                )
            }
            val updatedSegments = transcript.segments.map { seg ->
                if (seg.id == segmentId) seg.copy(speakerId = targetSpeakerId) else seg
            }
            writeBundleLocked(
                bundle.copy(
                    transcript = transcript.copy(
                        speakers = updatedSpeakers,
                        segments = updatedSegments,
                        updatedAtEpochMs = nowEpochMs
                    ),
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }
        refresh()
    }

    /**
     * Inline typo editing for a transcript segment. Clears word timings on the edited segment
     * so playback highlighting cleanly falls back to turn-level highlighting for that line.
     */
    suspend fun editSegmentText(
        clipId: String,
        segmentId: String,
        newText: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ) = withContext(ioDispatcher) {
        val cleaned = newText.trim()
        if (cleaned.isEmpty()) return@withContext
        synchronized(lock) {
            val bundle = readBundleLocked(clipId) ?: return@withContext
            val transcript = bundle.transcript ?: return@withContext
            val updatedSegments = transcript.segments.map { seg ->
                if (seg.id == segmentId && seg.text != cleaned) {
                    seg.copy(text = cleaned, words = emptyList())
                } else {
                    seg
                }
            }
            writeBundleLocked(
                bundle.copy(
                    transcript = transcript.copy(
                        segments = updatedSegments,
                        updatedAtEpochMs = nowEpochMs
                    ),
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }
        refresh()
    }

    suspend fun acceptSpeakerSuggestion(
        clipId: String,
        speakerId: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ) = withContext(ioDispatcher) {
        synchronized(lock) {
            val bundle = readBundleLocked(clipId) ?: return@withContext
            val transcript = bundle.transcript ?: return@withContext
            val meta = transcript.speakers[speakerId] ?: return@withContext
            val suggestion = meta.suggestion ?: return@withContext
            val updatedMeta = meta.copy(
                displayName = suggestion.suggestedName,
                profileId = suggestion.speakerProfileId,
                isAutoMatched = true,
                matchConfidence = suggestion.similarity,
                suggestion = null
            )
            writeBundleLocked(
                bundle.copy(
                    transcript = transcript.copy(
                        speakers = transcript.speakers + (speakerId to updatedMeta),
                        updatedAtEpochMs = nowEpochMs
                    ),
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }
        refresh()
    }

    suspend fun dismissSpeakerSuggestion(
        clipId: String,
        speakerId: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ) = withContext(ioDispatcher) {
        synchronized(lock) {
            val bundle = readBundleLocked(clipId) ?: return@withContext
            val transcript = bundle.transcript ?: return@withContext
            val meta = transcript.speakers[speakerId] ?: return@withContext
            val updatedMeta = meta.copy(suggestion = null)
            writeBundleLocked(
                bundle.copy(
                    transcript = transcript.copy(
                        speakers = transcript.speakers + (speakerId to updatedMeta),
                        updatedAtEpochMs = nowEpochMs
                    ),
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }
        refresh()
    }

    /**
     * Removes only the local `.m4a` file for a clip that is safely backed up in the cloud.
     * The clip stays searchable and playable on demand as a remote clip.
     */
    suspend fun removeLocalAudioOnly(clipId: String): Long = withContext(ioDispatcher) {
        val freed = synchronized(lock) {
            val bundle = readBundleLocked(clipId) ?: return@withContext 0L
            val syncMeta = readSyncMetaLocked(clipId) ?: LocalSyncMetadata()
            val backedUp = !syncMeta.driveAudioFileId.isNullOrBlank() ||
                !syncMeta.driveUploadedAudioSha256.isNullOrBlank() ||
                !syncMeta.safUploadedAudioSha256.isNullOrBlank()
            if (!backedUp) return@withContext 0L

            val audioFile = audioFileForId(clipId)
            val bytes = if (audioFile.exists()) audioFile.length() else 0L
            if (audioFile.exists() && !audioFile.delete()) return@withContext 0L

            writeSyncMetaLocked(
                clipId,
                syncMeta.copy(syncState = SyncState.REMOTE_ONLY.name, syncError = null)
            )
            if (bundle.sizeBytes <= 0L && bytes > 0L) {
                writeBundleLocked(bundle.copy(sizeBytes = bytes))
            }
            bytes
        }
        refresh()
        freed
    }

    suspend fun freeUpAllBackedUpAudio(): Long = withContext(ioDispatcher) {
        var totalFreed = 0L
        val ids = _clipsFlow.value.filter { it.hasLocalAudio && it.isCloudBackedUp }.map { it.id }
        for (id in ids) {
            totalFreed += removeLocalAudioOnly(id)
        }
        totalFreed
    }

    /**
     * Legacy delete helper kept for callers that don't distinguish local vs everywhere:
     * removes locally (keeps cloud copy if backed up; deletes completely if local-only).
     */
    suspend fun deleteClip(id: String) = deleteClipLocallyOnly(id)

    suspend fun deleteClipLocallyOnly(id: String) = withContext(ioDispatcher) {
        synchronized(lock) {
            val syncMeta = readSyncMetaLocked(id) ?: LocalSyncMetadata()
            val audioFile = audioFileForId(id)
            val isBackedUp = !syncMeta.driveAudioFileId.isNullOrBlank() ||
                !syncMeta.driveFolderId.isNullOrBlank() ||
                !syncMeta.safFolderName.isNullOrBlank()
            audioFile.delete()
            if (isBackedUp) {
                writeSyncMetaLocked(id, syncMeta.copy(syncState = SyncState.REMOTE_ONLY.name))
            } else {
                bundleFileForId(id).delete()
                syncMetaFileForId(id).delete()
                legacyMetaFileForId(id).delete()
            }
        }
        refresh()
    }

    /**
     * Deletes local audio immediately and records a deletion tombstone so the sync worker
     * trashes the remote Drive folder / deletes the SAF folder and propagates to other devices.
     */
    suspend fun markClipDeletedEverywhere(
        id: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ) = withContext(ioDispatcher) {
        synchronized(lock) {
            audioFileForId(id).delete()
            val existing = readBundleLocked(id)
            if (existing != null) {
                writeBundleLocked(
                    existing.copy(
                        deletedAtEpochMs = nowEpochMs,
                        updatedAtEpochMs = nowEpochMs,
                        transcript = null
                    )
                )
            }
            val syncMeta = readSyncMetaLocked(id) ?: LocalSyncMetadata()
            writeSyncMetaLocked(id, syncMeta.copy(syncState = SyncState.SYNCING.name))
        }
        refresh()
    }

    /**
     * After deleting the remote copy, retain a lightweight tombstone JSON so other devices
     * observing the folder know this clip was intentionally deleted everywhere.
     */
    suspend fun purgeTombstoneAfterRemoteDelete(id: String) = withContext(ioDispatcher) {
        synchronized(lock) {
            audioFileForId(id).delete()
            val syncMeta = readSyncMetaLocked(id) ?: LocalSyncMetadata()
            writeSyncMetaLocked(
                id,
                syncMeta.copy(
                    driveAudioFileId = null,
                    driveFolderId = null,
                    driveMdFileId = null,
                    driveUploadedAudioSha256 = null,
                    safFolderName = null,
                    safUploadedAudioSha256 = null,
                    syncState = SyncState.SYNCED.name,
                    syncError = null
                )
            )
        }
        refresh()
    }

    /**
     * Applies a remote [ClipSyncBundle] using last-write-wins on `updatedAtEpochMs`.
     * Returns true if the local bundle is newer than [remote] (caller should push back).
     */
    suspend fun upsertRemoteBundle(
        remote: ClipSyncBundle,
        syncMetaUpdate: (LocalSyncMetadata) -> LocalSyncMetadata
    ): Boolean = withContext(ioDispatcher) {
        var localIsNewer = false
        synchronized(lock) {
            val local = readBundleLocked(remote.id)
            val audioFile = audioFileForId(remote.id)
            val hasLocalAudio = audioFile.exists() && audioFile.length() > 0L

            val chosenBundle = when {
                local == null -> remote
                remote.updatedAtEpochMs > local.updatedAtEpochMs -> {
                    if (remote.deletedAtEpochMs != null && hasLocalAudio) {
                        audioFile.delete()
                    }
                    remote
                }
                local.updatedAtEpochMs > remote.updatedAtEpochMs -> {
                    localIsNewer = true
                    local
                }
                else -> local
            }
            writeBundleLocked(chosenBundle)

            val currentMeta = readSyncMetaLocked(remote.id) ?: LocalSyncMetadata()
            val updatedMeta = syncMetaUpdate(currentMeta)
            val stillHasAudio = audioFile.exists() && audioFile.length() > 0L
            val nextState = when {
                chosenBundle.deletedAtEpochMs != null -> SyncState.SYNCED.name
                stillHasAudio -> SyncState.SYNCED.name
                else -> SyncState.REMOTE_ONLY.name
            }
            writeSyncMetaLocked(remote.id, updatedMeta.copy(syncState = nextState, syncError = null))
        }
        refresh()
        localIsNewer
    }

    /**
     * Case-insensitive full-text search across clip titles, AI summaries, speaker names,
     * and transcript text. Returns the first matched timestamp for tap-to-jump navigation.
     */
    fun searchClips(query: String, source: List<SavedClip> = _clipsFlow.value): List<ClipSearchHit> {
        val q = query.trim()
        if (q.isEmpty()) return source.map { ClipSearchHit(clip = it) }
        val lower = q.lowercase(Locale.getDefault())

        return source.mapNotNull { clip ->
            val titleMatch = clip.displayName.lowercase(Locale.getDefault()).contains(lower)
            val transcript = clip.transcript
            val segMatch = transcript?.segments?.firstOrNull { seg ->
                seg.text.lowercase(Locale.getDefault()).contains(lower)
            }
            val speakerMatch = transcript?.speakers?.values?.firstOrNull { meta ->
                meta.displayName.lowercase(Locale.getDefault()).contains(lower)
            }
            val bulletMatch = transcript?.summaryBullets?.firstOrNull { bullet ->
                bullet.lowercase(Locale.getDefault()).contains(lower)
            }

            when {
                segMatch != null -> {
                    val speaker = transcript.speakerDisplayName(segMatch.speakerId)
                    ClipSearchHit(
                        clip = clip,
                        snippet = "$speaker: ${segMatch.text.trim()}",
                        matchedTimestampMs = segMatch.startMs,
                        matchedField = "transcript"
                    )
                }
                speakerMatch != null -> {
                    val firstTurn = transcript.segments.firstOrNull { it.speakerId == speakerMatch.speakerId }
                    ClipSearchHit(
                        clip = clip,
                        snippet = "Speaker: ${speakerMatch.displayName}",
                        matchedTimestampMs = firstTurn?.startMs,
                        matchedField = "speaker"
                    )
                }
                bulletMatch != null -> ClipSearchHit(
                    clip = clip,
                    snippet = bulletMatch.trim(),
                    matchedField = "summary"
                )
                titleMatch -> ClipSearchHit(
                    clip = clip,
                    snippet = transcript?.summaryBullets?.firstOrNull(),
                    matchedField = "title"
                )
                else -> null
            }
        }
    }

    suspend fun exportClipToUri(clip: SavedClip, destinationUri: Uri): Result<Unit> =
        withContext(ioDispatcher) {
            runCatching {
                val ctx = requireNotNull(context) { "Android context is required." }
                if (!clip.file.exists()) {
                    throw IllegalStateException("Audio file is not downloaded on this device yet.")
                }
                val outStream = ctx.contentResolver.openOutputStream(destinationUri)
                    ?: throw IllegalStateException("Unable to open destination file.")
                outStream.use { output ->
                    FileInputStream(clip.file).use { input ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                Unit
            }
        }

    suspend fun exportTranscriptToUri(
        clip: SavedClip,
        format: TranscriptExportFormat,
        destinationUri: Uri
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val ctx = requireNotNull(context) { "Android context is required." }
            val text = TranscriptFormatter.format(clip, format)
            val outStream = ctx.contentResolver.openOutputStream(destinationUri)
                ?: throw IllegalStateException("Unable to open destination file.")
            outStream.use { output ->
                output.write(text.encodeToByteArray())
            }
            Unit
        }
    }

    fun createShareIntent(clip: SavedClip): Intent {
        val ctx = requireNotNull(context) { "Android context is required." }
        val uri = FileProvider.getUriForFile(
            ctx,
            "${ctx.packageName}.fileprovider",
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

    fun createTranscriptShareIntent(clip: SavedClip, format: TranscriptExportFormat): Intent {
        val ctx = requireNotNull(context) { "Android context is required." }
        val content = TranscriptFormatter.format(clip, format)
        val exportsDir = File(ctx.cacheDir, "transcript_exports").apply { mkdirs() }
        val safeName = TranscriptFormatter.sanitizeExportFileName(clip.displayName, clip.id)
        val file = File(exportsDir, "$safeName.${format.extension}")
        file.writeText(content)
        val uri = FileProvider.getUriForFile(
            ctx,
            "${ctx.packageName}.fileprovider",
            file
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, clip.displayName)
            putExtra(Intent.EXTRA_TEXT, content)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(shareIntent, "Share ${format.label}")
    }

    private fun bundleFileForId(id: String): File = File(clipsDir, "$id$BUNDLE_SUFFIX")
    private fun syncMetaFileForId(id: String): File = File(clipsDir, "$id$SYNC_SUFFIX")
    private fun legacyMetaFileForId(id: String): File = File(clipsDir, "$id$LEGACY_META_SUFFIX")

    private fun readBundleLocked(id: String): ClipSyncBundle? {
        val file = bundleFileForId(id)
        if (!file.exists() || file.length() == 0L) return null
        return runCatching { json.decodeFromString<ClipSyncBundle>(file.readText()) }.getOrNull()
    }

    private fun writeBundleLocked(bundle: ClipSyncBundle) {
        atomicWriteText(bundleFileForId(bundle.id), json.encodeToString(bundle))
    }

    private fun readSyncMetaLocked(id: String): LocalSyncMetadata? {
        val file = syncMetaFileForId(id)
        if (!file.exists() || file.length() == 0L) return null
        return runCatching { json.decodeFromString<LocalSyncMetadata>(file.readText()) }.getOrNull()
    }

    private fun writeSyncMetaLocked(id: String, meta: LocalSyncMetadata) {
        atomicWriteText(syncMetaFileForId(id), json.encodeToString(meta))
    }

    private fun atomicWriteText(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }

    private fun loadOrMigrateClipLocked(id: String): SavedClip? {
        val audioFile = audioFileForId(id)
        val hasAudio = audioFile.exists() && audioFile.length() > 0L
        val existingBundle = readBundleLocked(id)

        if (existingBundle != null) {
            if (existingBundle.deletedAtEpochMs != null) return null
            val syncMeta = readSyncMetaLocked(id) ?: LocalSyncMetadata()
            val clip = buildSavedClip(existingBundle, syncMeta, audioFile)
            // Only show remote-only clips if they actually have cloud backing
            if (!hasAudio && !clip.isCloudBackedUp) return null
            return clip
        }

        // Auto-migrate legacy v1.0/v1.1 .meta.properties sidecars
        val legacyFile = legacyMetaFileForId(id)
        if (legacyFile.exists()) {
            if (!hasAudio) return null
            val props = Properties()
            runCatching { FileInputStream(legacyFile).use { props.load(it) } }
            val createdAt = props.getProperty("createdAtEpochMs")?.toLongOrNull()
                ?: audioFile.lastModified()
            val durationMs = props.getProperty("durationMs")?.toLongOrNull() ?: 0L
            val displayName = props.getProperty("displayName")
                ?.takeIf { it.isNotBlank() }
                ?: FormattingUtils.buildDefaultClipTitle(createdAt, durationMs)
            val bundle = ClipSyncBundle(
                id = id,
                displayName = displayName,
                titleManuallyEdited = false,
                createdAtEpochMs = createdAt,
                updatedAtEpochMs = createdAt,
                durationMs = durationMs,
                sizeBytes = audioFile.length(),
                sampleRateHz = props.getProperty("sampleRateHz")?.toIntOrNull() ?: 24_000,
                channelCount = props.getProperty("channelCount")?.toIntOrNull() ?: 1,
                bitRateBps = props.getProperty("bitRateBps")?.toIntOrNull() ?: 64_000
            )
            val syncMeta = LocalSyncMetadata(syncState = SyncState.LOCAL_ONLY.name)
            writeBundleLocked(bundle)
            writeSyncMetaLocked(id, syncMeta)
            legacyFile.delete()
            return buildSavedClip(bundle, syncMeta, audioFile)
        }

        if (!hasAudio) return null

        // Fallback metadata probe for bare .m4a file
        var probedDurationMs = 0L
        var probedBitrate = 64_000
        if (enableMediaRetrieverFallback) {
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
        }
        val createdAt = audioFile.lastModified()
        val bundle = ClipSyncBundle(
            id = id,
            displayName = FormattingUtils.buildDefaultClipTitle(createdAt, probedDurationMs),
            createdAtEpochMs = createdAt,
            updatedAtEpochMs = createdAt,
            durationMs = probedDurationMs,
            sizeBytes = audioFile.length(),
            sampleRateHz = 24_000,
            channelCount = 1,
            bitRateBps = probedBitrate
        )
        val syncMeta = LocalSyncMetadata(syncState = SyncState.LOCAL_ONLY.name)
        writeBundleLocked(bundle)
        writeSyncMetaLocked(id, syncMeta)
        return buildSavedClip(bundle, syncMeta, audioFile)
    }

    private fun buildSavedClip(
        bundle: ClipSyncBundle,
        syncMeta: LocalSyncMetadata,
        audioFile: File
    ): SavedClip {
        val hasLocal = audioFile.exists() && audioFile.length() > 0L
        val resolvedSize = if (hasLocal) audioFile.length() else bundle.sizeBytes
        val parsedSyncState = SyncState.fromName(syncMeta.syncState)
        val effectiveSyncState = when {
            parsedSyncState == SyncState.SYNCING || parsedSyncState == SyncState.ERROR -> parsedSyncState
            !hasLocal && (!syncMeta.driveAudioFileId.isNullOrBlank() || !syncMeta.safFolderName.isNullOrBlank()) ->
                SyncState.REMOTE_ONLY
            hasLocal && (!syncMeta.driveAudioFileId.isNullOrBlank() || !syncMeta.safUploadedAudioSha256.isNullOrBlank()) ->
                SyncState.SYNCED
            else -> parsedSyncState
        }
        return SavedClip(
            id = bundle.id,
            file = audioFile,
            displayName = bundle.displayName,
            createdAtEpochMs = bundle.createdAtEpochMs,
            durationMs = bundle.durationMs,
            sizeBytes = resolvedSize,
            sampleRateHz = bundle.sampleRateHz,
            channelCount = bundle.channelCount,
            bitRateBps = bundle.bitRateBps,
            titleManuallyEdited = bundle.titleManuallyEdited,
            updatedAtEpochMs = bundle.updatedAtEpochMs,
            hasLocalAudio = hasLocal,
            transcriptionStatus = TranscriptionStatus.fromName(bundle.transcriptionStatus),
            transcriptionError = bundle.transcriptionError,
            transcript = bundle.transcript,
            syncState = effectiveSyncState,
            driveFolderId = syncMeta.driveFolderId,
            driveAudioFileId = syncMeta.driveAudioFileId,
            safFolderName = syncMeta.safFolderName,
            lastSyncedAtEpochMs = syncMeta.lastSyncedAtEpochMs,
            syncError = syncMeta.syncError,
            audioSha256 = bundle.audioSha256
        )
    }

    companion object {
        const val BUNDLE_SUFFIX = ".looprec.json"
        const val SYNC_SUFFIX = ".sync.json"
        const val LEGACY_META_SUFFIX = ".meta.properties"
    }
}
