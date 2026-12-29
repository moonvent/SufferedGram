package dev.tgclient.notifications

import dev.tgclient.chats.chatInitials
import dev.tgclient.chats.ChatAvatar
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import dev.tgclient.R
import dev.tgclient.archive.MessageArchive
import dev.tgclient.archive.SILENT_MARK
import dev.tgclient.startupTrace
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import dev.tgclient.auth.AuthRepository
import dev.tgclient.auth.AuthStep
import dev.tgclient.chats.AlbumPreviewPart
import dev.tgclient.chats.isSavedMessages
import dev.tgclient.chats.mediaCaption
import dev.tgclient.chats.previewAlbum
import dev.tgclient.files.FileRepository
import dev.tgclient.messages.formattedText
import dev.tgclient.stars.messagePrice
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi

internal const val NOTIFICATION_LOG = "TgNotifications"

/** Whether the text names this user: by one of the @usernames or by a mention without a username. */
internal fun TdApi.FormattedText.mentions(userId: Long, usernames: List<String>): Boolean = entities.orEmpty().any { entity ->
    when (val type = entity.type) {
        is TdApi.TextEntityTypeMentionName -> type.userId == userId
        is TdApi.TextEntityTypeMention -> {
            val start = entity.offset.coerceIn(0, text.length)
            val name = text.substring(start, (start + entity.length).coerceAtMost(text.length)).removePrefix("@")
            usernames.any { it.equals(name, ignoreCase = true) }
        }
        else -> false
    }
}

internal class MessageNotifications(
    private val context: Context,
    private val client: TdClient,
    private val auth: AuthRepository,
    private val files: FileRepository,
    background: BackgroundConnection,
    private val archive: MessageArchive,
    private val scope: CoroutineScope,
    visible: Flow<Boolean>,
    accountNames: Flow<String?>,
    initialDisplay: Deferred<Unit>,
    private val inApp: InAppAlerts,
    private val quietForVoice: () -> Boolean
) : OpenChatTracker {
    private class Group(val chatId: Long, val mentions: Boolean) {
        val messages = sortedMapOf<Int, TdApi.Notification>()
        val audible = mutableSetOf<Int>()
        var total = 0
        var render: Job? = null
    }

    private data class PostedMessage(
        val channel: String, val title: CharSequence?, val text: CharSequence?, val time: Long
    )

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val messageTag = client.slot.localName("tdlib_messages")
    private val androidGroup = client.slot.localName("incoming_messages")
    private val people = NotificationPeople(context, client, files)
    private val groups = mutableMapOf<Int, Group>()
    private val posted by lazy { manager.activeNotifications
        .filter { it.tag == messageTag && it.id != SUMMARY_ID }
        .associate { entry ->
            val notification = entry.notification
            entry.id to PostedMessage(
                notification.channelId, notification.extras.getCharSequence(Notification.EXTRA_TITLE),
                notification.extras.getCharSequence(Notification.EXTRA_TEXT), notification.`when`
            )
        }.toMutableMap()
    }
    private var accountName: String? = null
    private var foreground = false
    private val openChats = ArrayList<Long>()
    private var ready = false
    private var pending = false
    private var nextBackgroundMessageLogAt = 0L
    private var nextMentionId = 1

    private val reactions by lazy {
        ReactionNotifications(context, manager, client, people, scope, { accountName }, quietForVoice) { chatId ->
            ready && chatId != suppressedChat() && manager.areNotificationsEnabled()
        }
    }

    init {
        val updates = Channel<TdApi.Update>(Channel.UNLIMITED)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateAuthorizationState, is TdApi.UpdateActiveNotifications, is TdApi.UpdateNotificationGroup,
                    is TdApi.UpdateNotification, is TdApi.UpdateHavePendingNotifications, is TdApi.UpdateNewMessage,
                    is TdApi.UpdateReactionNotificationSettings, is TdApi.UpdateNewChat, is TdApi.UpdateMessageUnreadReactions,
                    is TdApi.UpdateChatUnreadReactionCount, is TdApi.UpdateDeleteMessages, is TdApi.UpdateChatReadInbox,
                    is TdApi.UpdateMessageMentionRead, is TdApi.UpdateChatUnreadMentionCount -> updates.trySend(update)
                }
            }
        }
        scope.launch {
            initialDisplay.await()
            startupTrace("tg:NotificationChannels") { createChannels() }
            for (update in updates) {
                if (client.environment != dev.tgclient.td.TdEnvironment.Demo) reactions.handle(update)
                when (update) {
                    is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                        is TdApi.AuthorizationStateReady -> {
                            ready = true
                            scope.launch { configureTdlib() }
                            reportOnline(foreground)
                            groups.keys.forEach(::refresh)
                        }
                        is TdApi.AuthorizationStateLoggingOut,
                        is TdApi.AuthorizationStateClosing,
                        is TdApi.AuthorizationStateClosed,
                        is TdApi.AuthorizationStateWaitPhoneNumber -> clear()
                    }
                    is TdApi.UpdateActiveNotifications -> replaceGroups(update.groups)
                    is TdApi.UpdateNotificationGroup -> updateGroup(update)
                    is TdApi.UpdateNotification -> {
                        recordSilent(update.notification)
                        val group = groups[update.notificationGroupId]
                        if (group?.messages?.containsKey(update.notification.id) == true) {
                            group.messages[update.notification.id] = update.notification
                            refresh(update.notificationGroupId)
                        }
                    }
                    is TdApi.UpdateHavePendingNotifications -> {
                        val waiting = update.haveDelayedNotifications || update.haveUnreceivedNotifications
                        if (pending != waiting) Log.d(NOTIFICATION_LOG, "TDLib pending notifications: $waiting")
                        pending = waiting
                    }
                    is TdApi.UpdateChatReadInbox -> readMentions(update.chatId) { it <= update.lastReadInboxMessageId }
                    is TdApi.UpdateMessageMentionRead -> readMentions(update.chatId) { it == update.messageId }
                    is TdApi.UpdateChatUnreadMentionCount -> if (update.unreadMentionCount == 0) {
                        readMentions(update.chatId, leftovers = false) { true }
                    }
                    is TdApi.UpdateDeleteMessages -> if (!update.fromCache) {
                        readMentions(update.chatId, leftovers = false) { it in update.messageIds }
                    }
                    is TdApi.UpdateNewMessage -> if (!update.message.isOutgoing) onIncoming(update.message)
                }
            }
        }
        scope.launch {
            visible.collect { visible ->
                val previouslyOpen = suppressedChat()
                foreground = visible
                onSuppressedChatChanged(previouslyOpen)
                if (ready) reportOnline(visible)
            }
        }
        scope.launch {
            accountNames.collect { name ->
                if (accountName != name) {
                    accountName = name
                    groups.keys.forEach(::refresh)
                    if (initialDisplay.isCompleted) reactions.updateAccountName(name)
                }
            }
        }
        scope.launch {
            background.notificationPermission.collect { groups.keys.forEach(::refresh) }
        }
    }

    /** A chat screen became visible; screens may overlap during navigation, so this is a stack. */
    override fun enterChat(chatId: Long) = changeOpenChats { openChats.add(chatId) }

    override fun leaveChat(chatId: Long) = changeOpenChats { openChats.remove(chatId) }

    private fun changeOpenChats(change: () -> Unit) {
        scope.launch {
            val previouslyOpen = suppressedChat()
            change()
            onSuppressedChatChanged(previouslyOpen)
        }
    }

    private fun suppressedChat() = openChats.lastOrNull().takeIf { foreground }

    private fun onSuppressedChatChanged(previouslyOpen: Long?) {
        val current = suppressedChat()
        if (previouslyOpen == current) return
        for ((id, group) in groups) {
            if (group.chatId == previouslyOpen || group.chatId == current) refresh(id)
        }
    }

    /**
     * Tells TDLib whether the app is on screen. Without it TDLib treats this device as always offline: the user
     * never shows as online from here, and phone notifications wait for the cloud delay of other clients.
     */
    private fun reportOnline(visible: Boolean) {
        scope.launch {
            try {
                client.send(TdApi.SetOption("online", TdApi.OptionValueBoolean(visible)))
            } catch (error: TdException) {
                Log.w(NOTIFICATION_LOG, "Could not report online state (${error.code})")
            }
        }
    }

    private suspend fun configureTdlib() {
        try {
            client.send(TdApi.SetOption("notification_group_size_max", TdApi.OptionValueInteger(10)))
            client.send(TdApi.SetOption("notification_group_count_max", TdApi.OptionValueInteger(25)))
        } catch (error: TdException) {
            Log.w(NOTIFICATION_LOG, "Could not configure TDLib notifications (${error.code})")
        }
    }

    private fun replaceGroups(snapshot: Array<TdApi.NotificationGroup>) {
        val kept = groups.filterKeys { it < 0 }
        groups.filterKeys { it > 0 }.values.forEach { it.render?.cancel() }
        groups.clear()
        groups.putAll(kept)
        for (incoming in snapshot) {
            if (!incoming.type.isMessageGroup()) continue
            groups[incoming.id] = Group(incoming.chatId, incoming.type is TdApi.NotificationGroupTypeMentions).apply {
                total = incoming.totalCount
                incoming.notifications.forEach {
                    recordSilent(it)
                    messages[it.id] = it
                }
            }
        }
        // Mentions of the previous process stay until their chat is read.
        (posted.keys - groups.keys).filter { it > 0 }.forEach(::cancel)
        groups.keys.forEach(::refresh)
        updateSummary()
    }

    private fun updateGroup(update: TdApi.UpdateNotificationGroup) {
        val id = update.notificationGroupId
        if (!update.type.isMessageGroup()) return
        val group = groups.getOrPut(id) { Group(update.chatId, update.type is TdApi.NotificationGroupTypeMentions) }
        group.total = update.totalCount
        for (notificationId in update.removedNotificationIds) {
            group.messages.remove(notificationId)
            group.audible.remove(notificationId)
        }
        for (notification in update.addedNotifications) {
            recordSilent(notification)
            group.messages[notification.id] = notification
            if (update.notificationSoundId != 0L && !notification.isSilent) group.audible.add(notification.id)
        }
        refresh(id)
        if (group.messages.isEmpty()) groups.remove(id)
        if (update.addedNotifications.isNotEmpty()) {
            Log.d(NOTIFICATION_LOG, "TDLib added ${update.addedNotifications.size} message notifications")
        }
    }

    private fun onIncoming(message: TdApi.Message) {
        if (client.environment != dev.tgclient.td.TdEnvironment.Demo && message.mayMention()) scope.launch { addMissedMention(message) }
        if (foreground) return
        val now = SystemClock.elapsedRealtime()
        if (now >= nextBackgroundMessageLogAt) {
            Log.d(NOTIFICATION_LOG, "TDLib received an incoming message in the background")
            nextBackgroundMessageLogAt = now + 15_000L
        }
    }

    /** A mention that TDLib skips (see [missesMention]) gets a group of this app's own, with a negative ID. */
    private suspend fun addMissedMention(message: TdApi.Message) {
        val chat = lookup { client.send(TdApi.GetChat(message.chatId)) } ?: return
        val scopes = mutableMapOf<NotificationScopeKind, TdApi.ScopeNotificationSettings?>()
        val scopeOf: suspend (NotificationScopeKind) -> TdApi.ScopeNotificationSettings? = { kind ->
            scopes.getOrPut(kind) { lookup { client.send(TdApi.GetScopeNotificationSettings(kind.request())) } }
        }
        val missed = missesMention(message, chat, { id -> lookup { client.send(TdApi.GetChat(id)) } }, scopeOf) { text ->
            lookup { client.send(TdApi.GetMe()) }
                ?.let { text.mentions(it.id, it.usernames?.activeUsernames.orEmpty().asList()) } == true
        }
        if (!missed) return
        val ownKind = if (message.isChannelPost) NotificationScopeKind.Channel else NotificationScopeKind.Group
        val preview = with(chat.notificationSettings) {
            if (useDefaultShowPreview) scopeOf(ownKind)?.showPreview != false else showPreview
        }
        val id = mentionGroupId(chat.id)
        val group = groups.getOrPut(id) { Group(chat.id, mentions = true) }
        val entry = TdApi.Notification(
            nextMentionId++, message.date, false, TdApi.NotificationTypeNewMessage(message, preview)
        )
        group.messages[entry.id] = entry
        while (group.messages.size > 10) group.messages.remove(group.messages.firstKey())
        group.total = group.messages.size
        group.audible.add(entry.id)
        Log.d(NOTIFICATION_LOG, "Added a mention that TDLib skips")
        refresh(id)
    }

    private fun mentionGroupId(chatId: Long) = chatId.hashCode() or Int.MIN_VALUE

    private fun readMentions(chatId: Long, leftovers: Boolean = true, read: (Long) -> Boolean) {
        val id = mentionGroupId(chatId)
        val group = groups[id]
        if (group == null) {
            // One posted before a restart has no group here, only the notification itself.
            if (leftovers) cancel(id)
            return
        }
        if (!group.messages.values.removeAll { entry -> entry.type.messageId()?.let(read) == true }) return
        group.total = group.messages.size
        refresh(id)
        if (group.messages.isEmpty()) groups.remove(id)
    }

    private fun recordSilent(notification: TdApi.Notification) {
        val message = (notification.type as? TdApi.NotificationTypeNewMessage)?.message ?: return
        if (notification.isSilent && !message.isOutgoing) archive.recordSendMarks(message.chatId, message.id, SILENT_MARK)
    }

    private fun TdApi.NotificationGroupType.isMessageGroup(): Boolean =
        this is TdApi.NotificationGroupTypeMessages || this is TdApi.NotificationGroupTypeMentions

    private fun refresh(groupId: Int) {
        val group = groups[groupId] ?: return
        group.render?.cancel()
        val done = group.messages.isEmpty() || group.chatId == suppressedChat()
        if (done) inApp.withdraw(client.slot.id, group.chatId)
        if (done || !manager.areNotificationsEnabled() && !inApp.wanted) {
            group.audible.clear()
            cancel(groupId)
        } else if (ready) {
            val snapshot = group.messages.values.toList()
            group.render = scope.launch { render(groupId, group, snapshot) }
        }
    }

    private suspend fun render(groupId: Int, group: Group, snapshot: List<TdApi.Notification>) {
        val chat = lookup { client.send(TdApi.GetChat(group.chatId)) } ?: return
        val chatChannel = when (val type = chat.type) {
            is TdApi.ChatTypePrivate -> PRIVATE_CHANNEL
            is TdApi.ChatTypeBasicGroup -> GROUP_CHANNEL
            is TdApi.ChatTypeSupergroup -> if (type.isChannel) CHANNEL_CHANNEL else GROUP_CHANNEL
            else -> return
        }
        // TDLib keeps mentions of the user and replies to them in a group of their own, also for muted chats.
        val channel = if (group.mentions) MENTION_CHANNEL else chatChannel
        val saved = chat.isSavedMessages(client.myUserId)
        val title = if (saved) context.getString(R.string.saved_messages)
            else chat.title.ifBlank { context.getString(R.string.untitled_chat) }
        val paths = mutableMapOf<Int, String?>()
        val localUser = Person.Builder().setName(context.getString(R.string.you)).build()
        val style = NotificationCompat.MessagingStyle(localUser)
            .setGroupConversation(channel != PRIVATE_CHANNEL)
        val senders = mutableMapOf<String, Person>()
        val fallback = NotificationPerson("chat/${chat.id}", title, chat.photo?.small.takeUnless { saved }, saved)
        val albumMembers = snapshot.mapNotNull { entry ->
            val type = entry.type as? TdApi.NotificationTypeNewMessage
            type?.message?.takeIf { type.showPreview && it.mediaAlbumId != 0L }
        }.groupBy { it.mediaAlbumId }
        val captionedAlbums = albumMembers.mapNotNull { (id, members) ->
            val last = members.maxBy { it.id }
            val older = (client.previewAlbum(last) +
                members.filter { it.id < last.id }.map { AlbumPreviewPart(it.id, it.content) })
                .associateBy(AlbumPreviewPart::id).values.sortedBy(AlbumPreviewPart::id)
            mediaCaption(context, last.content, older, album = true)?.let {
                id to (last.id to it.text(context).take(512))
            }
        }.toMap()
        for (entry in snapshot) {
            val full = entry.type as? TdApi.NotificationTypeNewMessage
            val album = full?.takeIf { it.showPreview }?.message?.mediaAlbumId?.let(captionedAlbums::get)
            if (album != null && full.message.id != album.first) continue
            val (sender, senderName, outgoing) = when (val type = entry.type) {
                is TdApi.NotificationTypeNewMessage -> Triple(type.message.senderId, null, type.message.isOutgoing)
                is TdApi.NotificationTypeNewPushMessage -> Triple(type.senderId, type.senderName, type.isOutgoing)
                else -> continue
            }
            val key = when (sender) {
                is TdApi.MessageSenderUser -> "user/${sender.userId}"
                is TdApi.MessageSenderChat -> "chat/${sender.chatId}"
                else -> "unknown/${senderName.orEmpty()}"
            }
            val person = if (outgoing) null else senders.getOrPut(key) {
                val fallbackName = senderName ?: title.takeIf { channel == PRIVATE_CHANNEL }
                people.person(if (saved) fallback else sender?.let { people.sender(it, chat, fallbackName) } ?: fallback, paths)
            }
            style.addMessage(album?.second ?: entry.type.preview(context), entry.date * 1000L, person)
        }
        if (style.messages.isEmpty()) return
        val latest = snapshot.last()
        val mentioned = group.mentions && lookup { client.send(TdApi.GetMe()) }?.let { me ->
            val content = (latest.type as? TdApi.NotificationTypeNewMessage)?.message?.content
            content?.formattedText()?.mentions(me.id, me.usernames?.activeUsernames.orEmpty().asList())
        } == true
        when {
            group.mentions -> style.setConversationTitle(context.getString(
                if (mentioned) R.string.notification_mentioned_in else R.string.notification_replied_in, title
            ))
            saved || channel != PRIVATE_CHANNEL -> style.setConversationTitle(title)
        }
        val latestMessage = style.messages.last()
        val senderName = latestMessage.person?.name?.toString()?.takeIf(String::isNotBlank)
        val mirrorTitle = when {
            senderName == null || senderName == title -> if (!group.mentions) title else context.getString(
                if (mentioned) R.string.notification_mentioned_in else R.string.notification_replied_in, title
            )
            channel == PRIVATE_CHANNEL -> senderName
            group.mentions -> context.getString(
                if (mentioned) R.string.notification_sender_mentioned else R.string.notification_sender_replied, senderName, title
            )
            else -> context.getString(R.string.notification_sender_in_chat, senderName, title)
        }
        val messageIds = snapshot.mapNotNull { it.type.messageId() }.filter { it != 0L }.distinct().toLongArray()
        val originalChannel = manager.getNotificationChannel(channel)
        val alert = group.audible.isNotEmpty()
        val quiet = alert && quietForVoice()
        val playbackChannel = if (quiet) manager.voicePlaybackChannel(context, originalChannel) else null
        val builder = NotificationCompat.Builder(context, playbackChannel ?: channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(mirrorTitle)
            .setContentText(latestMessage.text)
            .setLargeIcon(if (saved) people.savedAvatar else people.appIcon)
            .setSubText(accountName)
            .setWhen(latest.date * 1000L)
            .setContentIntent(NotificationIntents.open(
                context, chat.id, latest.type.messageId() ?: messageIds.lastOrNull() ?: 0L, slotId = client.slot.id
            ))
            .setGroup(androidGroup)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setNumber(group.total)
            .setStyle(style)
            .setAllowSystemGeneratedContextualActions(false)
            .setDeleteIntent(NotificationIntents.action(context, client.slot.id, NotificationIntents.DISMISS, chat.id, groupId, latest.id))
        if (messageIds.isNotEmpty()) {
            if (chatChannel != CHANNEL_CHANNEL && chat.permissions.canSendBasicMessages) {
                val label = context.getString(R.string.notification_reply)
                val replyIntent = NotificationIntents.action(
                    context, client.slot.id, NotificationIntents.REPLY, chat.id, groupId, latest.id,
                    messageIds, latest.type.messageId() ?: 0L
                )
                builder.addAction(
                    NotificationCompat.Action.Builder(0, label, replyIntent)
                        .addRemoteInput(RemoteInput.Builder(NotificationIntents.REPLY_TEXT).setLabel(label).build())
                        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                        .setShowsUserInterface(false)
                        .build()
                )
            }
            val readIntent = NotificationIntents.action(
                context, client.slot.id, NotificationIntents.READ, chat.id, groupId, latest.id, messageIds
            )
            builder.addAction(
                NotificationCompat.Action.Builder(0, context.getString(R.string.notification_mark_read), readIntent)
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
                    .setShowsUserInterface(false)
                    .build()
            )
        }
        if (!alert || quiet && playbackChannel == null) builder.setSilent(true).setOnlyAlertOnce(true)
        if (group.chatId == suppressedChat()) return
        if (originalChannel.importance == NotificationManager.IMPORTANCE_NONE) {
            group.audible.clear()
            cancel(groupId)
            return
        }
        if (alert) inApp.show(InAppAlert(
            client.slot.id, chat.id, latest.type.messageId() ?: 0L, mirrorTitle, latestMessage.text?.toString().orEmpty(), accountName,
            ChatAvatar(chat.photo?.small?.id, chatInitials(context, title), Math.floorMod(chat.id.hashCode(), 8), saved), files
        ))
        group.audible.clear()
        if (!manager.areNotificationsEnabled()) return
        manager.notify(messageTag, groupId, builder.build())
        posted[groupId] = PostedMessage(channel, mirrorTitle, latestMessage.text, latest.date * 1000L)
        updateSummary()

        if (paths.isNotEmpty()) {
            val pathsChanged = combine(paths.keys.map { files.localPath(it) }) { it.toList() }
            pathsChanged.first { it != paths.values.toList() }
            scope.launch { refresh(groupId) }
        }
    }

    private fun TdApi.NotificationType.messageId(): Long? = when (this) {
        is TdApi.NotificationTypeNewMessage -> message.id
        is TdApi.NotificationTypeNewPushMessage -> messageId
        else -> null
    }

    private fun createChannels() {
        manager.createNotificationChannels(
            listOf(
                PRIVATE_CHANNEL to R.string.notification_private_chats,
                GROUP_CHANNEL to R.string.notification_groups,
                CHANNEL_CHANNEL to R.string.notification_channels
            ).map { (id, name) ->
                NotificationChannel(id, context.getString(name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    enableVibration(true)
                }
            } + NotificationChannel(
                MENTION_CHANNEL, context.getString(R.string.notification_mentions), NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notification_mentions_description)
                enableVibration(true)
            }
        )
    }

    private fun cancel(groupId: Int) {
        if (posted.remove(groupId) != null) {
            manager.cancel(messageTag, groupId)
            updateSummary()
        }
    }

    private fun updateSummary() {
        if (posted.isEmpty()) {
            manager.cancel(messageTag, SUMMARY_ID)
        } else if (manager.areNotificationsEnabled()) {
            val latest = posted.values.maxBy(PostedMessage::time)
            manager.notify(
                messageTag, SUMMARY_ID,
                NotificationCompat.Builder(context, latest.channel)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setLargeIcon(people.appIcon)
                    .setContentTitle(latest.title ?: context.getString(R.string.notification_new_messages))
                    .setContentText(latest.text)
                    .setWhen(latest.time)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setSubText(accountName)
                    .setContentIntent(NotificationIntents.open(context, slotId = client.slot.id))
                    .setGroup(androidGroup)
                    .setGroupSummary(true)
                    .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                    .setSilent(true)
                    .build()
            )
        }
    }

    fun clear() {
        ready = false
        pending = false
        people.clear()
        reactions.clear()
        groups.values.forEach { it.render?.cancel() }
        groups.clear()
        posted.keys.toList().forEach(::cancel)
        manager.cancel(messageTag, SUMMARY_ID)
    }

    suspend fun runAction(action: String, target: NotificationTarget, reply: String?) {
        var sendingReply = action == NotificationIntents.REPLY
        try {
            withTimeout(8_000L) {
                val state = auth.state.first { it.step != AuthStep.Starting }
                if (state.step != AuthStep.Ready || state.environment != client.environment) return@withTimeout
                when (action) {
                    NotificationIntents.DISMISS -> if (target.groupId < 0) scope.launch {
                        groups.remove(target.groupId)?.render?.cancel()
                        cancel(target.groupId)
                    } else client.send(TdApi.RemoveNotificationGroup(target.groupId, target.lastNotificationId))
                    NotificationIntents.REPLY, NotificationIntents.READ -> {
                        if (reply != null) {
                            if (client.messagePrice(target.chatId) > 0L) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, R.string.stars_reply_in_chat, Toast.LENGTH_LONG).show()
                                }
                                refresh(target.groupId)
                                return@withTimeout
                            }
                            val original = lookup { client.send(TdApi.GetMessage(target.chatId, target.replyTo)) }
                            val content = TdApi.InputMessageText(TdApi.FormattedText(reply, emptyArray()), null, true)
                            client.send(TdApi.SendMessage(target.chatId, original?.topicId, null, null, null, content))
                            sendingReply = false
                        }
                        if (target.messageIds.isNotEmpty()) {
                            client.send(
                                TdApi.ViewMessages(target.chatId, target.messageIds, TdApi.MessageSourceNotification(), true)
                            )
                        }
                        if (lookup { client.send(TdApi.GetChat(target.chatId)) }?.isMarkedAsUnread == true) {
                            lookup { client.send(TdApi.ToggleChatIsMarkedAsUnread(target.chatId, false)) }
                        }
                    }
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) throw error
            if (error !is TdException && error !is TimeoutCancellationException) throw error
            Log.w(NOTIFICATION_LOG, "Notification action failed")
            if (action != NotificationIntents.DISMISS) {
                val message = if (sendingReply) R.string.notification_reply_failed else R.string.notification_mark_read_failed
                withContext(Dispatchers.Main) { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
                refresh(target.groupId)
            }
        }
    }

    private companion object {
        const val SUMMARY_ID = 0
        const val PRIVATE_CHANNEL = "private_chats"
        const val GROUP_CHANNEL = "groups"
        const val CHANNEL_CHANNEL = "channels"
        const val MENTION_CHANNEL = "mentions"
    }
}
