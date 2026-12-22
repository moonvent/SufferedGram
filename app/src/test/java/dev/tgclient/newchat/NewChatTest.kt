package dev.tgclient.newchat

import dev.tgclient.messages.MENTION
import dev.tgclient.messages.MessageMention
import dev.tgclient.messages.formatMessageText
import dev.tgclient.ui.overflowStart
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NewChatTest {
    @Test
    fun linksAreReducedToTheUsername() {
        assertEquals("demo_channel", linkName(" https://t.me/demo_channel "))
        assertEquals("demo", linkName("@de mo!"))
        assertEquals(32, linkName("a".repeat(40)).length)
    }

    @Test
    fun overflowCountsCodePoints() {
        assertNull(overflowStart("abc", 3))
        assertEquals(3, overflowStart("abcdef", 3))
        // An emoji is one character for the server and two for Kotlin.
        assertNull(overflowStart("😀😀", 2))
        assertEquals(4, overflowStart("😀😀a", 2))
    }

    @Test
    fun mentionsKeepTheirTargets() {
        val text = TdApi.FormattedText(
            "@demo_channel and Alex", arrayOf(
                TdApi.TextEntity(0, 13, TdApi.TextEntityTypeMention()),
                TdApi.TextEntity(18, 4, TdApi.TextEntityTypeMentionName(42L))
            )
        )
        val display = formatMessageText(text, '*', emptySet()) {}.single().text
        val targets = display.getStringAnnotations(MENTION, 0, display.length).map { MessageMention.decode(it.item) }
        assertEquals(listOf(MessageMention.Username("demo_channel"), MessageMention.UserId(42L)), targets)
    }
}
