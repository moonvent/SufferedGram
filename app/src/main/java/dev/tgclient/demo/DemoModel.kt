package dev.tgclient.demo

import org.drinkless.tdlib.TdApi.*

internal const val DemoMe = 1L
internal const val DemoAlex = 2L
internal const val DemoTrip = 101L
internal const val DemoUpdates = 102L
internal const val DemoPhotos = 103L

internal class DemoChat(
    val id: Long,
    val type: ChatType,
    val title: String,
    val avatar: File?,
    val messages: MutableList<DemoMessage> = mutableListOf()
) {
    var archived = false
    var folderPins = mutableSetOf<Int>()
    var manualUnread = false
    var readInbox = 0L
    var muteUntil = 0L
    var draft: DraftMessage? = null

    val history get() = messages.filter { it.schedule == 0 }
    val last get() = messages.lastOrNull { it.schedule == 0 }
    val unread get() = history.count { !it.outgoing && it.id > readInbox }
    val unreadMentions get() = history.count { it.mention && it.id > readInbox }
    val folder get() = when (type) {
        is ChatTypePrivate -> 1
        is ChatTypeBasicGroup -> 2
        else -> 3
    }

    fun lists(): Array<ChatList> = if (archived) arrayOf(ChatListArchive()) else arrayOf(ChatListMain(), ChatListFolder(folder))

    fun positions(): Array<ChatPosition> = lists().map(::position).toTypedArray()

    fun position(list: ChatList): ChatPosition {
        val pinned = list.key() in folderPins
        val order = last?.id ?: id
        return ChatPosition(list, if (pinned) order + (1L shl 60) else order, pinned, null)
    }

    fun muted(now: Int) = muteUntil > now

    fun settings(now: Int) = ChatNotificationSettings().apply {
        useDefaultMuteFor = !muted(now)
        muteFor = (muteUntil - now).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        useDefaultSound = true
        useDefaultShowPreview = true
        useDefaultMuteStories = true
        useDefaultStorySound = true
        useDefaultShowStoryPoster = true
        useDefaultDisablePinnedMessageNotifications = true
        useDefaultDisableMentionNotifications = true
    }

    fun toTd(now: Int) = Chat().also { chat ->
        chat.id = id
        chat.type = type
        chat.title = title
        chat.photo = avatar?.let { ChatPhotoInfo(it, it, null, false, false) }
        val writable = type !is ChatTypeSupergroup
        chat.permissions = ChatPermissions(
            writable, writable, writable, writable, writable, writable, writable, writable,
            writable, writable, true, false, false, writable, writable, false
        )
        chat.lastMessage = last?.let(::message)
        chat.positions = positions()
        chat.chatLists = lists()
        chat.messageSenderId = MessageSenderUser(DemoMe)
        chat.isMarkedAsUnread = manualUnread
        chat.unreadCount = unread
        chat.unreadMentionCount = unreadMentions
        chat.lastReadInboxMessageId = readInbox
        chat.lastReadOutboxMessageId = last?.id ?: 0L
        chat.hasScheduledMessages = messages.any { it.schedule != 0 }
        chat.notificationSettings = settings(now)
        chat.availableReactions = ChatAvailableReactionsAll(3)
        chat.draftMessage = draft
        chat.clientData = ""
    }

    fun message(record: DemoMessage): Message = record.toTd(id, type is ChatTypeSupergroup)
}

internal data class DemoMessage(
    val id: Long,
    val sender: Long,
    val date: Int,
    val content: MessageContent,
    val reply: Long = 0,
    val forward: DemoForward? = null,
    val album: Long = 0,
    val editDate: Int = 0,
    val views: Int = 0,
    val mention: Boolean = false,
    val pinned: Boolean = false,
    val reactions: Map<String, List<Long>> = emptyMap(),
    val pendingId: Long = 0,
    val sendingId: Int = 0,
    val schedule: Int = 0
) {
    val outgoing get() = sender == DemoMe

    fun toTd(chat: Long, channel: Boolean) = Message().also { message ->
        message.id = pendingId.takeIf { it != 0L } ?: id
        message.senderId = if (channel) MessageSenderChat(chat) else MessageSenderUser(sender)
        message.chatId = chat
        message.date = date
        message.editDate = editDate
        message.content = content
        message.isOutgoing = outgoing
        message.isPinned = pinned
        message.containsUnreadMention = mention
        message.isChannelPost = channel
        message.canBeSaved = true
        message.unreadReactions = emptyArray()
        message.authorSignature = ""
        message.senderTag = ""
        message.summaryLanguageCode = ""
        message.mediaAlbumId = album
        message.interactionInfo = interactions()
        message.replyTo = if (reply == 0L) null else MessageReplyToMessage(chat, reply, null, 0, "", null, 0, null)
        message.forwardInfo = forward?.toTd()
        if (pendingId != 0L) message.sendingState = MessageSendingStatePending(sendingId)
        if (schedule != 0) message.schedulingState = MessageSchedulingStateSendAtDate(schedule, 0)
    }

    fun interactions(): MessageInteractionInfo? {
        if (views == 0 && reactions.isEmpty()) return null
        val tdReactions = reactions.map { (emoji, senders) ->
            MessageReaction(
                ReactionTypeEmoji(emoji), senders.size, DemoMe in senders, null,
                senders.map(::MessageSenderUser).toTypedArray()
            )
        }.toTypedArray()
        return MessageInteractionInfo(views, 0, null, MessageReactions(tdReactions, false, emptyArray(), true))
    }
}

internal data class DemoForward(val chat: Long, val id: Long, val sender: Long, val date: Int, val channel: Boolean) {
    fun toTd() = MessageForwardInfo(
        if (channel) MessageOriginChannel(chat, id, "") else MessageOriginUser(sender),
        date, null, ""
    )
}

internal fun ChatList.key() = when (this) {
    is ChatListArchive -> -1
    is ChatListFolder -> chatFolderId
    else -> 0
}

internal fun formatted(text: String = "") = FormattedText(text, emptyArray())
internal fun textMessage(text: String) = MessageText(formatted(text), null, null)

internal fun MessageContent.demoText(): FormattedText? = when (this) {
    is MessageText -> text
    is MessagePhoto -> caption
    is MessageVideo -> caption
    is MessageDocument -> caption
    is MessageVoiceNote -> caption
    is MessagePoll -> poll.question
    else -> null
}

internal fun demoHistory(messages: List<DemoMessage>, from: Long, offset: Int, limit: Int): List<DemoMessage> {
    val descending = messages.asReversed()
    // At offset zero TDLib excludes the anchor. Negative offsets include it and
    // request up to -offset newer messages. At the newest edge TDLib shortens that window.
    val afterAnchor = if (from == 0L) 0 else descending.indexOfFirst { it.id < from }.let {
        if (it == -1) descending.size else it
    }
    val start = afterAnchor + offset
    val first = start.coerceIn(0, descending.size)
    // TDLib includes the anchor if the requested newer messages cannot fill the whole page.
    val windowSize = limit.coerceIn(0, 100) + if (offset < 0 && -offset == limit) 1 else 0
    val end = (start + windowSize).coerceIn(first, descending.size)
    return descending.subList(first, minOf(end, first + limit.coerceIn(0, 100)))
}
