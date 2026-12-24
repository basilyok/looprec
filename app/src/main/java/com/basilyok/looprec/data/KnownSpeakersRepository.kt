package com.basilyok.looprec.data

import android.content.Context
import com.basilyok.looprec.model.KnownSpeakerProfile
import com.basilyok.looprec.model.KnownSpeakersStore
import com.basilyok.looprec.model.SpeakerMatchResult
import com.basilyok.looprec.voiceprint.KaldiFbankExtractor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Local repository for enrolled speaker voiceprints, persisted as `known_speakers.json`
 * and synced two-way to Google Drive / SAF folders.
 */
class KnownSpeakersRepository internal constructor(
    private val storeFile: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    constructor(context: Context) : this(
        storeFile = File(context.filesDir, FILE_NAME),
        ioDispatcher = Dispatchers.IO
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
    private var store: KnownSpeakersStore = loadLocked()

    private val _profilesFlow = MutableStateFlow(activeProfiles(store))
    val profilesFlow: StateFlow<List<KnownSpeakerProfile>> = _profilesFlow.asStateFlow()

    fun getActiveProfiles(): List<KnownSpeakerProfile> = synchronized(lock) { activeProfiles(store) }

    fun getRawStore(): KnownSpeakersStore = synchronized(lock) { store }

    suspend fun enrollOrUpdateSpeaker(
        name: String,
        embedding: FloatArray,
        existingProfileId: String? = null,
        nowEpochMs: Long = System.currentTimeMillis()
    ): KnownSpeakerProfile = withContext(ioDispatcher) {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Speaker name cannot be blank." }
        val normalized = KaldiFbankExtractor.l2Normalize(embedding).toList()

        synchronized(lock) {
            val existing = store.speakers.firstOrNull { profile ->
                profile.deletedAtEpochMs == null && (
                    (existingProfileId != null && profile.id == existingProfileId) ||
                        profile.name.equals(trimmed, ignoreCase = true)
                    )
            }

            val updatedProfile = if (existing != null) {
                val mergedEmbeddings = (existing.embeddings + listOf(normalized))
                    .takeLast(KnownSpeakerProfile.MAX_STORED_EMBEDDINGS)
                existing.copy(
                    name = trimmed,
                    embeddings = mergedEmbeddings,
                    sampleCount = existing.sampleCount + 1,
                    updatedAtEpochMs = nowEpochMs,
                    deletedAtEpochMs = null
                )
            } else {
                KnownSpeakerProfile(
                    id = "speaker_${UUID.randomUUID().toString().take(8)}",
                    name = trimmed,
                    embeddings = listOf(normalized),
                    sampleCount = 1,
                    createdAtEpochMs = nowEpochMs,
                    updatedAtEpochMs = nowEpochMs
                )
            }

            val nextList = store.speakers.filterNot { it.id == updatedProfile.id } + updatedProfile
            store = store.copy(
                updatedAtEpochMs = maxOf(store.updatedAtEpochMs, nowEpochMs),
                speakers = nextList
            )
            saveLocked(store)
            _profilesFlow.value = activeProfiles(store)
            updatedProfile
        }
    }

    suspend fun renameSpeaker(
        profileId: String,
        newName: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): KnownSpeakerProfile? = withContext(ioDispatcher) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@withContext null
        synchronized(lock) {
            val target = store.speakers.firstOrNull { it.id == profileId && it.deletedAtEpochMs == null }
                ?: return@withContext null
            val updated = target.copy(name = trimmed, updatedAtEpochMs = nowEpochMs)
            store = store.copy(
                updatedAtEpochMs = maxOf(store.updatedAtEpochMs, nowEpochMs),
                speakers = store.speakers.map { if (it.id == profileId) updated else it }
            )
            saveLocked(store)
            _profilesFlow.value = activeProfiles(store)
            updated
        }
    }

    suspend fun deleteSpeaker(
        profileId: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ) = withContext(ioDispatcher) {
        synchronized(lock) {
            val exists = store.speakers.any { it.id == profileId }
            if (!exists) return@withContext
            val next = store.speakers.map { profile ->
                if (profile.id == profileId) {
                    profile.copy(
                        embeddings = emptyList(),
                        updatedAtEpochMs = nowEpochMs,
                        deletedAtEpochMs = nowEpochMs
                    )
                } else {
                    profile
                }
            }
            store = store.copy(
                updatedAtEpochMs = maxOf(store.updatedAtEpochMs, nowEpochMs),
                speakers = next
            )
            saveLocked(store)
            _profilesFlow.value = activeProfiles(store)
        }
    }

    /**
     * Merges a remote [KnownSpeakersStore] using per-profile last-write-wins on `updatedAtEpochMs`.
     * @return true if the merged store differs from the remote store (so caller should push back).
     */
    suspend fun mergeRemoteStore(remote: KnownSpeakersStore): Boolean = withContext(ioDispatcher) {
        synchronized(lock) {
            val localById = store.speakers.associateBy { it.id }
            val remoteById = remote.speakers.associateBy { it.id }
            val allIds = localById.keys + remoteById.keys
            val merged = mutableListOf<KnownSpeakerProfile>()
            var localChanged = false
            var localAheadOfRemote = false

            for (id in allIds) {
                val local = localById[id]
                val rem = remoteById[id]
                when {
                    local != null && rem == null -> {
                        merged.add(local)
                        localAheadOfRemote = true
                    }
                    local == null && rem != null -> {
                        merged.add(rem)
                        localChanged = true
                    }
                    local != null && rem != null -> {
                        when {
                            rem.updatedAtEpochMs > local.updatedAtEpochMs -> {
                                merged.add(rem)
                                localChanged = true
                            }
                            local.updatedAtEpochMs > rem.updatedAtEpochMs -> {
                                merged.add(local)
                                localAheadOfRemote = true
                            }
                            else -> merged.add(local)
                        }
                    }
                }
            }

            if (localChanged) {
                store = KnownSpeakersStore(
                    schemaVersion = 1,
                    updatedAtEpochMs = maxOf(store.updatedAtEpochMs, remote.updatedAtEpochMs),
                    speakers = merged
                )
                saveLocked(store)
                _profilesFlow.value = activeProfiles(store)
            }
            localAheadOfRemote
        }
    }

    /**
     * Scores [embedding] against all enrolled profiles using centroid cosine similarity
     * (and max single-sample similarity as a tie-stabilizing blend).
     */
    fun findBestMatch(
        embedding: FloatArray,
        excludedProfileIds: Set<String> = emptySet()
    ): SpeakerMatchResult? {
        val candidates = synchronized(lock) {
            activeProfiles(store).filterNot { it.id in excludedProfileIds }
        }
        return findBestMatchInProfiles(embedding, candidates)
    }

    fun scoreAgainstProfile(embedding: FloatArray, profile: KnownSpeakerProfile): Float {
        if (embedding.isEmpty() || profile.embeddings.isEmpty()) return -1f
        val normInput = KaldiFbankExtractor.l2Normalize(embedding)
        val centroid = profile.centroid()
        val centroidSim = if (centroid.size == normInput.size) {
            KaldiFbankExtractor.cosineSimilarity(normInput, centroid)
        } else {
            -1f
        }
        var maxSampleSim = -1f
        for (sample in profile.embeddings) {
            if (sample.size != normInput.size) continue
            val sampleArr = sample.toFloatArray()
            val sim = KaldiFbankExtractor.cosineSimilarity(normInput, sampleArr)
            if (sim > maxSampleSim) maxSampleSim = sim
        }
        return if (maxSampleSim > -1f && centroidSim > -1f) {
            (0.7f * centroidSim) + (0.3f * maxSampleSim)
        } else {
            maxOf(centroidSim, maxSampleSim)
        }
    }

    fun findBestMatchInProfiles(
        embedding: FloatArray,
        candidates: List<KnownSpeakerProfile>
    ): SpeakerMatchResult? {
        if (candidates.isEmpty() || embedding.isEmpty()) return null
        val scored = candidates
            .map { profile -> profile to scoreAgainstProfile(embedding, profile) }
            .sortedByDescending { it.second }

        val (bestProfile, bestScore) = scored.first()
        if (bestScore < SUGGEST_THRESHOLD) return null
        val runnerUpScore = scored.getOrNull(1)?.second ?: 0f
        return SpeakerMatchResult(
            profile = bestProfile,
            similarity = bestScore,
            marginOverRunnerUp = (bestScore - runnerUpScore).coerceAtLeast(0f)
        )
    }

    private fun activeProfiles(current: KnownSpeakersStore): List<KnownSpeakerProfile> =
        current.speakers
            .filter { it.deletedAtEpochMs == null }
            .sortedBy { it.name.lowercase() }

    private fun loadLocked(): KnownSpeakersStore {
        if (!storeFile.exists() || storeFile.length() == 0L) return KnownSpeakersStore()
        return runCatching {
            json.decodeFromString<KnownSpeakersStore>(storeFile.readText())
        }.getOrElse {
            KnownSpeakersStore()
        }
    }

    private fun saveLocked(data: KnownSpeakersStore) {
        storeFile.parentFile?.mkdirs()
        val encoded = json.encodeToString(data)
        val tmp = File(storeFile.parentFile, "${storeFile.name}.tmp")
        tmp.writeText(encoded)
        if (!tmp.renameTo(storeFile)) {
            storeFile.writeText(encoded)
            tmp.delete()
        }
    }

    companion object {
        const val FILE_NAME = "known_speakers.json"
        const val AUTO_MATCH_THRESHOLD = 0.62f
        const val AUTO_MATCH_MIN_MARGIN = 0.08f
        const val SUGGEST_THRESHOLD = 0.48f
    }
}
