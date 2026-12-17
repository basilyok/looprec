package com.basilyok.looprec.model

import java.io.File

/**
 * Metadata for an exported permanent M4A audio clip saved from the rolling loop buffer.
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
    val bitRateBps: Int
)
