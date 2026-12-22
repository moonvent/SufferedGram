package dev.tgclient.notifications

import dev.tgclient.messages.formattedText
import org.drinkless.tdlib.TdApi

internal enum class NotificationScopeKind(val request: () -> TdApi.NotificationSettingsScope) {
    Private({ TdApi.NotificationSettingsScopePrivateChats() }),
    Group({ TdApi.NotificationSettingsScopeGroupChats() }),
    Channel({ TdApi.NotificationSettingsScopeChannelChats() })
}

internal fun TdApi.Message.mayMention(): Boolean = !isOutgoing && (containsUnreadMention ||
    isChannelPost && content.formattedText()?.entities.orEmpty().any {
        it.type is TdApi.TextEntityTypeMention || it.type is TdApi.TextEntityTypeMentionName
    })

/**
 * Whether TDLib will show nothing for a message that mentions the user or replies to them. TDLib checks the mute settings
 * of the author's private chat instead of the group's, so muted private chats silence mentions everywhere, and it knows no
 * mentions in channel posts, which a muted channel then hides.
 */
internal suspend fun missesMention(
    message: TdApi.Message, chat: TdApi.Chat,
    chatOf: suspend (Long) -> TdApi.Chat?, scopeOf: suspend (NotificationScopeKind) -> TdApi.ScopeNotificationSettings?,
    namesUser: suspend (TdApi.FormattedText) -> Boolean
): Boolean {
    fun kind(chat: TdApi.Chat?) =
        if ((chat?.type as? TdApi.ChatTypeSupergroup)?.isChannel == true) NotificationScopeKind.Channel else NotificationScopeKind.Group
    suspend fun muted(chat: TdApi.Chat?, kind: NotificationScopeKind): Boolean {
        val own = chat?.notificationSettings
        return if (own == null || own.useDefaultMuteFor) (scopeOf(kind)?.muteFor ?: 0) > 0 else own.muteFor > 0
    }

    if (!message.mayMention() || message.id <= chat.lastReadInboxMessageId || chat.positions.isEmpty()) return false
    if (chat.type !is TdApi.ChatTypeBasicGroup && chat.type !is TdApi.ChatTypeSupergroup) return false
    // The switch in Settings covers every mention.
    if (scopeOf(NotificationScopeKind.Group)?.disableMentionNotifications == true) return false
    if (!message.containsUnreadMention) {
        // An unmuted channel notifies about the post anyway.
        return muted(chat, kind(chat)) && message.content.formattedText()?.let { namesUser(it) } == true
    }
    val settings = chat.notificationSettings
    val disabled = if (settings.useDefaultDisableMentionNotifications) scopeOf(kind(chat))?.disableMentionNotifications == true
        else settings.disableMentionNotifications
    if (disabled) return false
    return when (val sender = message.senderId) {
        is TdApi.MessageSenderUser -> muted(chatOf(sender.userId), NotificationScopeKind.Private)
        is TdApi.MessageSenderChat -> (if (sender.chatId == chat.id) chat else chatOf(sender.chatId)).let { muted(it, kind(it)) }
        else -> false
    }
}
