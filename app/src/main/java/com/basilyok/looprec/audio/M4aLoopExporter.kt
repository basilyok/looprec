package com.basilyok.looprec.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Zero-reencode MP4/M4A muxer that packages pre-encoded AAC frames from
 * [EncodedSlabRingBuffer] into a standard `.m4a` file in milliseconds.
 */
object M4aLoopExporter {

    data class ExportResult(
        val file: File,
        val durationMs: Long,
        val sizeBytes: Long,
        val frameCount: Int
    )

    /**
     * Rebases frame presentation timestamps so the exported clip starts cleanly at 0 us
     * and timestamps remain strictly increasing (required by Android's MPEG4Writer).
     */
    fun computeRebasedPtsUs(
        frames: List<EncodedSlabRingBuffer.EncodedFrame>,
        minStepUs: Long = 1L
    ): LongArray {
        if (frames.isEmpty()) return LongArray(0)
        val out = LongArray(frames.size)
        val basePtsUs = frames[0].ptsUs
        var previousPtsUs = -minStepUs
        for (i in frames.indices) {
            val rawRebased = (frames[i].ptsUs - basePtsUs).coerceAtLeast(0L)
            val monotonic = maxOf(previousPtsUs + minStepUs, rawRebased)
            out[i] = monotonic
            previousPtsUs = monotonic
        }
        return out
    }

    fun exportToM4a(
        frames: List<EncodedSlabRingBuffer.EncodedFrame>,
        outputFile: File,
        sampleRateHz: Int,
        channelCount: Int,
        bitRateBps: Int,
        csd0Bytes: ByteArray,
        nominalFrameDurationUs: Long
    ): ExportResult {
        require(frames.isNotEmpty()) { "Loop buffer is currently empty." }

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) {
            outputFile.delete()
        }

        val effectiveCsd0 = if (csd0Bytes.isNotEmpty()) {
            csd0Bytes
        } else {
            AacSpecificConfig.createAacLcCsd0(sampleRateHz, channelCount)
        }

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            sampleRateHz,
            channelCount
        ).apply {
            setInteger(
                MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRateBps)
            setByteBuffer("csd-0", ByteBuffer.wrap(effectiveCsd0.copyOf()))
        }

        val rebasedPts = computeRebasedPtsUs(frames)
        val bufferInfo = MediaCodec.BufferInfo()
        var muxerStarted = false
        val muxer = MediaMuxer(
            outputFile.absolutePath,
            MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        )

        try {
            val trackIndex = muxer.addTrack(format)
            muxer.start()
            muxerStarted = true

            for (i in frames.indices) {
                val frame = frames[i]
                if (frame.data.isEmpty()) continue
                val byteBuf = ByteBuffer.wrap(frame.data)
                bufferInfo.set(
                    0,
                    frame.data.size,
                    rebasedPts[i],
                    frame.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                )
                muxer.writeSampleData(trackIndex, byteBuf, bufferInfo)
            }
        } catch (t: Throwable) {
            outputFile.delete()
            throw t
        } finally {
            if (muxerStarted) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
        }

        val totalDurationUs = rebasedPts.last() + nominalFrameDurationUs.coerceAtLeast(20_000L)
        return ExportResult(
            file = outputFile,
            durationMs = (totalDurationUs / 1_000L).coerceAtLeast(100L),
            sizeBytes = outputFile.length(),
            frameCount = frames.size
        )
    }
}
