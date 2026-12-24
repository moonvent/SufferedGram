package dev.tgclient.messages

import dev.tgclient.td.TdException
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/** Finds the messages that others reply to when the feed does not hold them. */
internal class ReplySources(chat: OpenChat, private val onLoaded: () -> Unit) : OpenChatPart(chat) {

    private val requested = HashSet<MessageRef>()
    private val missing = HashSet<MessageRef>()
    private val loaded = HashMap<MessageRef, ReplySource>()

    fun request(message: TdApi.Message) {
        val reply = message.replyTo as? TdApi.MessageReplyToMessage ?: return
        if (reply.messageId == 0L || reply.chatId == 0L || reply.content != null && reply.origin != null) return
        request(MessageRef(reply.chatId, reply.messageId), message.id)
    }

    fun request(target: MessageRef, replyingMessage: Long? = null) {
        if (target.chatId == chatId && timeline.contains(target.id)) return
        if (!requested.add(target)) return
        scope.launch {
            try {
                val original = client.send(TdApi.GetMessage(target.chatId, target.id))
                loaded[target] = chat.formatting.source(original)
            } catch (_: TdException) {
                if (replyingMessage != null) {
                    try {
                        val original = client.send(TdApi.GetRepliedMessage(chatId, replyingMessage))
                        loaded[target] = chat.formatting.source(original)
                    } catch (_: TdException) {
                        // Quotes or embedded content remain available when the original cannot be fetched.
                    }
                }
            }
            if (target !in loaded) missing += target
            timeline.invalidateReply(target)
            onLoaded()
            publish()
        }
    }

    fun find(target: MessageRef): ReplySource? =
        if (target.chatId == chatId && target.id in deleted) null
        else (if (target.chatId == chatId) timeline[target.id]?.replySource() else null) ?: loaded[target]

    fun isUnavailable(target: MessageRef): Boolean =
        target.chatId == chatId && target.id in deleted || target in missing
}
