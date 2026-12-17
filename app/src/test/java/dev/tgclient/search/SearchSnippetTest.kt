package dev.tgclient.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSnippetTest {
    @Test
    fun excerptIncludesCaseInsensitiveMatchLateInMessage() {
        val text = "Before ".repeat(70) + "Search Phrase " + "after ".repeat(60)
        val snippet = searchSnippet(text, "search phrase")

        assertTrue(snippet.hasEarlierText)
        assertTrue(snippet.hasLaterText)
        assertEquals(listOf("Search Phrase"), snippet.highlights.map { snippet.text.substring(it) })
    }

    @Test
    fun highlightsSeparateTermsWhenThePhraseIsAbsent() {
        val snippet = searchSnippet("One, then TWO, then one again.", "one two")

        assertEquals(listOf("One", "one", "TWO"), snippet.highlights.map { snippet.text.substring(it) })
        assertFalse(snippet.hasEarlierText)
        assertFalse(snippet.hasLaterText)
    }

    @Test
    fun excerptEdgesKeepUnicodeSurrogatePairsTogether() {
        val emoji = String(Character.toChars(0x1F642))
        val text = emoji.repeat(80) + " needle " + emoji.repeat(100)
        val snippet = searchSnippet(text, "needle")
        val endBoundary = searchSnippet("a" + emoji.repeat(80), "missing")

        assertFalse(snippet.text.first().isLowSurrogate())
        assertFalse(endBoundary.text.last().isHighSurrogate())
        assertEquals("needle", snippet.text.substring(snippet.highlights.single()))
    }
}
