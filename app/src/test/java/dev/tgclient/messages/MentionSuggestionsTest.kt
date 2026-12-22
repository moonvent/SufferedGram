package dev.tgclient.messages

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.tgclient.chats.ChatAvatar
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MentionSuggestionsTest {
    private val named = MentionCandidate(5L, "Anna Lee", "Anna", "anna_lee", ChatAvatar(null, "AL", 0))
    private val unnamed = named.copy(username = null)

    private fun typed(text: String, cursor: Int = text.length) = TextFieldValue(text, TextRange(cursor))

    @Test
    fun suggestsFromTheThirdCharacter() {
        assertNull(typed("@").mentionQuery())
        assertNull(typed("@an").mentionQuery())
        assertEquals(MentionQuery(0, 4, "ann"), typed("@ann").mentionQuery())
        assertEquals(MentionQuery(4, 12, "anna_le"), typed("hey @anna_le").mentionQuery())
        assertEquals(MentionQuery(1, 5, "Анн"), typed("(@Анн").mentionQuery())
    }

    @Test
    fun ignoresMailAddressesFinishedMentionsAndSelections() {
        assertNull(typed("me@example").mentionQuery())
        assertNull(typed("@@anna").mentionQuery())
        assertNull(typed("@anna ").mentionQuery())
        assertNull(typed("anna").mentionQuery())
        assertNull(TextFieldValue("@anna", TextRange(1, 5)).mentionQuery())
    }

    @Test
    fun usernameReplacesTheWholeWord() {
        val input = typed("hi @annxx there", cursor = 7)
        val query = input.mentionQuery()!!
        assertEquals(MentionQuery(3, 9, "ann"), query)
        val result = input.withMention(query, named)
        assertEquals("hi @anna_lee there", result.input.text)
        assertEquals(TextRange(13), result.input.selection)
        assertNull(result.entity)
    }

    @Test
    fun personWithoutUsernameBecomesAnEntityThatFollowsTheText() {
        val input = typed("hi @ann")
        val result = input.withMention(input.mentionQuery()!!, unnamed)
        assertEquals("hi Anna ", result.input.text)
        val text = TdApi.FormattedText(input.text, emptyArray())
            .replacingText(result.input.text).withEntity(result.entity)
            .replacingText("hi Anna  look").withTimecode(84L)
        assertEquals("1:24 hi Anna  look", text.text)
        val entity = text.entities.single()
        assertEquals("Anna", text.text.substring(entity.offset, entity.offset + entity.length))
        assertEquals(5L, (entity.type as TdApi.TextEntityTypeMentionName).userId)
        assertEquals(0, text.replacingText("1:24 hi Ann").entities.size)
    }
}
