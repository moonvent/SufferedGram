package dev.tgclient.messages

import android.content.Context
import androidx.compose.runtime.Immutable
import dev.tgclient.R
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.chatInitials
import dev.tgclient.files.FileRepository
import kotlinx.collections.immutable.ImmutableList
import org.drinkless.tdlib.TdApi

internal data class MessageThreadKey(val chatId: Long, val id: Long) {
    fun contains(message: TdApi.Message): Boolean =
        contains(message.chatId, (message.topicId as? TdApi.MessageTopicThread)?.messageThreadId)

    fun contains(chatId: Long, threadId: Long?): Boolean = this.chatId == chatId && id == threadId
}

internal class MessageThread(val info: TdApi.MessageThreadInfo, val subtitle: String = "") {
    val key = MessageThreadKey(info.chatId, info.messageThreadId)
    val topic = TdApi.MessageTopicThread(key.id)
    val roots = info.messages.filter { it.chatId == key.chatId }
    val rootIds = roots.mapTo(HashSet()) { it.id }

    fun containsUpdate(chatId: Long, messageId: Long, isLoaded: (Long) -> Boolean): Boolean =
        chatId == key.chatId && (messageId in rootIds || isLoaded(messageId))
}

internal enum class ThreadFooterLabel { LeaveComment, Comments, Replies }

internal fun threadFooterLabel(channel: Boolean, count: Int): ThreadFooterLabel? = when {
    count < 0 -> null
    channel && count == 0 -> ThreadFooterLabel.LeaveComment
    channel -> ThreadFooterLabel.Comments
    count > 0 -> ThreadFooterLabel.Replies
    else -> null
}

internal fun TdApi.MessageReplyInfo.hasUnreadReplies(): Boolean =
    replyCount > 0 && lastMessageId > lastReadInboxMessageId

@Immutable
internal data class ThreadFooter(
    val messageId: Long,
    val label: ThreadFooterLabel,
    val count: Int,
    val unread: Boolean,
    val avatars: ImmutableList<ChatAvatar>
)

internal class CommenterAvatars(
    private val context: Context,
    private val files: FileRepository
) {
    private data class Entry(val name: String, val photo: TdApi.File?)
    private val entries = object : LinkedHashMap<SenderKey, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SenderKey, Entry>): Boolean = size > 4096
    }
    private val unknownUser = context.getString(R.string.user_unknown)
    private val unknownSender = context.getString(R.string.sender_unknown)

    fun handle(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateUser -> {
                val user = update.user
                entries[SenderKey(user.id, true)] = Entry(
                    "${user.firstName} ${user.lastName}".trim().ifBlank { unknownUser }, user.profilePhoto?.small
                )
            }
            is TdApi.UpdateNewChat -> {
                val chat = update.chat
                entries[SenderKey(chat.id, false)] = Entry(chat.title, chat.photo?.small)
            }
            is TdApi.UpdateChatTitle -> {
                val key = SenderKey(update.chatId, false)
                entries[key]?.let { entries[key] = it.copy(name = update.title) }
            }
            is TdApi.UpdateChatPhoto -> {
                val key = SenderKey(update.chatId, false)
                entries[key]?.let { entries[key] = it.copy(photo = update.photo?.small) }
            }
            is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                is TdApi.AuthorizationStateLoggingOut, is TdApi.AuthorizationStateClosed -> entries.clear()
            }
        }
    }

    fun chatTitle(chatId: Long): String? = entries[SenderKey(chatId, false)]?.name

    fun avatar(sender: TdApi.MessageSender): ChatAvatar? {
        val key = sender.senderKey() ?: return null
        val cached = entries[key]
        cached?.photo?.let(files::track)
        val name = cached?.name ?: if (key.user) unknownUser else unknownSender
        return ChatAvatar(cached?.photo?.id, chatInitials(context, name), Math.floorMod(key.id.hashCode(), 8))
    }
}
