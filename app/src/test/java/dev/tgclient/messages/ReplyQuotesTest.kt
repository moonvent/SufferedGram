package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyQuotesTest {
    private fun text(value: String, vararg entities: TdApi.TextEntity) = TdApi.FormattedText(value, arrayOf(*entities))

    @Test
    fun quoteIsTrimmedAndKeepsItsPlace() {
        val quote = checkNotNull(textQuote(text("One two  three"), 3, 9))
        assertEquals("two", quote.text.text)
        assertEquals(4, quote.position)
        // The handles can be dragged past each other.
        assertEquals("two", textQuote(text("One two  three"), 9, 3)?.text?.text)
    }

    @Test
    fun emptySelectionGivesNoQuote() {
        assertNull(textQuote(text("One two"), 3, 3))
        assertNull(textQuote(text("One   two"), 3, 6))
    }

    @Test
    fun onlyAllowedFormattingIsKeptAndCut() {
        val source = text(
            "bold link 😀",
            TdApi.TextEntity(0, 4, TdApi.TextEntityTypeBold()),
            TdApi.TextEntity(5, 4, TdApi.TextEntityTypeTextUrl("https://example.com")),
            TdApi.TextEntity(10, 2, TdApi.TextEntityTypeCustomEmoji(7))
        )
        val cut = checkNotNull(textQuote(source, 2, 11))
        assertEquals(1, cut.text.entities.size)
        assertTrue(cut.text.entities[0].type is TdApi.TextEntityTypeBold)
        assertEquals(0 to 2, cut.text.entities[0].offset to cut.text.entities[0].length)
        val whole = checkNotNull(textQuote(source, 2, 12))
        assertArrayEquals(intArrayOf(0, 8), whole.text.entities.map { it.offset }.toIntArray())
    }

    @Test
    fun quoteIsFoundNearestToItsPosition() {
        val shown = "yes and yes and yes"
        assertEquals(0..2, findQuote(shown, QuoteRange("yes", 1)))
        assertEquals(8..10, findQuote(shown, QuoteRange("yes", 9)))
        assertEquals(16..18, findQuote(shown, QuoteRange("yes", 400)))
        assertNull(findQuote(shown, QuoteRange("no", 0)))
        assertNull(findQuote(shown, QuoteRange("", 0)))
    }

    @Test
    fun gifsLeaveAlbums() {
        assertEquals(listOf(2, 1, 1, 10, 1), attachmentBatchSizes(listOf(false, false, true, true) + List(11) { false }, true))
        assertEquals(listOf(1), attachmentBatchSizes(listOf(true), true))
        assertEquals(listOf(1, 1), attachmentBatchSizes(listOf(true, false), false))
        assertEquals(listOf(3), attachmentBatchSizes(List(3) { false }, true))
    }
}
