package com.basilyok.looprec.model

import kotlinx.serialization.Serializable
import kotlin.math.sqrt

@Serializable
data class KnownSpeakerProfile(
    val id: String,
    val name: String,
    val embeddings: List<List<Float>> = emptyList(),
    val sampleCount: Int = 0,
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val deletedAtEpochMs: Long? = null
) {
    /**
     * Computes an L2-normalized centroid embedding across all stored voice samples.
     */
    fun centroid(): FloatArray {
        if (embeddings.isEmpty()) return FloatArray(0)
        val dim = embeddings.first().size
        if (dim == 0) return FloatArray(0)
        val avg = FloatArray(dim)
        var validCount = 0
        for (vec in embeddings) {
            if (vec.size != dim) continue
            for (i in 0 until dim) {
                avg[i] += vec[i]
            }
            validCount++
        }
        if (validCount == 0) return FloatArray(0)
        var normSq = 0.0
        for (i in 0 until dim) {
            avg[i] /= validCount.toFloat()
            normSq += avg[i] * avg[i]
        }
        val norm = sqrt(normSq).toFloat()
        if (norm > 1e-8f) {
            for (i in 0 until dim) {
                avg[i] /= norm
            }
        }
        return avg
    }

    companion object {
        const val MAX_STORED_EMBEDDINGS = 5
    }
}

@Serializable
data class KnownSpeakersStore(
    val schemaVersion: Int = 1,
    val updatedAtEpochMs: Long = 0L,
    val speakers: List<KnownSpeakerProfile> = emptyList()
)

data class SpeakerMatchResult(
    val profile: KnownSpeakerProfile,
    val similarity: Float,
    val marginOverRunnerUp: Float
)
