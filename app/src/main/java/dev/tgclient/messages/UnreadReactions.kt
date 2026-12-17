package dev.tgclient.messages

import dev.tgclient.td.TdClient
import org.drinkless.tdlib.TdApi

internal data class UnreadReactionKey(val sender: SenderKey?, val type: Reaction?)

internal fun TdApi.UnreadReaction.key() = UnreadReactionKey(senderId.senderKey(), type.toReaction())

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
