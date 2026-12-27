package dev.tgclient.chats

import org.drinkless.tdlib.TdApi

private const val SETTLING_MILLIS = 60_000L

/**
 * Keeps a chat in the archive when the user writes to it. The server takes such a chat out by itself, and says so
 * at any moment around the confirmation of the message, so [restore] puts it back when that happens.
 */
internal class ArchiveKeeper(private val now: () -> Long, private val enabled: () -> Boolean, private val restore: (Long) -> Unit) {
    private val archived = mutableSetOf<Long>()
    private val sending = mutableMapOf<Long, MutableSet<Long>>()
    private val settlingUntil = mutableMapOf<Long, Long>()

    fun handle(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateNewChat -> if (update.chat.chatLists.orEmpty().any { it is TdApi.ChatListArchive }) archived += update.chat.id
            is TdApi.UpdateChatAddedToList -> when (update.chatList) {
                is TdApi.ChatListArchive -> archived += update.chatId
                is TdApi.ChatListMain -> leftArchive(update.chatId)
            }
            is TdApi.UpdateNewMessage -> {
                val message = update.message
                if (message.chatId in archived && message.sendingState is TdApi.MessageSendingStatePending && message.schedulingState == null) {
                    sending.getOrPut(message.chatId, ::mutableSetOf) += message.id
                }
            }
            is TdApi.UpdateMessageSendSucceeded -> {
                val chatId = update.message.chatId
                sent(chatId, update.oldMessageId)
                // Also a message that was waiting since before the app was started.
                if (chatId in archived && update.message.schedulingState == null) settlingUntil[chatId] = now() + SETTLING_MILLIS
            }
            is TdApi.UpdateMessageSendFailed -> sent(update.message.chatId, update.oldMessageId)
            is TdApi.UpdateDeleteMessages -> update.messageIds.forEach { sent(update.chatId, it) }
        }
    }

    /** The user takes the chat out of the archive. */
    fun release(chatId: Long) {
        archived -= chatId
        sending -= chatId
        settlingUntil -= chatId
    }

    fun clear() {
        archived.clear()
        sending.clear()
        settlingUntil.clear()
    }

    private fun leftArchive(chatId: Long) {
        if (chatId !in archived) return
        if (enabled() && (chatId in sending || now() < (settlingUntil[chatId] ?: 0))) restore(chatId) else release(chatId)
    }

    private fun sent(chatId: Long, messageId: Long) {
        val waiting = sending[chatId] ?: return
        waiting -= messageId
        if (waiting.isEmpty()) sending -= chatId
    }
}
