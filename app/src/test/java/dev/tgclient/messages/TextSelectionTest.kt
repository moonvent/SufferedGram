package dev.tgclient.messages

import androidx.compose.ui.text.AnnotatedString
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextSelectionTest {
    private val first = TextBlock(AnnotatedString("See docs (https://example.test/) now"), false, messageId = 7,
        added = persistentListOf(TextSpan(8, 32)))
    private val second = TextBlock(AnnotatedString("let x = 1"), true, start = 13, messageId = 7)
    private val text = SelectableText(listOf(first, second))

    @Test
    fun copiesAcrossBlocksWithoutTheAddedAddress() {
        assertEquals("See docs now", text.copy(0, 36))
        assertEquals("now\nlet", text.copy(33, 40))
        assertEquals("https://example.test/", text.copy(10, 31))
    }

    @Test
    fun aQuoteCountsInTheMessagesOwnText() {
        assertEquals(SourcePart(7, 4, 16), text.source(4, 40))
        assertNull(text.source(5, 5))
    }
}
