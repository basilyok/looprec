package com.basilyok.looprec.model

import java.io.File

/**
 * Metadata for a saved M4A audio clip (local, synced, or cloud-only remote clip).
 */
data class SavedClip(
    val id: String,
    val file: File,
    val displayName: String,
    val createdAtEpochMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitRateBps: Int,
    val titleManuallyEdited: Boolean = false,
    val updatedAtEpochMs: Long = createdAtEpochMs,
    val hasLocalAudio: Boolean = file.exists() && file.length() > 0L,
    val transcriptionStatus: TranscriptionStatus = TranscriptionStatus.NONE,
    val transcriptionError: String? = null,
    val transcript: ClipTranscript? = null,
    val syncState: SyncState = SyncState.LOCAL_ONLY,
    val driveFolderId: String? = null,
    val driveAudioFileId: String? = null,
    val safFolderName: String? = null,
    val lastSyncedAtEpochMs: Long? = null,
    val syncError: String? = null,
    val audioSha256: String? = null
) {
    val speakerNames: List<String>
        get() {
            val t = transcript ?: return emptyList()
            val fromMeta = t.speakers.values.mapNotNull { it.displayName.takeIf { n -> n.isNotBlank() } }
            return if (fromMeta.isNotEmpty()) {
                fromMeta.distinct()
            } else {
                t.segments.map { t.speakerDisplayName(it.speakerId) }.distinct()
            }
        }

    val isCloudBackedUp: Boolean
        get() = !driveAudioFileId.isNullOrBlank() ||
            !driveFolderId.isNullOrBlank() ||
            !safFolderName.isNullOrBlank() ||
            syncState == SyncState.SYNCED ||
            syncState == SyncState.REMOTE_ONLY

    val isRemoteOnly: Boolean
        get() = !hasLocalAudio && isCloudBackedUp
}
