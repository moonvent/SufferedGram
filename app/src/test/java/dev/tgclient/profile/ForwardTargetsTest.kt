package dev.tgclient.profile

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Test

class ForwardTargetsTest {
    private fun chat(id: Long, date: Int?, list: TdApi.ChatList = TdApi.ChatListMain()) = TdApi.Chat().apply {
        this.id = id
        chatLists = arrayOf(list)
        lastMessage = date?.let { TdApi.Message().apply { this.date = it } }
    }

    private val chats = listOf(chat(1, 10), chat(2, null), chat(3, 40, TdApi.ChatListArchive()), chat(4, 30))

    @Test
    fun archivedChatsAreLeftOutUnlessAllowed() {
        assertEquals(listOf(4L, 1L, 2L), chats.forwardable(archived = false).latestFirst().map { it.id })
        assertEquals(listOf(3L, 4L, 1L, 2L), chats.forwardable(archived = true).latestFirst().map { it.id })
    }
}
