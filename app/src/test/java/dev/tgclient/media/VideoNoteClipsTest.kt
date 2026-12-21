package dev.tgclient.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoNoteClipsTest {
    @Test
    fun shortRecordingsAvoidConversionWhenAlreadySquare() {
        assertTrue(videoNoteClips(999L).isEmpty())
        assertEquals(listOf(null), videoNoteClips(60_000L))
    }

    @Test
    fun longRecordingsKeepEveryIntervalIncludingShortTails() {
        for (duration in listOf(60_001L, 65_000L, 119_001L, 200_000L)) {
            val clips = videoNoteClips(duration).filterNotNull()
            assertTrue(clips.size > 1)
            assertEquals(0L, clips.first().first)
            assertEquals(duration, clips.last().second)
            clips.zipWithNext().forEach { (before, after) -> assertEquals(before.second, after.first) }
            assertTrue(clips.all { (start, end) -> end - start in 1000L..59_500L })
        }
    }
}
