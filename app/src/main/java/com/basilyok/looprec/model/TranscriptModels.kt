package com.basilyok.looprec.model

import kotlinx.serialization.Serializable

enum class TranscriptionStatus {
    NONE,
    PENDING,
    IN_PROGRESS,
    COMPLETED,
    FAILED;

    companion object {
        fun fromName(raw: String?): TranscriptionStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NONE
    }
}

enum class SyncState {
    LOCAL_ONLY,
    SYNCING,
    SYNCED,
    REMOTE_ONLY,
    ERROR;

    companion object {
        fun fromName(raw: String?): SyncState =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LOCAL_ONLY
    }
}

@Serializable
data class TranscriptWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val confidence: Float = 1f
)

@Serializable
data class SpeakerSuggestion(
    val speakerProfileId: String,
    val suggestedName: String,
    val similarity: Float
)

@Serializable
data class SpeakerMetadata(
    val speakerId: String,
    val displayName: String,
    val profileId: String? = null,
    val isAutoMatched: Boolean = false,
    val matchConfidence: Float? = null,
    val suggestion: SpeakerSuggestion? = null
)

@Serializable
data class TranscriptSegment(
    val id: String,
    val speakerId: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<TranscriptWord> = emptyList()
)

@Serializable
data class ClipTranscript(
    val provider: String,
    val detectedLanguage: String? = null,
    val segments: List<TranscriptSegment> = emptyList(),
    val speakers: Map<String, SpeakerMetadata> = emptyMap(),
    val aiTitle: String? = null,
    val summaryBullets: List<String> = emptyList(),
    val generatedAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L
) {
    fun speakerDisplayName(speakerId: String): String =
        speakers[speakerId]?.displayName?.takeIf { it.isNotBlank() } ?: speakerId
}

/**
 * Canonical cross-device JSON payload stored locally as `<id>.looprec.json` and synced to cloud
 * as `LoopRec/<slug>__<id>/clip.looprec.json`.
 */
@Serializable
data class ClipSyncBundle(
    val schemaVersion: Int = 1,
    val id: String,
    val displayName: String,
    val titleManuallyEdited: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitRateBps: Int,
    val audioSha256: String? = null,
    val deletedAtEpochMs: Long? = null,
    val transcriptionStatus: String = TranscriptionStatus.NONE.name,
    val transcriptionError: String? = null,
    val transcript: ClipTranscript? = null
)

/**
 * Device-local sync bookkeeping stored in `<id>.sync.json` (never uploaded to cloud).
 */
@Serializable
data class LocalSyncMetadata(
    val driveFolderId: String? = null,
    val driveAudioFileId: String? = null,
    val driveJsonFileId: String? = null,
    val driveMdFileId: String? = null,
    val driveUploadedAudioSha256: String? = null,
    val safFolderName: String? = null,
    val safUploadedAudioSha256: String? = null,
    val syncState: String = SyncState.LOCAL_ONLY.name,
    val lastSyncedAtEpochMs: Long? = null,
    val syncError: String? = null
)

data class ClipSearchHit(
    val clip: SavedClip,
    val snippet: String? = null,
    val matchedTimestampMs: Long? = null,
    val matchedField: String = "title"
)

enum class TranscriptExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String
) {
    MARKDOWN("md", "text/markdown", "Markdown (.md)"),
    TEXT("txt", "text/plain", "Plain Text (.txt)"),
    SRT("srt", "application/x-subrip", "Subtitles (.srt)")
}
