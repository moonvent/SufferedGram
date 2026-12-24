package dev.tgclient.messages

import dev.tgclient.R
import dev.tgclient.td.TdException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/** The buttons that go to the next unread reaction or mention. [viewing] holds messages whose read receipt is on its way. */
internal class UnreadJumps(
    chat: OpenChat,
    private val viewing: Set<Long>,
    private val isJumping: () -> Boolean,
    private val jump: (Long) -> Unit
) : OpenChatPart(chat) {
    /** Null until the chat or an update gave the number. */
    var reactions: Int? = null
    var mentions: Int? = null

    private var mentionJob: Job? = null
    private var reactionJumpJob: Job? = null
    private var markReactionsJob: Job? = null

    fun toReaction() = scope.launch {
        if ((reactions ?: 0) <= 0 || reactionJumpJob?.isActive == true || markReactionsJob?.isActive == true ||
            isJumping()
        ) {
            return@launch
        }
        reactionJumpJob = scope.launch {
            try {
                var oldest: Long? = null
                client.forEachUnreadReactionMessage(chatId) { message ->
                    val unread = timeline[message.id]?.unreadReactions?.isNotEmpty() ?: true
                    if (unread && message.id !in deleted && message.id !in viewing) {
                        oldest = minOf(oldest ?: message.id, message.id)
                    }
                }

                val target = oldest
                if ((reactions ?: 0) > 0 && target != null &&
                    target !in deleted && target !in viewing &&
                    timeline[target]?.unreadReactions?.isEmpty() != true
                ) jump(target)
            } catch (_: TdException) {
                report(R.string.unread_reactions_error)
            }
        }
    }

    fun markReactionsRead() = scope.launch {
        if (markReactionsJob?.isActive == true) return@launch
        reactionJumpJob?.cancel()
        markReactionsJob = scope.launch {
            try {
                client.send(TdApi.ReadAllChatReactions(chatId))
            } catch (_: TdException) {
                report(R.string.unread_reactions_mark_error)
            }
        }
    }

    fun toMention() = scope.launch {
        if ((mentions ?: 0) <= 0 || mentionJob?.isActive == true || isJumping()) return@launch
        mentionJob = scope.launch {
            try {
                client.oldestUnreadMention(chatId) { it.id !in deleted && it.id !in viewing }?.let { jump(it) }
            } catch (_: TdException) {
                report(R.string.unread_mentions_error)
            }
        }
    }

    fun markMentionsRead() = scope.launch {
        mentionJob?.cancel()
        mentionJob = scope.launch {
            try {
                client.send(TdApi.ReadAllChatMentions(chatId))
            } catch (_: TdException) {
                report(R.string.unread_mentions_mark_error)
            }
        }
    }
}
