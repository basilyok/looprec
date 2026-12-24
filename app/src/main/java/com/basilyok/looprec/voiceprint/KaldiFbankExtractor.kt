package com.basilyok.looprec.voiceprint

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin implementation of Kaldi's 80-bin log-mel filterbank feature extractor
 * matching `3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx`:
 * - 16 kHz mono PCM float32
 * - 25 ms frame (400 samples), 10 ms hop (160 samples)
 * - per-frame DC mean removal + pre-emphasis (0.97)
 * - Povey window (0.5 - 0.5*cos(2πn/(N-1)))^0.85
 * - 512-point radix-2 FFT power spectrum
 * - 80 triangular mel bins spanning 20 Hz .. 8000 Hz
 * - natural log energies + per-bin CMN mean subtraction across frames
 */
object KaldiFbankExtractor {

    const val SAMPLE_RATE_HZ = 16_000
    const val NUM_MEL_BINS = 80
    private const val FRAME_LENGTH = 400
    private const val FRAME_SHIFT = 160
    private const val FFT_SIZE = 512
    private const val PRE_EMPHASIS = 0.97f
    private const val LOW_FREQ_HZ = 20.0
    private const val HIGH_FREQ_HZ = 8_000.0
    private const val ENERGY_FLOOR = 1e-10

    private val poveyWindow: FloatArray by lazy {
        FloatArray(FRAME_LENGTH) { n ->
            val hann = 0.5 - 0.5 * cos((2.0 * PI * n) / (FRAME_LENGTH - 1))
            hann.pow(0.85).toFloat()
        }
    }

    private val melFilterbank: Array<FloatArray> by lazy {
        buildMelFilterbank(
            numBins = NUM_MEL_BINS,
            fftSize = FFT_SIZE,
            sampleRate = SAMPLE_RATE_HZ,
            lowFreqHz = LOW_FREQ_HZ,
            highFreqHz = HIGH_FREQ_HZ
        )
    }

    private val fftBins = FFT_SIZE / 2 + 1

    /**
     * Returns `[numFrames][80]` CMN-normalized log-mel filterbank features.
     */
    fun extract(samples: FloatArray): Array<FloatArray> {
        if (samples.size < FRAME_LENGTH) return emptyArray()
        val numFrames = 1 + (samples.size - FRAME_LENGTH) / FRAME_SHIFT
        val features = Array(numFrames) { FloatArray(NUM_MEL_BINS) }

        val frame = FloatArray(FRAME_LENGTH)
        val real = DoubleArray(FFT_SIZE)
        val imag = DoubleArray(FFT_SIZE)
        val power = DoubleArray(fftBins)
        val binMeans = DoubleArray(NUM_MEL_BINS)

        for (f in 0 until numFrames) {
            val offset = f * FRAME_SHIFT

            // 1. Copy + DC offset removal
            var mean = 0.0
            for (i in 0 until FRAME_LENGTH) {
                mean += samples[offset + i]
            }
            mean /= FRAME_LENGTH
            for (i in 0 until FRAME_LENGTH) {
                frame[i] = (samples[offset + i] - mean).toFloat()
            }

            // 2. Pre-emphasis (first sample follows Kaldi edge replication)
            for (i in FRAME_LENGTH - 1 downTo 1) {
                frame[i] = frame[i] - PRE_EMPHASIS * frame[i - 1]
            }
            frame[0] = frame[0] * (1f - PRE_EMPHASIS)

            // 3. Povey window + zero-pad to 512
            for (i in 0 until FRAME_LENGTH) {
                real[i] = (frame[i] * poveyWindow[i]).toDouble()
                imag[i] = 0.0
            }
            for (i in FRAME_LENGTH until FFT_SIZE) {
                real[i] = 0.0
                imag[i] = 0.0
            }

            // 4. In-place radix-2 FFT & power spectrum
            fft(real, imag)
            for (k in 0 until fftBins) {
                power[k] = real[k] * real[k] + imag[k] * imag[k]
            }

            // 5. Triangular mel filterbank + log
            val out = features[f]
            for (m in 0 until NUM_MEL_BINS) {
                val weights = melFilterbank[m]
                var energy = 0.0
                for (k in 0 until fftBins) {
                    val w = weights[k]
                    if (w != 0f) energy += w * power[k]
                }
                val logEnergy = ln(maxOf(energy, ENERGY_FLOOR)).toFloat()
                out[m] = logEnergy
                binMeans[m] += logEnergy.toDouble()
            }
        }

        // 6. Per-bin Cepstral Mean Normalization (subtract clip mean per mel bin)
        for (m in 0 until NUM_MEL_BINS) {
            val meanVal = (binMeans[m] / numFrames).toFloat()
            for (f in 0 until numFrames) {
                features[f][m] -= meanVal
            }
        }

        return features
    }

    fun l2Normalize(vector: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vector) sumSq += v.toDouble() * v.toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-8f) return vector.copyOf()
        return FloatArray(vector.size) { vector[it] / norm }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var normASq = 0.0
        var normBSq = 0.0
        for (i in a.indices) {
            dot += a[i].toDouble() * b[i].toDouble()
            normASq += a[i].toDouble() * a[i].toDouble()
            normBSq += b[i].toDouble() * b[i].toDouble()
        }
        val denom = sqrt(normASq) * sqrt(normBSq)
        return if (denom <= 1e-12) 0f else (dot / denom).toFloat()
    }

    private fun hzToMel(hz: Double): Double = 1127.0 * ln(1.0 + hz / 700.0)

    private fun buildMelFilterbank(
        numBins: Int,
        fftSize: Int,
        sampleRate: Int,
        lowFreqHz: Double,
        highFreqHz: Double
    ): Array<FloatArray> {
        val bins = fftSize / 2 + 1
        val lowMel = hzToMel(lowFreqHz)
        val highMel = hzToMel(highFreqHz)
        val melDelta = (highMel - lowMel) / (numBins + 1)
        val fftFreqStep = sampleRate.toDouble() / fftSize

        return Array(numBins) { m ->
            val leftMel = lowMel + m * melDelta
            val centerMel = lowMel + (m + 1) * melDelta
            val rightMel = lowMel + (m + 2) * melDelta
            FloatArray(bins) { k ->
                val mel = hzToMel(k * fftFreqStep)
                when {
                    mel <= leftMel || mel >= rightMel -> 0f
                    mel <= centerMel -> ((mel - leftMel) / (centerMel - leftMel)).toFloat()
                    else -> ((rightMel - mel) / (rightMel - centerMel)).toFloat()
                }
            }
        }
    }

    /**
     * In-place Cooley-Tukey radix-2 FFT. [real].size must be a power of 2.
     */
    private fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val angle = -2.0 * PI / len
            val wLenR = cos(angle)
            val wLenI = sin(angle)
            var i = 0
            while (i < n) {
                var wr = 1.0
                var wi = 0.0
                val half = len shr 1
                for (k in 0 until half) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + half] * wr - imag[i + k + half] * wi
                    val vI = real[i + k + half] * wi + imag[i + k + half] * wr
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + half] = uR - vR
                    imag[i + k + half] = uI - vI
                    val nextWr = wr * wLenR - wi * wLenI
                    wi = wr * wLenI + wi * wLenR
                    wr = nextWr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
