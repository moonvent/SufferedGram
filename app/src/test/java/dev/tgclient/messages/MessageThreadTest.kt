package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageThreadTest {
    @Test
    fun channelFooterOffersFirstCommentOrUsesCommentQuantity() {
        assertEquals(ThreadFooterLabel.LeaveComment, threadFooterLabel(channel = true, count = 0))
        assertEquals(ThreadFooterLabel.Comments, threadFooterLabel(channel = true, count = 1))
        assertEquals(ThreadFooterLabel.Comments, threadFooterLabel(channel = true, count = 2))
    }

    @Test
    fun groupFooterUsesReplyQuantityOnlyWhenThereAreReplies() {
        assertNull(threadFooterLabel(channel = false, count = 0))
        assertEquals(ThreadFooterLabel.Replies, threadFooterLabel(channel = false, count = 1))
        assertEquals(ThreadFooterLabel.Replies, threadFooterLabel(channel = false, count = 2))
    }

    @Test
    fun unreadUsesIncomingReadPosition() {
        val info = TdApi.MessageReplyInfo(3, emptyArray(), 25L, 28L, 28L)
        assertTrue(info.hasUnreadReplies())
        info.lastReadInboxMessageId = 28L
        assertFalse(info.hasUnreadReplies())
        info.replyCount = 0
        info.lastReadInboxMessageId = 0L
        assertFalse(info.hasUnreadReplies())
    }

    @Test
    fun fullMessageUpdatesMustMatchChatAndThreadTopic() {
        val thread = MessageThreadKey(1L, 42L)
        assertTrue(thread.contains(message(1L, TdApi.MessageTopicThread(42L))))
        assertFalse(thread.contains(message(2L, TdApi.MessageTopicThread(42L))))
        assertFalse(thread.contains(message(1L, TdApi.MessageTopicThread(43L))))
        assertFalse(thread.contains(message(1L, TdApi.MessageTopicForum(42))))
        assertFalse(thread.contains(message(1L, null)))
    }

    @Test
    fun idOnlyUpdatesUseTheLoadedRowsAndThreadRoot() {
        val root = message(1L, null).apply { id = 42L }
        val thread = MessageThread(TdApi.MessageThreadInfo(1L, 42L, null, 0, arrayOf(root), null))
        val loaded = setOf(50L, 60L)
        assertTrue(thread.containsUpdate(1L, 42L, loaded::contains))
        assertTrue(thread.containsUpdate(1L, 50L, loaded::contains))
        assertFalse(thread.containsUpdate(1L, 51L, loaded::contains))
        assertFalse(thread.containsUpdate(2L, 50L, loaded::contains))
    }

    private fun message(chatId: Long, topic: TdApi.MessageTopic?) = TdApi.Message().apply {
        this.chatId = chatId
        topicId = topic
    }
}
