package com.basilyok.looprec.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Losslessly splits an M4A (AAC) file into sequential chunk files without re-encoding,
 * allowing API providers with per-request size or duration limits (e.g., OpenAI 25 MB,
 * Gemini diarization 15 min) to handle multi-hour extended recordings cleanly.
 */
object M4aAudioChunker {

    data class AudioChunk(
        val file: File,
        val offsetMs: Long,
        val durationMs: Long,
        val isTemp: Boolean
    )

    fun splitIfNeeded(
        sourceFile: File,
        totalDurationMs: Long,
        maxChunkDurationMs: Long,
        maxChunkBytes: Long,
        tempDir: File
    ): List<AudioChunk> {
        val fitsDuration = maxChunkDurationMs <= 0L || totalDurationMs <= maxChunkDurationMs
        val fitsSize = maxChunkBytes <= 0L || sourceFile.length() <= maxChunkBytes
        if (fitsDuration && fitsSize) {
            return listOf(AudioChunk(sourceFile, offsetMs = 0L, durationMs = totalDurationMs, isTemp = false))
        }

        tempDir.mkdirs()
        val extractor = MediaExtractor()
        val chunks = mutableListOf<AudioChunk>()
        try {
            extractor.setDataSource(sourceFile.absolutePath)
            val audioTrackIdx = findAudioTrackIndex(extractor)
            require(audioTrackIdx >= 0) { "No audio track found in ${sourceFile.name}" }
            extractor.selectTrack(audioTrackIdx)
            val format = extractor.getTrackFormat(audioTrackIdx)

            val maxChunkUs = if (maxChunkDurationMs > 0L) maxChunkDurationMs * 1_000L else Long.MAX_VALUE
            val safeMaxBytes = if (maxChunkBytes > 0L) (maxChunkBytes * 9L) / 10L else Long.MAX_VALUE

            val buffer = ByteBuffer.allocateDirect(256 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()

            var chunkIdx = 0
            var muxer: MediaMuxer? = null
            var muxerTrackIdx = -1
            var currentFile: File? = null
            var chunkStartUs = 0L
            var chunkLastPtsUs = 0L
            var approxChunkBytes = 0L

            fun closeCurrentChunk() {
                val activeMuxer = muxer ?: return
                val activeFile = currentFile ?: return
                muxer = null
                currentFile = null
                runCatching { activeMuxer.stop() }
                runCatching { activeMuxer.release() }
                if (activeFile.exists() && activeFile.length() > 0L) {
                    val durMs = ((chunkLastPtsUs - chunkStartUs).coerceAtLeast(0L)) / 1_000L
                    chunks.add(
                        AudioChunk(
                            file = activeFile,
                            offsetMs = chunkStartUs / 1_000L,
                            durationMs = durMs,
                            isTemp = true
                        )
                    )
                } else {
                    activeFile.delete()
                }
            }

            fun openNextChunk(startPtsUs: Long) {
                val outFile = File(tempDir, "${sourceFile.nameWithoutExtension}_chunk_${chunkIdx++}.m4a")
                if (outFile.exists()) outFile.delete()
                val nextMuxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxerTrackIdx = nextMuxer.addTrack(format)
                nextMuxer.start()
                muxer = nextMuxer
                currentFile = outFile
                chunkStartUs = startPtsUs
                chunkLastPtsUs = startPtsUs
                approxChunkBytes = 0L
            }

            while (true) {
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                val sampleTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                val sampleFlags = extractor.sampleFlags

                if (muxer == null) {
                    openNextChunk(sampleTimeUs)
                } else if (
                    (sampleTimeUs - chunkStartUs) >= maxChunkUs ||
                    (approxChunkBytes + sampleSize) >= safeMaxBytes
                ) {
                    closeCurrentChunk()
                    openNextChunk(sampleTimeUs)
                }

                bufferInfo.offset = 0
                bufferInfo.size = sampleSize
                bufferInfo.presentationTimeUs = (sampleTimeUs - chunkStartUs).coerceAtLeast(0L)
                var codecFlags = 0
                if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                }
                if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                    codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                }
                bufferInfo.flags = codecFlags
                muxer?.writeSampleData(muxerTrackIdx, buffer, bufferInfo)
                chunkLastPtsUs = sampleTimeUs
                approxChunkBytes += sampleSize

                extractor.advance()
            }

            closeCurrentChunk()
        } catch (t: Throwable) {
            cleanup(chunks)
            throw t
        } finally {
            runCatching { extractor.release() }
        }

        return if (chunks.isNotEmpty()) {
            chunks
        } else {
            listOf(AudioChunk(sourceFile, offsetMs = 0L, durationMs = totalDurationMs, isTemp = false))
        }
    }

    fun cleanup(chunks: List<AudioChunk>) {
        chunks.forEach { chunk ->
            if (chunk.isTemp) {
                runCatching { chunk.file.delete() }
            }
        }
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) return i
        }
        return -1
    }
}
