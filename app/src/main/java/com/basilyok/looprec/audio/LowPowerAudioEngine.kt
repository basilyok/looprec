package com.basilyok.looprec.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Process
import com.basilyok.looprec.model.AudioQualityPreset
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Ultra-low-power continuous audio capture and hardware AAC-LC encoding engine.
 *
 * Battery conservation strategies:
 * - Oversized 2-second kernel [AudioRecord] buffer allows large 500ms coalesced reads
 *   (~2 thread wakeups/sec) when the screen is off or level metering is disabled.
 * - Direct hardware [MediaCodec] AAC-LC encoding offloads compression from the JVM/CPU.
 * - Pre-allocated reusable PCM & BufferInfo structures ensure zero per-iteration GC churn.
 * - Amplitude metering is skipped completely whenever [isLevelMeterActive] is false,
 *   and uses 8x-strided sampling when active.
 */
class LowPowerAudioEngine(
    slabDirectory: File,
    initialLoopDurationSeconds: Int
) {

    data class ActiveAudioConfig(
        val sampleRateHz: Int,
        val channelCount: Int,
        val bitRateBps: Int,
        val preset: AudioQualityPreset
    ) {
        val nominalFrameDurationUs: Long
            get() = (1024L * 1_000_000L) / sampleRateHz.coerceAtLeast(8_000)
    }

    private val ringBuffer = EncodedSlabRingBuffer(
        slabDirectory = slabDirectory,
        initialMaxDurationUs = initialLoopDurationSeconds.toLong() * 1_000_000L
    )

    private val running = AtomicBoolean(false)
    @Volatile
    private var ecoCoalescedReads: Boolean = true

    @Volatile
    private var uiVisible: Boolean = false

    @Volatile
    private var showLevelMeter: Boolean = false

    @Volatile
    private var latestNormalizedLevel: Float = 0f

    @Volatile
    private var activeConfig: ActiveAudioConfig? = null

    @Volatile
    private var codecCsd0: ByteArray = ByteArray(0)

    private var workerThread: Thread? = null

    fun isRunning(): Boolean = running.get()

    fun getActiveConfig(): ActiveAudioConfig? = activeConfig

    fun getNormalizedInputLevel(): Float = if (isLevelMeterActive()) latestNormalizedLevel else 0f

    fun getBufferStats(): EncodedSlabRingBuffer.BufferStats = ringBuffer.stats()

    fun updateLoopDurationSeconds(seconds: Int) {
        ringBuffer.setMaxDurationUs(seconds.coerceAtLeast(1).toLong() * 1_000_000L)
    }

    fun updatePowerFlags(
        ecoCoalescedReads: Boolean,
        uiVisible: Boolean,
        showLevelMeter: Boolean
    ) {
        this.ecoCoalescedReads = ecoCoalescedReads
        this.uiVisible = uiVisible
        this.showLevelMeter = showLevelMeter
        if (!isLevelMeterActive()) {
            latestNormalizedLevel = 0f
        }
    }

    private fun isLevelMeterActive(): Boolean = uiVisible && showLevelMeter

    @Synchronized
    fun start(
        preset: AudioQualityPreset,
        loopDurationSeconds: Int,
        onFatalError: (String) -> Unit
    ) {
        if (running.get()) return
        ringBuffer.clear()
        ringBuffer.setMaxDurationUs(loopDurationSeconds.coerceAtLeast(1).toLong() * 1_000_000L)

        val resolved = try {
            openHardwarePipeline(preset)
        } catch (t: Throwable) {
            onFatalError(t.message ?: "Unable to initialize microphone or AAC encoder.")
            return
        }

        activeConfig = resolved.config
        codecCsd0 = AacSpecificConfig.createAacLcCsd0(
            resolved.config.sampleRateHz,
            resolved.config.channelCount
        )
        ringBuffer.setNominalFrameDurationUs(resolved.config.nominalFrameDurationUs)
        running.set(true)

        workerThread = Thread(
            {
                runCaptureLoop(
                    audioRecord = resolved.audioRecord,
                    encoder = resolved.encoder,
                    config = resolved.config,
                    onFatalError = onFatalError
                )
            },
            "LoopRec-LowPowerAudio"
        ).apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        if (!running.getAndSet(false)) return
        val thread = workerThread
        workerThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(1_500L) }
        }
        latestNormalizedLevel = 0f
    }

    fun clearBuffer() {
        ringBuffer.clear()
    }

    /**
     * Exports the current rolling window to [outputFile] without interrupting audio capture.
     */
    fun exportCurrentLoop(outputFile: File): Result<M4aLoopExporter.ExportResult> =
        exportFrom(outputFile) { consumer -> ringBuffer.streamWindow(consumer) }

    /**
     * Starts an extended clip: the currently buffered window is pinned as pre-roll and every
     * subsequent frame is retained until [finishExtendedCapture] or [cancelExtendedCapture].
     * The rolling loop keeps running underneath. Returns the pre-roll length in µs, or null
     * when the recorder is not running.
     */
    fun beginExtendedCapture(): Long? {
        if (!running.get()) return null
        return ringBuffer.beginPinnedCapture()
    }

    fun isExtendedCaptureActive(): Boolean = ringBuffer.isPinActive()

    /**
     * Streams pre-roll + live audio since [beginExtendedCapture] into [outputFile] and releases
     * the pin so old slabs can be evicted again.
     */
    fun finishExtendedCapture(outputFile: File): Result<M4aLoopExporter.ExportResult> {
        return try {
            exportFrom(outputFile) { consumer -> ringBuffer.streamPinned(consumer) }
        } finally {
            ringBuffer.releasePin()
        }
    }

    fun cancelExtendedCapture() {
        ringBuffer.releasePin()
    }

    private fun exportFrom(
        outputFile: File,
        source: (EncodedSlabRingBuffer.FrameConsumer) -> Int
    ): Result<M4aLoopExporter.ExportResult> {
        val config = activeConfig
            ?: return Result.failure(IllegalStateException("Recorder is not initialized."))
        return runCatching {
            M4aLoopExporter.exportToM4a(
                outputFile = outputFile,
                sampleRateHz = config.sampleRateHz,
                channelCount = config.channelCount,
                bitRateBps = config.bitRateBps,
                csd0Bytes = codecCsd0,
                nominalFrameDurationUs = config.nominalFrameDurationUs,
                frameSource = source
            )
        }
    }

    private class InitializedPipeline(
        val audioRecord: AudioRecord,
        val encoder: MediaCodec,
        val config: ActiveAudioConfig
    )

    @SuppressLint("MissingPermission")
    private fun openHardwarePipeline(preset: AudioQualityPreset): InitializedPipeline {
        val candidates = buildList {
            add(preset.sampleRateHz to preset.channelCount)
            if (preset.channelCount > 1) {
                add(preset.sampleRateHz to 1)
            }
            add(44_100 to preset.channelCount)
            add(44_100 to 1)
            add(48_000 to 1)
        }.distinct()

        var lastError: Throwable? = null

        for ((sampleRate, channels) in candidates) {
            val channelMask = if (channels == 2) {
                AudioFormat.CHANNEL_IN_STEREO
            } else {
                AudioFormat.CHANNEL_IN_MONO
            }
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue

            val bytesPerSecond = sampleRate * channels * 2
            // 2-second internal audio buffer prevents overruns during 500ms coalesced eco sleeps
            val targetInternalBuffer = maxOf(minBuf * 4, bytesPerSecond * 2)

            var record: AudioRecord? = null
            var codec: MediaCodec? = null
            try {
                val audioFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build()

                record = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(audioFormat)
                    .setBufferSizeInBytes(targetInternalBuffer)
                    .build()

                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    record.release()
                    continue
                }

                val mediaFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    sampleRate,
                    channels
                ).apply {
                    setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, preset.bitRateBps)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65_536)
                }

                codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                codec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()

                return InitializedPipeline(
                    audioRecord = record,
                    encoder = codec,
                    config = ActiveAudioConfig(
                        sampleRateHz = sampleRate,
                        channelCount = channels,
                        bitRateBps = preset.bitRateBps,
                        preset = preset
                    )
                )
            } catch (t: Throwable) {
                lastError = t
                runCatching { codec?.release() }
                runCatching { record?.release() }
            }
        }

        throw IllegalStateException(
            "Failed to open audio hardware pipeline: ${lastError?.message ?: "unsupported format"}",
            lastError
        )
    }

    private fun runCaptureLoop(
        audioRecord: AudioRecord,
        encoder: MediaCodec,
        config: ActiveAudioConfig,
        onFatalError: (String) -> Unit
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)

        val bytesPerPcmFrame = config.channelCount * 2 // 16-bit PCM
        val maxChunkMs = 500 // 500ms max coalesced read quantum (~2 wakeups/sec)
        val maxChunkBytes = ((config.sampleRateHz * maxChunkMs) / 1_000) * bytesPerPcmFrame
        val pcmBuffer = ByteArray(maxChunkBytes)
        val bufferInfo = MediaCodec.BufferInfo()
        var totalPcmFramesSubmitted = 0L

        try {
            audioRecord.startRecording()
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("Microphone is in use by another app or unavailable.")
            }

            while (running.get()) {
                val meterActive = isLevelMeterActive()
                val readQuantumMs = when {
                    meterActive -> 200 // 5 Hz low-power level updates when screen is visible
                    ecoCoalescedReads -> 500 // 2 Hz deep-sleep coalesced reads when screen off / eco
                    else -> 250 // 4 Hz standard reads
                }

                val targetReadBytes = (((config.sampleRateHz * readQuantumMs) / 1_000) * bytesPerPcmFrame)
                    .coerceIn(bytesPerPcmFrame, pcmBuffer.size)

                val bytesRead = audioRecord.read(
                    pcmBuffer,
                    0,
                    targetReadBytes,
                    AudioRecord.READ_BLOCKING
                )

                if (bytesRead < 0) {
                    if (!running.get()) break
                    throw IllegalStateException("AudioRecord read error ($bytesRead).")
                }
                if (bytesRead == 0) continue

                if (meterActive) {
                    latestNormalizedLevel = computeStridedLevel(pcmBuffer, bytesRead)
                }

                // Feed PCM into hardware MediaCodec without extra allocations
                var offset = 0
                while (offset < bytesRead && running.get()) {
                    val inputIndex = encoder.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val inputBuf: ByteBuffer = encoder.getInputBuffer(inputIndex) ?: break
                        inputBuf.clear()
                        val rawChunk = minOf(bytesRead - offset, inputBuf.remaining())
                        // Align to whole PCM sample frames
                        val alignedChunk = rawChunk - (rawChunk % bytesPerPcmFrame)
                        if (alignedChunk <= 0) break

                        inputBuf.put(pcmBuffer, offset, alignedChunk)
                        val ptsUs = (totalPcmFramesSubmitted * 1_000_000L) / config.sampleRateHz
                        encoder.queueInputBuffer(inputIndex, 0, alignedChunk, ptsUs, 0)

                        offset += alignedChunk
                        totalPcmFramesSubmitted += (alignedChunk / bytesPerPcmFrame)
                    }
                    drainEncoderOutput(encoder, bufferInfo)
                }

                drainEncoderOutput(encoder, bufferInfo)
            }
        } catch (t: Throwable) {
            if (running.getAndSet(false)) {
                onFatalError(t.message ?: "Recording stopped unexpectedly.")
            }
        } finally {
            latestNormalizedLevel = 0f
            runCatching {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            }
            runCatching { audioRecord.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
        }
    }

    private fun drainEncoderOutput(
        encoder: MediaCodec,
        bufferInfo: MediaCodec.BufferInfo
    ) {
        while (true) {
            val outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 0L)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val csdBuf = encoder.outputFormat.getByteBuffer("csd-0")
                    if (csdBuf != null && csdBuf.remaining() > 0) {
                        val dup = csdBuf.duplicate()
                        val bytes = ByteArray(dup.remaining())
                        dup.get(bytes)
                        codecCsd0 = bytes
                    }
                }
                outputIndex >= 0 -> {
                    try {
                        val outBuf = encoder.getOutputBuffer(outputIndex)
                        if (outBuf != null && bufferInfo.size > 0) {
                            val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (isConfig) {
                                val dup = outBuf.duplicate()
                                dup.position(bufferInfo.offset)
                                dup.limit(bufferInfo.offset + bufferInfo.size)
                                val bytes = ByteArray(bufferInfo.size)
                                dup.get(bytes)
                                codecCsd0 = bytes
                            } else {
                                ringBuffer.appendFrame(
                                    sourceBuffer = outBuf,
                                    offset = bufferInfo.offset,
                                    size = bufferInfo.size,
                                    ptsUs = bufferInfo.presentationTimeUs,
                                    flags = bufferInfo.flags
                                )
                            }
                        }
                    } finally {
                        encoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
                else -> return
            }
        }
    }

    /**
     * Strided 16-bit PCM RMS calculation (samples every 8th sample) to keep UI meter cost negligible.
     */
    private fun computeStridedLevel(pcmBytes: ByteArray, length: Int): Float {
        val sampleCount = length / 2
        if (sampleCount <= 0) return 0f
        var sumSquares = 0.0
        var counted = 0
        var byteIdx = 0
        val strideBytes = 16 // Every 8th 16-bit sample
        while (byteIdx + 1 < length) {
            val low = pcmBytes[byteIdx].toInt() and 0xFF
            val high = pcmBytes[byteIdx + 1].toInt()
            val sample = (high shl 8) or low
            val norm = sample / 32768.0
            sumSquares += norm * norm
            counted += 1
            byteIdx += strideBytes
        }
        if (counted == 0) return 0f
        val rms = sqrt(sumSquares / counted)
        if (rms <= 1e-5) return 0f
        val db = 20.0 * log10(rms)
        // Map [-50 dBFS, 0 dBFS] -> [0f, 1f]
        return (((db + 50.0) / 50.0).toFloat()).coerceIn(0f, 1f)
    }
}
