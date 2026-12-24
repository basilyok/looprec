package com.basilyok.looprec.voiceprint

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.basilyok.looprec.data.KnownSpeakersRepository
import com.basilyok.looprec.model.ClipTranscript
import com.basilyok.looprec.model.KnownSpeakerProfile
import com.basilyok.looprec.model.SpeakerSuggestion
import com.basilyok.looprec.model.TranscriptSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Lazy on-device speaker voiceprint extractor & matcher powered by ONNX Runtime and
 * the 3D-Speaker CAM++ model. Always closes its [OrtSession] immediately after each job
 * so zero model RAM remains pinned during 24/7 loop recording.
 */
class SpeakerVoiceprintEngine(
    private val modelManager: VoiceprintModelManager
) {
    /**
     * Extracts a single L2-normalized speaker embedding from the up-to-3 longest clean segments
     * spoken by a speaker in [audioFile].
     */
    suspend fun extractSpeakerEmbedding(
        audioFile: File,
        segmentsForSpeaker: List<TranscriptSegment>
    ): FloatArray? = withContext(Dispatchers.IO) {
        val modelFile = modelManager.getModelFileOrNull() ?: return@withContext null
        if (!audioFile.exists() || segmentsForSpeaker.isEmpty()) return@withContext null

        val windows = selectRepresentativeWindows(segmentsForSpeaker)
        if (windows.isEmpty()) return@withContext null

        val env = OrtEnvironment.getEnvironment()
        val sessionOptions = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
        }
        var session: OrtSession? = null
        try {
            session = env.createSession(modelFile.absolutePath, sessionOptions)
            val inputName = session.inputNames.firstOrNull() ?: return@withContext null
            val embeddings = mutableListOf<FloatArray>()

            for ((startMs, endMs) in windows) {
                val pcm = AudioSegmentDecoder.decodeWindowTo16kMono(audioFile, startMs, endMs)
                if (pcm.size < MIN_PCM_SAMPLES) continue
                val features = KaldiFbankExtractor.extract(pcm)
                if (features.size < 25) continue

                val emb = runInference(env, session, inputName, features) ?: continue
                embeddings.add(KaldiFbankExtractor.l2Normalize(emb))
            }

            if (embeddings.isEmpty()) return@withContext null
            val dim = embeddings.first().size
            val avg = FloatArray(dim)
            for (vec in embeddings) {
                if (vec.size != dim) continue
                for (i in 0 until dim) avg[i] += vec[i]
            }
            KaldiFbankExtractor.l2Normalize(avg)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { session?.close() }
            runCatching { sessionOptions.close() }
        }
    }

    /**
     * Matches every speaker in [transcript] against [knownRepo] greedily one-to-one by descending
     * cosine similarity. High-confidence matches auto-label the speaker; borderline matches
     * attach a one-tap [SpeakerSuggestion].
     */
    suspend fun matchSpeakersInTranscript(
        audioFile: File,
        transcript: ClipTranscript,
        knownRepo: KnownSpeakersRepository
    ): ClipTranscript = withContext(Dispatchers.IO) {
        if (!modelManager.isReady()) return@withContext transcript
        val profiles = knownRepo.getActiveProfiles()
        if (profiles.isEmpty() || transcript.segments.isEmpty()) return@withContext transcript

        val segmentsBySpeaker = transcript.segments.groupBy { it.speakerId }
        val speakerEmbeddings = mutableMapOf<String, FloatArray>()
        for ((spkId, segs) in segmentsBySpeaker) {
            // Skip speakers already manually linked to a profile
            if (transcript.speakers[spkId]?.profileId != null) continue
            val emb = extractSpeakerEmbedding(audioFile, segs) ?: continue
            speakerEmbeddings[spkId] = emb
        }
        if (speakerEmbeddings.isEmpty()) return@withContext transcript

        val assignments = computeGreedyMatches(speakerEmbeddings, profiles, knownRepo)
        val updatedSpeakers = transcript.speakers.toMutableMap()
        for ((spkId, decision) in assignments) {
            val existing = updatedSpeakers[spkId] ?: continue
            updatedSpeakers[spkId] = when (decision) {
                is MatchDecision.AutoLabel -> existing.copy(
                    displayName = decision.profile.name,
                    profileId = decision.profile.id,
                    isAutoMatched = true,
                    matchConfidence = decision.similarity,
                    suggestion = null
                )
                is MatchDecision.Suggest -> existing.copy(
                    suggestion = SpeakerSuggestion(
                        speakerProfileId = decision.profile.id,
                        suggestedName = decision.profile.name,
                        similarity = decision.similarity
                    )
                )
            }
        }
        transcript.copy(speakers = updatedSpeakers)
    }

    suspend fun enrollSpeakerFromClip(
        audioFile: File,
        transcript: ClipTranscript,
        speakerId: String,
        name: String,
        knownRepo: KnownSpeakersRepository,
        existingProfileId: String? = null
    ): KnownSpeakerProfile? = withContext(Dispatchers.IO) {
        val segs = transcript.segments.filter { it.speakerId == speakerId }
        val embedding = extractSpeakerEmbedding(audioFile, segs) ?: return@withContext null
        knownRepo.enrollOrUpdateSpeaker(
            name = name,
            embedding = embedding,
            existingProfileId = existingProfileId
        )
    }

    private fun runInference(
        env: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        features: Array<FloatArray>
    ): FloatArray? {
        val batch = arrayOf(features)
        val tensor = OnnxTensor.createTensor(env, batch)
        var result: OrtSession.Result? = null
        return try {
            result = session.run(mapOf(inputName to tensor))
            val outValue = result[0].value
            when (outValue) {
                is Array<*> -> {
                    val row = outValue.firstOrNull()
                    if (row is FloatArray) row.copyOf() else null
                }
                is FloatArray -> outValue.copyOf()
                else -> null
            }
        } finally {
            runCatching { result?.close() }
            runCatching { tensor.close() }
        }
    }

    sealed interface MatchDecision {
        data class AutoLabel(val profile: KnownSpeakerProfile, val similarity: Float) : MatchDecision
        data class Suggest(val profile: KnownSpeakerProfile, val similarity: Float) : MatchDecision
    }

    companion object {
        private const val MIN_SEGMENT_DURATION_MS = 1_200L
        private const val MAX_WINDOW_DURATION_MS = 4_000L
        private const val MAX_WINDOWS_PER_SPEAKER = 3
        private const val MIN_PCM_SAMPLES = KaldiFbankExtractor.SAMPLE_RATE_HZ / 2

        internal fun selectRepresentativeWindows(
            segments: List<TranscriptSegment>
        ): List<Pair<Long, Long>> {
            val usable = segments
                .map { it.startMs to maxOf(it.endMs, it.startMs) }
                .filter { (start, end) -> (end - start) >= MIN_SEGMENT_DURATION_MS }
                .sortedByDescending { (start, end) -> end - start }
                .take(MAX_WINDOWS_PER_SPEAKER)

            return usable.map { (start, end) ->
                val dur = end - start
                if (dur <= MAX_WINDOW_DURATION_MS) {
                    start to end
                } else {
                    val mid = start + (dur - MAX_WINDOW_DURATION_MS) / 2L
                    mid to (mid + MAX_WINDOW_DURATION_MS)
                }
            }
        }

        internal fun computeGreedyMatches(
            speakerEmbeddings: Map<String, FloatArray>,
            profiles: List<KnownSpeakerProfile>,
            knownRepo: KnownSpeakersRepository
        ): Map<String, MatchDecision> {
            val decisions = mutableMapOf<String, MatchDecision>()
            val usedSpeakers = mutableSetOf<String>()
            val usedProfiles = mutableSetOf<String>()

            // Build all candidate (speaker, profile, score) triples above suggestion threshold
            data class PairScore(val speakerId: String, val profile: KnownSpeakerProfile, val score: Float)

            val allScoresBySpeaker = speakerEmbeddings.mapValues { (_, emb) ->
                profiles.map { p -> p to knownRepo.scoreAgainstProfile(emb, p) }
                    .sortedByDescending { it.second }
            }

            val candidates = allScoresBySpeaker.flatMap { (spkId, list) ->
                list.filter { it.second >= KnownSpeakersRepository.SUGGEST_THRESHOLD }
                    .map { (profile, score) -> PairScore(spkId, profile, score) }
            }.sortedByDescending { it.score }

            for (cand in candidates) {
                if (cand.speakerId in usedSpeakers || cand.profile.id in usedProfiles) continue
                val runnerUp = allScoresBySpeaker[cand.speakerId]
                    ?.firstOrNull { it.first.id != cand.profile.id }
                    ?.second ?: 0f
                val margin = (cand.score - runnerUp).coerceAtLeast(0f)

                if (cand.score >= KnownSpeakersRepository.AUTO_MATCH_THRESHOLD &&
                    margin >= KnownSpeakersRepository.AUTO_MATCH_MIN_MARGIN
                ) {
                    decisions[cand.speakerId] = MatchDecision.AutoLabel(cand.profile, cand.score)
                } else {
                    decisions[cand.speakerId] = MatchDecision.Suggest(cand.profile, cand.score)
                }
                usedSpeakers.add(cand.speakerId)
                usedProfiles.add(cand.profile.id)
            }
            return decisions
        }
    }
}
