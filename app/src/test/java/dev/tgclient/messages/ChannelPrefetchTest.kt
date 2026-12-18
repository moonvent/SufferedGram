package dev.tgclient.messages

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelPrefetchTest {
    @Test
    fun includesTwoRowsOnEitherSideOfTheViewport() {
        assertEquals(8..16, channelPrefetchRange(rowCount = 50, first = 10, last = 14))
    }

    @Test
    fun staysWithinTheLoadedRows() {
        assertEquals(0..5, channelPrefetchRange(rowCount = 10, first = 0, last = 3))
        assertEquals(5..9, channelPrefetchRange(rowCount = 10, first = 7, last = 9))
    }

    @Test
    fun ignoresEmptyOrStaleViewports() {
        assertEquals(IntRange.EMPTY, channelPrefetchRange(rowCount = 0, first = 0, last = 0))
        assertEquals(IntRange.EMPTY, channelPrefetchRange(rowCount = 10, first = 10, last = 12))
        assertEquals(IntRange.EMPTY, channelPrefetchRange(rowCount = 10, first = 4, last = 3))
    }
}
