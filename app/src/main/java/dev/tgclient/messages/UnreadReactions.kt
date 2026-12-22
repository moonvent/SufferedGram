package dev.tgclient.messages

import dev.tgclient.td.TdClient
import org.drinkless.tdlib.TdApi

internal data class UnreadReactionKey(val sender: SenderKey?, val type: Reaction?)

internal fun TdApi.UnreadReaction.key() = UnreadReactionKey(senderId.senderKey(), type.toReaction())

/** The oldest message with an unread mention of the user or an unread reply to them, or null. */
internal suspend fun TdClient.oldestUnreadMention(chatId: Long, usable: (TdApi.Message) -> Boolean): Long? {
    var oldest: Long? = null
    var cursor = 0L
    do {
        val page = send(TdApi.SearchChatMessages(
            chatId, null, "", null, cursor, 0, 100, TdApi.SearchMessagesFilterUnreadMention()
        ))
        for (message in page.messages) if (usable(message)) oldest = minOf(oldest ?: message.id, message.id)
        val next = page.nextFromMessageId
        if (next == 0L || (cursor != 0L && next >= cursor)) return oldest
        cursor = next
    } while (true)
}

internal suspend fun TdClient.forEachUnreadReactionMessage(chatId: Long, visit: (TdApi.Message) -> Unit) {
    var cursor = 0L
    do {
        val page = send(TdApi.SearchChatMessages(
            chatId, null, "", null, cursor, 0, 100, TdApi.SearchMessagesFilterUnreadReaction()
        ))
        for (message in page.messages) {
            if (!message.unreadReactions.isNullOrEmpty()) visit(message)
        }
        val next = page.nextFromMessageId
        if (next == 0L || (cursor != 0L && next >= cursor)) return
        cursor = next
    } while (true)
}
