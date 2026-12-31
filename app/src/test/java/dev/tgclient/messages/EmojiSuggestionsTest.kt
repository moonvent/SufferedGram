package dev.tgclient.messages

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmojiSuggestionsTest {
    private fun typed(text: String, cursor: Int = text.length) = TextFieldValue(text, TextRange(cursor))

    @Test
    fun suggestsFromTheSecondLetter() {
        assertNull(typed(":").emojiQuery())
        assertNull(typed(":D").emojiQuery())
        assertEquals(EmojiQuery(0, 3, "he"), typed(":he").emojiQuery())
        assertEquals(EmojiQuery(3, 9, "серд"), typed("ну :сердц", cursor = 8).emojiQuery())
        assertEquals(EmojiQuery(1, 11, "thumbs_up"), typed("(:thumbs_up").emojiQuery())
        assertEquals(EmojiQuery(2, 6, "hea"), typed("Hi:hea").emojiQuery())
        assertEquals(EmojiQuery(2, 5, "ok"), typed("\uD83D\uDE00:ok").emojiQuery())
    }

    @Test
    fun ignoresTimesLinksFinishedWordsAndSelections() {
        assertNull(typed("at 12:30").emojiQuery())
        assertNull(typed("https://example").emojiQuery())
        assertNull(typed("std::vector").emojiQuery())
        assertNull(typed(": heart").emojiQuery())
        assertNull(typed(":heart ").emojiQuery())
        assertNull(TextFieldValue(":heart", TextRange(1, 6)).emojiQuery())
    }

    @Test
    fun emojiReplacesTheWholeWord() {
        val input = typed("I :heaxx you", cursor = 6)
        val result = input.withEmoji(input.emojiQuery()!!, "\u2764\ufe0f")
        assertEquals("I \u2764\ufe0f you", result.text)
        assertEquals(TextRange(4), result.selection)
    }

    @Test
    fun closestKeywordsComeFirst() {
        assertEquals(
            listOf("heart", "hearts", "heart eyes"), closestKeywords(listOf("heart eyes", "hearts", "heart", "heart"))
        )
    }
}
