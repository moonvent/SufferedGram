package dev.tgclient.media

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSeekTest {
    @Test
    fun movesOneSecondInEitherDirection() {
        assertEquals(1_345L, seekPositionBy(2_345L, 10_000L, -1_000L))
        assertEquals(3_345L, seekPositionBy(2_345L, 10_000L, 1_000L))
    }

    @Test
    fun clampsToTheStartAndEnd() {
        assertEquals(0L, seekPositionBy(500L, 10_000L, -1_000L))
        assertEquals(10_000L, seekPositionBy(9_500L, 10_000L, 1_000L))
        assertEquals(9_500L, seekPositionBy(10_500L, 10_000L, -1_000L))
        assertEquals(0L, seekPositionBy(0L, 0L, 1_000L))
    }

    @Test
    fun clampsExtremeDeltasWithoutOverflow() {
        assertEquals(0L, seekPositionBy(2_000L, 10_000L, Long.MIN_VALUE))
        assertEquals(0L, seekPositionBy(-1L, 10_000L, Long.MIN_VALUE))
        assertEquals(10_000L, seekPositionBy(2_000L, 10_000L, Long.MAX_VALUE))
    }
}
