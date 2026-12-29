package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFormattingTest {
    private fun plain(text: String) = TdApi.FormattedText(text, emptyArray())

    private fun TdApi.FormattedText.shown() = entities.map { "${it.type.javaClass.simpleName.removePrefix("TextEntityType")} ${it.offset}+${it.length}" }

    @Test
    fun formatsTheWordsWithoutTheSpacesAroundThem() {
        val bold = plain("one two three").toggleFormat(TextFormat.Bold, 3, 8)
        assertEquals(listOf("Bold 4+3"), bold.shown())
        assertTrue(bold.hasFormat(TextFormat.Bold, 3, 8))
        assertFalse(bold.hasFormat(TextFormat.Bold, 0, 8))
        val spaces = plain("a   b")
        assertSame(spaces, spaces.toggleFormat(TextFormat.Bold, 1, 4))
    }

    @Test
    fun aSecondTapTakesOnlyTheSelectedPartAway() {
        val text = plain("one two three").toggleFormat(TextFormat.Italic, 0, 13).toggleFormat(TextFormat.Italic, 4, 7)
        assertEquals(listOf("Italic 0+4", "Italic 7+6"), text.shown())
        // A partly formatted selection is completed, and its parts become one.
        assertEquals(listOf("Italic 0+13"), text.toggleFormat(TextFormat.Italic, 2, 9).shown())
    }

    @Test
    fun formatsOverlapButCodeStandsAlone() {
        val both = plain("one two").toggleFormat(TextFormat.Bold, 0, 7).toggleFormat(TextFormat.Underline, 4, 7)
        assertEquals(listOf("Bold 0+7", "Underline 4+3"), both.shown())
        val code = both.toggleFormat(TextFormat.Code, 4, 7)
        assertEquals(listOf("Bold 0+4", "Code 4+3"), code.shown())
        assertEquals(listOf("Bold 0+7"), code.toggleFormat(TextFormat.Bold, 4, 7).shown())
        assertEquals(listOf("Pre 0+3"), plain("a\nb").toggleFormat(TextFormat.Code, 0, 3).shown())
    }

    @Test
    fun aQuoteTakesWholeLines() {
        val text = plain("first\nsecond\nthird")
        val quote = text.toggleFormat(TextFormat.Quote, 8, 9)
        assertEquals(listOf("BlockQuote 6+6"), quote.shown())
        assertTrue(quote.hasFormat(TextFormat.Quote, 7, 8))
        assertEquals(emptyList<String>(), quote.toggleFormat(TextFormat.Quote, 10, 11).shown())
        val all = text.toggleFormat(TextFormat.Quote, 0, 18)
        assertEquals(listOf("BlockQuote 0+6", "BlockQuote 13+5"), all.toggleFormat(TextFormat.Quote, 8, 9).shown())
    }

    @Test
    fun aLinkIsReplacedAndRemoved() {
        val linked = plain("see the site").withLink("https://example.test/", 8, 12)
        assertEquals("https://example.test/", linked.linkIn(9, 10))
        assertNull(linked.linkIn(0, 3))
        val wider = linked.withLink("https://example.org/", 4, 12)
        assertEquals(listOf("TextUrl 4+8"), wider.shown())
        assertEquals("https://example.org/", wider.linkIn(8, 12))
        assertEquals(emptyList<String>(), wider.withLink(null, 5, 6).shown())
    }

    @Test
    fun clearingKeepsWhatIsOutsideTheSelection() {
        val text = plain("one two").toggleFormat(TextFormat.Bold, 0, 7).withLink("https://example.test/", 4, 7)
        assertTrue(text.hasAnyFormat(4, 7))
        assertEquals(listOf("Bold 0+4"), text.clearFormat(4, 7).shown())
        assertFalse(text.clearFormat(4, 7).hasAnyFormat(4, 7))
    }

    @Test
    fun aPersonIsNotDivided() {
        val person = TdApi.TextEntity(0, 9, TdApi.TextEntityTypeMentionName(7))
        val text = TdApi.FormattedText("Alex Reed said", arrayOf(person))
        assertEquals(listOf("MentionName 0+9", "Bold 0+4").toSet(), text.toggleFormat(TextFormat.Bold, 0, 4).shown().toSet())
        assertEquals(listOf("Code 0+4"), text.toggleFormat(TextFormat.Code, 0, 4).shown())
    }
}
