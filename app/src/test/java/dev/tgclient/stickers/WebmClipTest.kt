package dev.tgclient.stickers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebmClipTest {
    private val data = checkNotNull(javaClass.classLoader?.getResourceAsStream("transparent_sticker.webm")).use { it.readBytes() }

    @Test
    fun readsFramesWithTheirAlpha() {
        val clip = checkNotNull(parseWebm(data))
        assertEquals(64 to 64, clip.width to clip.height)
        assertEquals(5, clip.frames.size)
        assertTrue(clip.transparent)
        assertTrue(clip.frames.all { it.alpha != null && it.color.isNotEmpty() })
        assertEquals(listOf(0L, 33L, 67L, 100L, 133L), clip.frames.map { it.timeMs })
        assertTrue(clip.durationMs in 134L..200L)
    }

    @Test
    fun damagedFilesDoNotCrash() {
        for (size in data.indices) parseWebm(data.copyOf(size))
        assertNull(parseWebm(ByteArray(0)))
        assertNull(parseWebm("GIF89a not a clip".toByteArray()))
        assertNotNull(parseWebm(data))
    }

    @Test
    fun coloursArePremultiplied() {
        assertEquals(0xFFFF_FFFF.toInt(), premultiplied(235, 128, 128, 255))
        assertEquals(0xFF00_0000.toInt(), premultiplied(16, 128, 128, 255))
        assertEquals(0x8080_8080.toInt(), premultiplied(235, 128, 128, 128))
        // Red sits in the lowest byte.
        val red = premultiplied(81, 90, 240, 255)
        assertTrue(red and 0xFF > 250 && red shr 8 and 0xFF < 5 && red shr 16 and 0xFF < 5)
    }
}
