package com.basilyok.looprec.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Zero-reencode MP4/M4A muxer that packages pre-encoded AAC frames streamed from
 * [EncodedSlabRingBuffer] into a standard `.m4a` file. Frames are written as they are read, so
 * memory stays flat even for multi-hour extended clips.
 */
object M4aLoopExporter {

    data class ExportResult(
        val file: File,
        val durationMs: Long,
        val sizeBytes: Long,
        val frameCount: Int
    )

    /**
     * Rebases presentation timestamps so the exported clip starts at 0 us and timestamps remain
     * strictly increasing (required by Android's MPEG4Writer).
     */
    class PtsRebaser(private val minStepUs: Long = 1L) {
        private var basePtsUs: Long = Long.MIN_VALUE
        private var previousPtsUs: Long = Long.MIN_VALUE

        fun next(ptsUs: Long): Long {
            if (basePtsUs == Long.MIN_VALUE) basePtsUs = ptsUs
            val raw = (ptsUs - basePtsUs).coerceAtLeast(0L)
            val value = if (previousPtsUs == Long.MIN_VALUE) raw else maxOf(previousPtsUs + minStepUs, raw)
            previousPtsUs = value
            return value
        }

        val lastPtsUs: Long
            get() = if (previousPtsUs == Long.MIN_VALUE) 0L else previousPtsUs
    }

    fun computeRebasedPtsUs(
        frames: List<EncodedSlabRingBuffer.EncodedFrame>,
        minStepUs: Long = 1L
    ): LongArray {
        val rebaser = PtsRebaser(minStepUs)
        return LongArray(frames.size) { rebaser.next(frames[it].ptsUs) }
    }

    /**
     * @param frameSource streams frames into the provided consumer and returns the frame count.
     */
    fun exportToM4a(
        outputFile: File,
        sampleRateHz: Int,
        channelCount: Int,
        bitRateBps: Int,
        csd0Bytes: ByteArray,
        nominalFrameDurationUs: Long,
        frameSource: (EncodedSlabRingBuffer.FrameConsumer) -> Int
    ): ExportResult {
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

        val rebaser = PtsRebaser()
        val bufferInfo = MediaCodec.BufferInfo()
        val muxer = MediaMuxer(
            outputFile.absolutePath,
            MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        )
        var muxerStarted = false
        var success = false
        var frameCount = 0

        try {
            val trackIndex = muxer.addTrack(format)
            muxer.start()
            muxerStarted = true

            frameCount = frameSource { ptsUs, flags, data, size ->
                if (size > 0) {
                    bufferInfo.set(
                        0,
                        size,
                        rebaser.next(ptsUs),
                        flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                    )
                    muxer.writeSampleData(trackIndex, ByteBuffer.wrap(data, 0, size), bufferInfo)
                }
            }

            if (frameCount == 0) {
                throw IllegalStateException("Buffer is empty. Record for at least a second first.")
            }

            muxer.stop()
            muxerStarted = false
            success = true
        } finally {
            if (muxerStarted) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
            if (!success) {
                outputFile.delete()
            }
        }

        val totalDurationUs = rebaser.lastPtsUs + nominalFrameDurationUs.coerceAtLeast(20_000L)
        return ExportResult(
            file = outputFile,
            durationMs = (totalDurationUs / 1_000L).coerceAtLeast(100L),
            sizeBytes = outputFile.length(),
            frameCount = frameCount
        )
    }
}
