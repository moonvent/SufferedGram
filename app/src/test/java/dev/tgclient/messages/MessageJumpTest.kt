package dev.tgclient.messages

import org.junit.Assert.assertEquals
import org.junit.Test

class MessageJumpTest {
    @Test
    fun centersWithinThePaddedViewport() {
        assertEquals(-130f, messageCenterScrollDelta(40, 100, -20, 460), 0f)
        assertEquals(130f, messageCenterScrollDelta(300, 100, -20, 460), 0f)
        assertEquals(0f, messageCenterScrollDelta(170, 100, -20, 460), 0f)
    }

    @Test
    fun centersRowsTallerThanTheViewport() {
        assertEquals(60f, messageCenterScrollDelta(-20, 600, -20, 460), 0f)
    }

    @Test
    fun clampsAtNewestEdgeWithNormalPadding() {
        assertEquals(0f, messageCenterScrollDelta(
            0, 100, -20, 460, firstOffset = 0, beforePadding = 20
        ), 0f)
        assertEquals(-60f, messageCenterScrollDelta(
            40, 100, -20, 460, firstOffset = -60, beforePadding = 20
        ), 0f)
    }

    @Test
    fun clampsAtOldestEdgeWithNormalPadding() {
        assertEquals(10f, messageCenterScrollDelta(
            300, 100, -20, 460, lastEnd = 450, afterPadding = 20
        ), 0f)
        assertEquals(0f, messageCenterScrollDelta(
            340, 100, -20, 460, lastEnd = 440, afterPadding = 20
        ), 0f)
    }

    @Test
    fun putsTheFirstLineAtTheTop() {
        // A short post at the bottom moves up, a post taller than the screen moves down to its first line.
        assertEquals(-340f, messageTopScrollDelta(0, 100, 460, afterPadding = 20), 0f)
        assertEquals(160f, messageTopScrollDelta(0, 600, 460, afterPadding = 20), 0f)
        assertEquals(0f, messageTopScrollDelta(340, 100, 460, afterPadding = 20), 0f)
    }

    @Test
    fun shortFeedStaysAtNewestEdge() {
        assertEquals(0f, messageCenterScrollDelta(
            0, 100, -20, 460, firstOffset = 0, lastEnd = 100, beforePadding = 20, afterPadding = 20
        ), 0f)
    }
}
