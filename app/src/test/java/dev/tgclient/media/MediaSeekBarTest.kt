package dev.tgclient.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaSeekBarTest {
    @Test
    fun `the thumb reaches both ends of the bar`() {
        assertEquals(0f, seekFraction(5f, 210f, 5f))
        assertEquals(0.5f, seekFraction(105f, 210f, 5f))
        assertEquals(1f, seekFraction(205f, 210f, 5f))
    }

    @Test
    fun `a finger outside the bar stays within it`() {
        assertEquals(0f, seekFraction(-40f, 210f, 5f))
        assertEquals(1f, seekFraction(400f, 210f, 5f))
        assertEquals(0f, seekFraction(0f, 0f, 5f))
    }
}
