package dev.tgclient.chats

import android.content.Context
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.time.ZoneId
import java.util.TreeSet
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

class ChatRepository(
    private val context: Context,
    private val client: TdClient,
    private val files: FileRepository,
    private val scope: CoroutineScope
) {
    private enum class NotificationScope(val tdScope: TdApi.NotificationSettingsScope) {
        Private(TdApi.NotificationSettingsScopePrivateChats()),
        Group(TdApi.NotificationSettingsScopeGroupChats()),
        Channel(TdApi.NotificationSettingsScopeChannelChats())
    }

    private sealed interface Sender {
        data class User(val id: Long) : Sender
        data class Chat(val id: Long) : Sender
        data object Self : Sender
    }

    private class Entry(chat: TdApi.Chat) {
        val id = chat.id
        val notificationScope = when (val type = chat.type) {
            is TdApi.ChatTypeBasicGroup -> NotificationScope.Group
            is TdApi.ChatTypeSupergroup ->
                if (type.isChannel) NotificationScope.Channel else NotificationScope.Group
            else -> NotificationScope.Private
        }
        var order = 0L
        var pinned = false
        var title = singleLine(chat.title)
        var avatarFileId: Int? = null
        var message: TdApi.Message? = null
        var content: TdApi.MessageContent? = null
        var sender: Sender? = null
        var draft = chat.draftMessage
        var unread = chat.unreadCount
        var mentions = chat.unreadMentionCount
        var markedUnread = chat.isMarkedAsUnread
        var notifications = chat.notificationSettings
        var row: ChatRow? = null
    }

    // Only the app's serialized TDLib dispatcher accesses these collections.
    private val chats = mutableMapOf<Long, Entry>()
    private val ordered = TreeSet(
        compareByDescending<Entry> { it.pinned }
            .thenByDescending { it.order }
            .thenByDescending { it.id }
    )
    private val userNames = mutableMapOf<Long, String>()
    private val chatsBySender = mutableMapOf<Sender, MutableSet<Entry>>()
    private val scopeMuted = mutableMapOf<NotificationScope, Boolean>()

    private var connectionStatus: Int? = null
    private var ready = false
    private var loading = true
    private var error: String? = null
    private var loadJob: Job? = null
    private var notificationJob: Job? = null
    private var snapshotJob: Job? = null
    private var clock: ChatClock? = null
    private val mutableState = MutableStateFlow(ChatListState())
    val state = mutableState.asStateFlow()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect(::handle)
        }
    }

    private fun handle(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                is TdApi.AuthorizationStateReady -> if (!ready) {
                    ready = true
                    loadNotificationScopes()
                    loadChats()
                }
                is TdApi.AuthorizationStateLoggingOut,
                is TdApi.AuthorizationStateClosing,
                is TdApi.AuthorizationStateClosed -> reset()
            }

            is TdApi.UpdateConnectionState -> {
                connectionStatus = when (update.state) {
                    is TdApi.ConnectionStateWaitingForNetwork -> R.string.chats_waiting_for_network
                    is TdApi.ConnectionStateConnecting,
                    is TdApi.ConnectionStateConnectingToProxy -> R.string.chats_connecting
                    is TdApi.ConnectionStateUpdating -> R.string.chats_updating
                    else -> null
                }
                scheduleSnapshot()
            }
            is TdApi.UpdateNewChat -> addChat(update.chat)
            is TdApi.UpdateChatPosition -> if (update.position.list is TdApi.ChatListMain) {
                updateChat(update.chatId) { setPosition(it, update.position) }
            }
            is TdApi.UpdateChatLastMessage -> updateChat(update.chatId) {
                setLastMessage(it, update.lastMessage)
                setPosition(it, mainPosition(update.positions))
            }
            is TdApi.UpdateChatDraftMessage -> updateChat(update.chatId) {
                it.draft = update.draftMessage
                setPosition(it, mainPosition(update.positions))
            }
            is TdApi.UpdateChatTitle -> updateChat(update.chatId) {
                it.title = singleLine(update.title)
                invalidateSender(Sender.Chat(it.id))
            }
            is TdApi.UpdateChatPhoto -> updateChat(update.chatId) { setPhoto(it, update.photo) }
            is TdApi.UpdateChatReadInbox -> updateChat(update.chatId) { it.unread = update.unreadCount }
            is TdApi.UpdateChatUnreadMentionCount -> updateChat(update.chatId) {
                it.mentions = update.unreadMentionCount
            }
            is TdApi.UpdateChatIsMarkedAsUnread -> updateChat(update.chatId) {
                it.markedUnread = update.isMarkedAsUnread
            }
            is TdApi.UpdateChatNotificationSettings -> updateChat(update.chatId) {
                it.notifications = update.notificationSettings
            }
            is TdApi.UpdateScopeNotificationSettings -> {
                val kind = when (update.scope) {
                    is TdApi.NotificationSettingsScopePrivateChats -> NotificationScope.Private
                    is TdApi.NotificationSettingsScopeGroupChats -> NotificationScope.Group
                    is TdApi.NotificationSettingsScopeChannelChats -> NotificationScope.Channel
                    else -> null
                }
                if (kind != null) setScopeMuted(kind, update.notificationSettings.muteFor > 0)
            }
            is TdApi.UpdateUser -> {
                val user = update.user
                val name = singleLine("${user.firstName} ${user.lastName}")
                if (userNames.put(user.id, name) != name) invalidateSender(Sender.User(user.id))
            }
            is TdApi.UpdateMessageContent -> updateLastMessage(update.chatId, update.messageId) {
                it.content = update.newContent
            }
            is TdApi.UpdateMessageSendSucceeded -> updateLastMessage(update.message.chatId, update.oldMessageId) {
                setLastMessage(it, update.message)
            }
            is TdApi.UpdateMessageSendFailed -> updateLastMessage(update.message.chatId, update.oldMessageId) {
                setLastMessage(it, update.message)
            }
        }
    }

    fun retry() {
        scope.launch {
            if (ready && loadJob?.isActive != true) loadChats()
        }
    }

    internal fun onClockChanged() {
        scope.launch {
            ordered.forEach { it.row = null }
            scheduleSnapshot()
        }
    }

    private fun loadChats() {
        loading = true
        error = null
        scheduleSnapshot()
        loadJob = scope.launch {
            try {
                while (true) client.send(TdApi.LoadChats(TdApi.ChatListMain(), 100))
            } catch (failure: TdException) {
                if (failure.code != 404) error = context.getString(R.string.request_error, failure.code)
            }
            loading = false
            scheduleSnapshot()
        }
    }

    private fun loadNotificationScopes() {
        notificationJob = scope.launch {
            for (kind in NotificationScope.entries) launch {
                try {
                    val settings = client.send(TdApi.GetScopeNotificationSettings(kind.tdScope))
                    if (kind !in scopeMuted) setScopeMuted(kind, settings.muteFor > 0)
                } catch (_: TdException) {
                    // TDLib can still provide settings through UpdateScopeNotificationSettings.
                }
            }
        }
    }

    private fun setScopeMuted(kind: NotificationScope, muted: Boolean) {
        if (scopeMuted.put(kind, muted) == muted) return
        for (chat in ordered) {
            if (chat.notificationScope == kind && chat.notifications.useDefaultMuteFor) invalidate(chat)
        }
    }

    private fun addChat(chat: TdApi.Chat) {
        val entry = Entry(chat)
        val old = chats.put(chat.id, entry)
        if (old != null) {
            ordered.remove(old)
            setLastMessage(old, null)
        }
        setPhoto(entry, chat.photo)
        setLastMessage(entry, chat.lastMessage)
        setPosition(entry, mainPosition(chat.positions))
        invalidateSender(Sender.Chat(chat.id))
        if (old != null && old.order != 0L) scheduleSnapshot()
    }

    private fun mainPosition(positions: Array<TdApi.ChatPosition>): TdApi.ChatPosition? =
        positions.firstOrNull { it.list is TdApi.ChatListMain }

    private fun setPosition(entry: Entry, position: TdApi.ChatPosition?) {
        val order = position?.order ?: 0L
        val pinned = position?.isPinned == true
        if (entry.order == order && entry.pinned == pinned) return
        if (entry.order != 0L) ordered.remove(entry)
        entry.order = order
        entry.pinned = pinned
        if (order != 0L) ordered.add(entry)
        scheduleSnapshot()
    }

    private fun setPhoto(entry: Entry, photo: TdApi.ChatPhotoInfo?) {
        val file = photo?.small?.takeIf { it.id > 0 }
        file?.let(files::track)
        entry.avatarFileId = file?.id
    }

    private fun setLastMessage(entry: Entry, message: TdApi.Message?) {
        entry.message = message
        entry.content = message?.content
        val sender = if (entry.notificationScope == NotificationScope.Group && message != null) {
            if (message.isOutgoing) Sender.Self else when (val source = message.senderId) {
                is TdApi.MessageSenderUser -> Sender.User(source.userId)
                is TdApi.MessageSenderChat -> Sender.Chat(source.chatId)
                else -> null
            }
        } else null
        val previous = entry.sender
        if (previous == sender) return
        if (previous != null) {
            val associatedChats = chatsBySender[previous]
            associatedChats?.remove(entry)
            if (associatedChats.isNullOrEmpty()) chatsBySender.remove(previous)
        }
        entry.sender = sender
        if (sender != null && sender != Sender.Self) {
            chatsBySender.getOrPut(sender) { mutableSetOf() }.add(entry)
        }
    }

    private inline fun updateChat(id: Long, change: (Entry) -> Unit) {
        val entry = chats[id] ?: return
        change(entry)
        invalidate(entry)
    }

    private inline fun updateLastMessage(chatId: Long, messageId: Long, change: (Entry) -> Unit) {
        val entry = chats[chatId] ?: return
        if (entry.message?.id == messageId) {
            change(entry)
            invalidate(entry)
        }
    }

    private fun invalidateSender(sender: Sender) {
        chatsBySender[sender]?.forEach(::invalidate)
    }

    private fun invalidate(entry: Entry) {
        entry.row = null
        if (entry.order != 0L) scheduleSnapshot()
    }

    private fun scheduleSnapshot() {
        if (snapshotJob != null) return
        snapshotJob = scope.launch {
            delay(16)
            val now = ChatClock(ZoneId.systemDefault())
            if (clock != now) {
                clock = now
                ordered.forEach { it.row = null }
            }
            val rows = ordered.map { it.row ?: makeRow(it, now).also { row -> it.row = row } }
            mutableState.value = ChatListState(rows.toImmutableList(), loading, error, connectionStatus)
            snapshotJob = null
        }
    }

    private fun makeRow(entry: Entry, clock: ChatClock): ChatRow {
        val draft = entry.draft
        val body = entry.content?.preview(context).orEmpty()
        val sender = when (val author = entry.sender) {
            Sender.Self -> context.getString(R.string.you)
            is Sender.User -> userNames[author.id]?.ifBlank { context.getString(R.string.user_unknown) } ?: context.getString(R.string.user_unknown)
            is Sender.Chat -> chats[author.id]?.title?.ifBlank { context.getString(R.string.sender_unknown) } ?: context.getString(R.string.sender_unknown)
            null -> null
        }
        val preview = draft?.preview(context) ?: if (body.isNotEmpty() && sender != null) context.getString(R.string.author_preview, sender, body) else body
        val unread = when {
            entry.unread > 0 && entry.mentions > 0 -> context.getString(R.string.mention_count, entry.unread)
            entry.unread > 0 -> entry.unread.toString()
            entry.mentions > 0 -> context.getString(R.string.mention_badge)
            entry.markedUnread -> context.getString(R.string.unread_badge)
            else -> null
        }
        val muted = if (entry.notifications.useDefaultMuteFor) {
            scopeMuted[entry.notificationScope] == true
        } else {
            entry.notifications.muteFor > 0
        }

        return ChatRow(
            id = entry.id,
            title = entry.title.ifBlank { context.getString(R.string.untitled_chat) },
            preview = preview,
            time = clock.time(draft?.date ?: entry.message?.date ?: 0),
            avatar = ChatAvatar(entry.avatarFileId, chatInitials(context, entry.title), Math.floorMod(entry.id.hashCode(), 8)),
            unread = unread,
            muted = muted,
            pinned = entry.pinned,
            draft = draft != null
        )
    }

    private fun reset() {
        ready = false
        connectionStatus = null
        loading = true
        error = null
        loadJob?.cancel()
        notificationJob?.cancel()
        chats.clear()
        ordered.clear()
        userNames.clear()
        chatsBySender.clear()
        scopeMuted.clear()
        scheduleSnapshot()
    }
}
