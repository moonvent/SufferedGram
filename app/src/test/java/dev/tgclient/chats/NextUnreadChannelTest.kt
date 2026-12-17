package dev.tgclient.chats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextUnreadChannelTest {
    private fun row(id: Long, unreadChannel: Boolean) =
        ChatRow(id, "", "", "", ChatAvatar(null, "", 0), "1", false, false, false, false, unreadChannel)

    @Test
    fun followsTheCurrentListOrderAndWrapsPastTheEnd() {
        val rows = listOf(row(1, true), row(2, false), row(3, true), row(4, true))
        assertEquals(3L, rows.nextUnreadChannel(1)?.id)
        assertEquals(4L, rows.nextUnreadChannel(3)?.id)
        assertEquals(1L, rows.nextUnreadChannel(4)?.id)
        assertEquals(1L, rows.nextUnreadChannel(5)?.id)
    }

    @Test
    fun excludesTheCurrentChannelAndUnreadNonChannels() {
        assertNull(listOf(row(1, true), row(2, false)).nextUnreadChannel(1))
    }
}
