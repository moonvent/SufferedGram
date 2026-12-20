package dev.tgclient.chats

import org.junit.Assert.assertEquals
import org.junit.Test

class ReactionTextTest {
    @Test
    fun shortTextIsQuotedWhole() {
        assertEquals("See you at 5", ReactionText.quote("See you\nat 5"))
    }

    @Test
    fun longTextIsCutWithAnEllipsis() {
        val quote = ReactionText.quote("a".repeat(39) + " and a lot more words after it")
        assertEquals("a".repeat(39) + "…", quote)
    }

    @Test
    fun cutNeverSplitsAnEmoji() {
        val quote = ReactionText.quote("b".repeat(39) + "😀" + " tail")
        assertEquals("b".repeat(39) + "…", quote)
    }
}
