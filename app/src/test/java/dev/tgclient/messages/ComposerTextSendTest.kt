package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerTextSendTest {
    private val composer = ComposerState(allowed = true, voiceAllowed = true)
    private val replying = composer.copy(reply = ReplyPreview(MessageRef(1L, 2L), null, "Original message"))

    @Test
    fun emptyAndWhitespaceRepliesSendAPeriod() {
        assertTrue(replying.canSendEmptyReply)
        assertEquals(".", replying.textToSend(""))
        assertEquals(".", replying.textToSend(" \t\n"))
    }

    @Test
    fun blankTextRequiresAReplyTarget() {
        for (state in listOf(composer, replying.copy(reply = replying.reply?.copy(target = null)))) {
            assertFalse(state.canSendEmptyReply)
            assertNull(state.textToSend(""))
            assertNull(state.textToSend(" \t\n"))
        }
    }

    @Test
    fun nonBlankTextIsPreservedWithOrWithoutAReply() {
        val text = "  Hello\n "
        assertEquals(text, composer.textToSend(text))
        assertEquals(text, replying.textToSend(text))
    }

    @Test
    fun voicePermissionAloneDoesNotAllowTextSends() {
        val restricted = replying.copy(allowed = false)
        assertFalse(restricted.canSendEmptyReply)
        assertNull(restricted.textToSend(""))
        assertNull(restricted.textToSend(" \t\n"))
        assertNull(restricted.textToSend("Hello"))
    }

    @Test
    fun editingDoesNotAllowNewTextSends() {
        val editing = replying.copy(edit = MessageEdit(TdApi.Message(), TdApi.FormattedText(), caption = false))
        assertFalse(editing.canSendEmptyReply)
        assertNull(editing.textToSend(""))
        assertNull(editing.textToSend(" \t\n"))
        assertNull(editing.textToSend("Hello"))
    }
}
