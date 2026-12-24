package com.basilyok.looprec.voiceprint

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder

/**
 * Decodes only a short time range (`startMs..endMs`) of an M4A clip into 16 kHz mono float32 PCM
 * using Android's hardware [MediaCodec], keeping CPU and memory usage minimal.
 */
object AudioSegmentDecoder {

    fun decodeWindowTo16kMono(
        audioFile: File,
        startMs: Long,
        endMs: Long
    ): FloatArray {
        val targetRate = KaldiFbankExtractor.SAMPLE_RATE_HZ
        val clampedStartUs = startMs.coerceAtLeast(0L) * 1_000L
        val clampedEndUs = maxOf(endMs, startMs + 500L) * 1_000L
        val maxDurationSec = ((clampedEndUs - clampedStartUs) / 1_000_000.0).coerceIn(0.5, 6.0)
        val targetMaxSamples = (maxDurationSec * targetRate).toInt()

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(audioFile.absolutePath)
            var trackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME)
                if (mime != null && mime.startsWith("audio/")) {
                    trackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (trackIndex < 0 || inputFormat == null) return FloatArray(0)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return FloatArray(0)
            extractor.selectTrack(trackIndex)
            extractor.seekTo(clampedStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            val monoRaw = FloatList(initialCapacity = (maxDurationSec * sampleRate).toInt().coerceAtLeast(16_000))
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone && monoRaw.size < (maxDurationSec * sampleRate * 1.25).toInt()) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            val samplePts = extractor.sampleTime
                            if (sampleSize < 0 || (samplePts >= 0L && samplePts > clampedEndUs + 200_000L)) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, samplePts.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx >= 0 -> {
                        try {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            val ptsUs = info.presentationTimeUs
                            if (outBuf != null && info.size > 0 && ptsUs + 50_000L >= clampedStartUs) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                val ch = channelCount.coerceAtLeast(1)
                                if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val floats = outBuf.asFloatBuffer()
                                    val frames = floats.remaining() / ch
                                    for (f in 0 until frames) {
                                        var sum = 0f
                                        for (c in 0 until ch) sum += floats.get()
                                        monoRaw.add((sum / ch).coerceIn(-1f, 1f))
                                    }
                                } else {
                                    val shorts = outBuf.asShortBuffer()
                                    val frames = shorts.remaining() / ch
                                    for (f in 0 until frames) {
                                        var sum = 0f
                                        for (c in 0 until ch) sum += shorts.get() / 32768f
                                        monoRaw.add((sum / ch).coerceIn(-1f, 1f))
                                    }
                                }
                            }
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ||
                                ptsUs > clampedEndUs
                            ) {
                                outputDone = true
                            }
                        } finally {
                            codec.releaseOutputBuffer(outIdx, false)
                        }
                    }
                }
            }

            val rawArr = monoRaw.toFloatArray()
            if (rawArr.isEmpty()) return FloatArray(0)
            val resampled = if (sampleRate == targetRate) {
                rawArr
            } else {
                resampleLinear(rawArr, sampleRate, targetRate)
            }
            return if (resampled.size > targetMaxSamples) {
                resampled.copyOf(targetMaxSamples)
            } else {
                resampled
            }
        } catch (_: Throwable) {
            return FloatArray(0)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate <= 0 || dstRate <= 0) return FloatArray(0)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = (input.size / ratio).toInt().coerceAtLeast(1)
        return FloatArray(outLen) { i ->
            val srcPos = i * ratio
            val idx = srcPos.toInt().coerceIn(0, input.lastIndex)
            val nextIdx = (idx + 1).coerceAtMost(input.lastIndex)
            val frac = (srcPos - idx).toFloat()
            input[idx] * (1f - frac) + input[nextIdx] * frac
        }
    }

    private class FloatList(initialCapacity: Int) {
        private var data = FloatArray(initialCapacity.coerceAtLeast(1024))
        var size = 0
            private set

        fun add(v: Float) {
            if (size >= data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = v
        }

        fun toFloatArray(): FloatArray = data.copyOf(size)
    }
}
