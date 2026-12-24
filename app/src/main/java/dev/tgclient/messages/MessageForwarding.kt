package dev.tgclient.messages

import dev.tgclient.stars.messagePrice
import dev.tgclient.td.TdException
import kotlinx.coroutines.flow.map
import org.drinkless.tdlib.TdApi

/** Forwards messages of this chat to others. */
internal class MessageForwarding(
    chat: OpenChat,
    private val payments: PaidMessages,
    private val remember: (TdApi.Message, SendMode) -> Unit
) : OpenChatPart(chat) {

    suspend fun prepare(ids: List<Long>): ForwardRequest? = onSession {
        var canCopy = true
        for (id in ids) {
            if (id in deleted) return@onSession null
            val properties = client.send(TdApi.GetMessageProperties(chatId, id))
            if (!properties.canBeForwarded) return@onSession null
            canCopy = canCopy && properties.canBeCopied
        }
        ForwardRequest(ids.distinct().sorted(), canCopy)
    }

    suspend fun forward(
        request: ForwardRequest,
        targets: Set<Long>,
        hideSender: Boolean,
        silent: Boolean,
        comment: String,
        alreadyCommented: Set<Long>
    ): ForwardResult? = onSession {
        var sent = 0
        val commented = alreadyCommented.toMutableSet()
        val mode = SendMode(silent = silent)
        val prices = targets.associateWith { client.messagePrice(it) }
        val paid = prices.filterValues { it > 0L }.map { (target, price) ->
            price to request.ids.size + if (comment.isNotBlank() && target !in commented) 1 else 0
        }
        if (paid.isNotEmpty() && !payments.approveTotal(paid.sumOf { (price, count) -> price * count }, paid.sumOf { it.second })
        ) return@onSession null
        for (target in targets) {
            val price = prices.getValue(target)
            var sentToTarget = false
            if (comment.isNotBlank() && target !in commented) {
                try {
                    val message = client.send(TdApi.SendMessage(
                        target, null, null, mode.options(stars = price), null, TdApi.InputMessageText(plainText(comment), null, false)
                    ))
                    if (message.sendingState is TdApi.MessageSendingStateFailed) continue
                    remember(message, mode)
                    commented.add(target)
                    sentToTarget = true
                } catch (_: TdException) {
                    continue
                }
            }
            for (ids in request.ids.chunked(100)) {
                try {
                    val result = client.send(
                        TdApi.ForwardMessages(target, null, chatId, ids.toLongArray(), mode.options(stars = price * ids.size), hideSender, false)
                    )
                    for (message in result.messages) {
                        if (message == null || message.sendingState is TdApi.MessageSendingStateFailed) continue
                        remember(message, mode)
                        sent++
                        sentToTarget = true
                    }
                } catch (_: TdException) {
                    // A rejected destination must not stop forwarding to the other selected chats.
                    break
                }
            }
            if (sentToTarget && target != chatId) {
                try {
                    if (client.send(TdApi.GetChat(target)).isMarkedAsUnread) {
                        client.send(TdApi.ToggleChatIsMarkedAsUnread(target, false))
                    }
                } catch (_: TdException) {
                    // Forwarding succeeded even if the manual unread flag could not be cleared.
                }
            }
        }
        ForwardResult(sent, request.ids.size * targets.size, commented)
    }
}
