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
}
