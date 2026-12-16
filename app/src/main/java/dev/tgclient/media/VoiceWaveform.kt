package dev.tgclient.media

import androidx.compose.runtime.Immutable

@Immutable
internal class VoiceSamples(packed: ByteArray) {
    private val values = VoiceWaveform.decode(packed)

    fun resample(count: Int): IntArray = VoiceWaveform.resample(values, count)
}

internal object VoiceWaveform {
    private const val bitsPerSample = 5
    private const val maxValue = 31

    fun decode(packed: ByteArray): IntArray = IntArray(packed.size * 8 / bitsPerSample) { index ->
        val bit = index * bitsPerSample
        val byte = bit / 8
        val shift = bit % 8
        val low = (packed[byte].toInt() and 0xff) ushr shift
        val high = if (shift > 3) packed[byte + 1].toInt() shl (8 - shift) else 0
        (low or high) and maxValue
    }

    fun encode(values: IntArray): ByteArray {
        val packed = ByteArray((values.size * bitsPerSample + 7) / 8)
        for ((index, value) in values.withIndex()) {
            require(value in 0..maxValue)
            val bit = index * bitsPerSample
            val byte = bit / 8
            val shift = bit % 8
            packed[byte] = (packed[byte].toInt() or (value shl shift)).toByte()
            if (shift > 3) packed[byte + 1] = (value ushr (8 - shift)).toByte()
        }
        return packed
    }

    fun fromAmplitudes(amplitudes: IntArray): ByteArray {
        val peak = amplitudes.maxOrNull()?.coerceAtLeast(1) ?: 1
        val bars = resample(amplitudes, 100)
        for (index in bars.indices) bars[index] = (bars[index] * maxValue + peak / 2) / peak
        return encode(bars)
    }

    // Preserve peaks when combining samples. Repeat samples when there are fewer samples than bars.
    fun resample(values: IntArray, count: Int): IntArray {
        if (values.isEmpty()) return IntArray(count)
        return IntArray(count) { index ->
            val start = index * values.size / count
            val end = ((index + 1) * values.size / count).coerceAtLeast(start + 1)
            var peak = 0
            for (sample in start until end) peak = maxOf(peak, values[sample])
            peak
        }
    }
}
