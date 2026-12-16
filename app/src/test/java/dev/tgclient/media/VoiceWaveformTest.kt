package dev.tgclient.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceWaveformTest {
    @Test
    fun roundTripOneHundredSamples() {
        val samples = IntArray(100) { (it * 13 + 7) % 32 }
        val packed = VoiceWaveform.encode(samples)
        assertEquals(63, packed.size)
        assertArrayEquals(samples, VoiceWaveform.decode(packed))
    }

    @Test
    fun packsLittleEndianAcrossByteBoundaries() {
        val packed = byteArrayOf(0x41, 0x0c, 0x52, 0xcc.toByte(), 0x41)
        val samples = IntArray(8) { it + 1 }
        assertArrayEquals(packed, VoiceWaveform.encode(samples))
        assertArrayEquals(samples, VoiceWaveform.decode(packed))
    }

    @Test
    fun recordingWaveformNormalizesToItsPeak() {
        val decoded = VoiceWaveform.decode(VoiceWaveform.fromAmplitudes(intArrayOf(0, 100, 200)))
        assertEquals(100, decoded.size)
        assertEquals(0, decoded.first())
        assertEquals(16, decoded[50])
        assertEquals(31, decoded.last())
        assertArrayEquals(IntArray(100), VoiceWaveform.decode(VoiceWaveform.fromAmplitudes(intArrayOf())))
    }
}
