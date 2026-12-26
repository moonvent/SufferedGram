package dev.tgclient.media

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoNoteZoomTest {
    private fun steps(from: Float, widest: Float) = generateSequence(from) { nextZoom(it, widest) }.take(4).toList()

    @Test
    fun `a single lens goes between one and two`() = assertEquals(listOf(1f, 2f, 1f, 2f), steps(1f, 1f))

    @Test
    fun `a wide lens is part of the round`() = assertEquals(listOf(1f, 2f, 0.5f, 1f), steps(1f, 0.5f))

    @Test
    fun `a pinched zoom continues to the next step`() {
        assertEquals(2f, nextZoom(1.4f, 0.5f))
        assertEquals(0.6f, nextZoom(5f, 0.6f))
        assertEquals(1f, nextZoom(0.7f, 0.5f))
    }

    @Test
    fun `a zoom made with fingers goes back smoothly`() {
        assertEquals(4f, zoomOnTheWayBack(4f, 1f, 0f), 0.001f)
        assertEquals(2f, zoomOnTheWayBack(4f, 1f, 1f - kotlin.math.sqrt(0.5f)), 0.001f)
        assertEquals(1f, zoomOnTheWayBack(4f, 1f, 1.2f))
        assertEquals(1f, zoomOnTheWayBack(0.5f, 1f, 1f))
    }
}
