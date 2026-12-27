package dev.tgclient.chats

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveKeeperTest {
    private var time = 0L
    private var enabled = true
    private val restored = mutableListOf<Long>()
    private val keeper = ArchiveKeeper({ time }, { enabled }) { restored += it }.apply {
        handle(TdApi.UpdateChatAddedToList(7, TdApi.ChatListArchive()))
    }

    private fun message(id: Long, pending: Boolean) = TdApi.Message().apply {
        this.id = id
        chatId = 7
        if (pending) sendingState = TdApi.MessageSendingStatePending()
    }
    private fun send(id: Long) = keeper.handle(TdApi.UpdateNewMessage(message(id, true)))
    private fun succeed(id: Long) = keeper.handle(TdApi.UpdateMessageSendSucceeded(message(id + 1, false), id))
    private fun unarchive() = keeper.handle(TdApi.UpdateChatAddedToList(7, TdApi.ChatListMain()))

    @Test
    fun ownMessageKeepsTheChatArchived() {
        send(1)
        unarchive()
        succeed(1)
        time += 5_000
        unarchive()
        assertEquals(listOf(7L, 7L), restored)
    }

    @Test
    fun otherReasonsToLeaveTheArchiveStay() {
        keeper.handle(TdApi.UpdateNewMessage(message(1, false)))
        unarchive()
        assertEquals(emptyList<Long>(), restored)
    }

    @Test
    fun theUserCanTakeItOutRightAfterWriting() {
        send(1)
        succeed(1)
        keeper.release(7)
        unarchive()
        assertEquals(emptyList<Long>(), restored)
    }

    @Test
    fun itEndsAfterAWhileAfterAFailureAndWhenSwitchedOff() {
        send(1)
        keeper.handle(TdApi.UpdateMessageSendFailed(message(1, false), 1, TdApi.Error(400, "")))
        unarchive()
        keeper.handle(TdApi.UpdateChatAddedToList(7, TdApi.ChatListArchive()))
        send(2)
        succeed(2)
        time += 60_000
        unarchive()
        keeper.handle(TdApi.UpdateChatAddedToList(7, TdApi.ChatListArchive()))
        enabled = false
        send(3)
        unarchive()
        assertEquals(emptyList<Long>(), restored)
    }
}
