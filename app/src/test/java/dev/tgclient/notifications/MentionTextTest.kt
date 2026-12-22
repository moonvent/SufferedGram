package dev.tgclient.notifications

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MentionTextTest {
    private fun text(value: String, vararg entities: TdApi.TextEntity) = TdApi.FormattedText(value, arrayOf(*entities))

    @Test
    fun findsTheUsernameInAnyCase() {
        val message = text("hi @Some_Name!", TdApi.TextEntity(3, 10, TdApi.TextEntityTypeMention()))
        assertTrue(message.mentions(1, listOf("other", "some_name")))
        assertFalse(message.mentions(1, listOf("some")))
        assertFalse(message.mentions(1, emptyList()))
    }

    @Test
    fun findsAMentionWithoutUsername() {
        val message = text("Sam, look", TdApi.TextEntity(0, 3, TdApi.TextEntityTypeMentionName(5)))
        assertTrue(message.mentions(5, emptyList()))
        assertFalse(message.mentions(6, listOf("Sam")))
    }

    @Test
    fun plainTextIsNoMention() = assertFalse(text("some_name").mentions(1, listOf("some_name")))
}
