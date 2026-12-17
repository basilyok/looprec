package com.basilyok.looprec.audio

/**
 * ISO/IEC 14496-3 AudioSpecificConfig (csd-0) builder for AAC-LC (AudioObjectType = 2).
 *
 * Bit layout (16 bits):
 * - 5 bits: audioObjectType (2 = AAC-LC)
 * - 4 bits: samplingFrequencyIndex
 * - 4 bits: channelConfiguration
 * - 3 bits: GASpecificConfig (frameLengthFlag=0, dependsOnCoreCoder=0, extensionFlag=0)
 */
object AacSpecificConfig {

    private val SAMPLE_RATE_INDEX = mapOf(
        96_000 to 0,
        88_200 to 1,
        64_000 to 2,
        48_000 to 3,
        44_100 to 4,
        32_000 to 5,
        24_000 to 6,
        22_050 to 7,
        16_000 to 8,
        12_000 to 9,
        11_025 to 10,
        8_000 to 11,
        7_350 to 12
    )

    fun createAacLcCsd0(sampleRateHz: Int, channelCount: Int): ByteArray {
        val freqIndex = SAMPLE_RATE_INDEX[sampleRateHz]
            ?: nearestFrequencyIndex(sampleRateHz)
        val chanConfig = channelCount.coerceIn(1, 7)
        val audioObjectType = 2 // AAC-LC
        val config = ((audioObjectType and 0x1F) shl 11) or
            ((freqIndex and 0x0F) shl 7) or
            ((chanConfig and 0x0F) shl 3)
        return byteArrayOf(
            ((config ushr 8) and 0xFF).toByte(),
            (config and 0xFF).toByte()
        )
    }

    private fun nearestFrequencyIndex(sampleRateHz: Int): Int {
        return SAMPLE_RATE_INDEX.entries
            .minByOrNull { kotlin.math.abs(it.key - sampleRateHz) }
            ?.value ?: 4 // Default 44.1 kHz
    }
}
