package dev.tgclient.chats

import dev.tgclient.ui.grouped
import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.tgclient.R
import dev.tgclient.startupTrace
import dev.tgclient.files.FileRepository
import dev.tgclient.messages.UnreadReactionKey
import dev.tgclient.messages.key
import dev.tgclient.notifications.withMuteFor
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.time.ZoneId
import java.util.TreeSet
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.TdApi

class ChatRepository(
    private val context: Context,
    private val client: TdClient,
    private val files: FileRepository,
    private val scope: CoroutineScope,
    private val initialDisplay: Deferred<Unit>,
    keepArchived: () -> Boolean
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

    private class ReactionPreview(
        val messageId: Long,
        val observedAt: Long,
        var reactions: Set<UnreadReactionKey>,
        val key: UnreadReactionKey,
        val sender: TdApi.MessageSender,
        val type: TdApi.ReactionType
    ) {
        var text: String? = null
    }

    private class Entry(chat: TdApi.Chat) {
        val id = chat.id
        val privateUserId = (chat.type as? TdApi.ChatTypePrivate)?.userId
        val notificationScope = when (val type = chat.type) {
            is TdApi.ChatTypeBasicGroup -> NotificationScope.Group
            is TdApi.ChatTypeSupergroup ->
                if (type.isChannel) NotificationScope.Channel else NotificationScope.Group
            else -> NotificationScope.Private
        }
        val positions = mutableMapOf<ChatListId, Position>()
        var title = singleLine(chat.title)
        var avatarFileId: Int? = null
        var message: TdApi.Message? = null
        var content: TdApi.MessageContent? = null
        var albumParts = emptyList<AlbumPreviewPart>()
        var albumJob: Job? = null
        var mediaCaption: MediaCaption? = null
        var previewThumbnail: PreviewThumbnail? = null
        var mediaPreviewDirty = true
        var sender: Sender? = null
        var draft = chat.draftMessage
        var unread = chat.unreadCount
        var mentions = chat.unreadMentionCount
        var reactions = chat.unreadReactionCount
        var reactionPreview: ReactionPreview? = null
        var markedUnread = chat.isMarkedAsUnread
        var notifications = chat.notificationSettings
        var blocked = chat.blockList is TdApi.BlockListMain
        val deletableForAll = privateUserId != null && chat.canBeDeletedForAllUsers
        val basicGroupId = (chat.type as? TdApi.ChatTypeBasicGroup)?.basicGroupId
        var row: ChatRow? = null
        var pinnedRow: ChatRow? = null
    }

    private data class Position(val entry: Entry, val order: Long, val pinned: Boolean)

    private class ChatListCache {
        val ordered = TreeSet(compareByDescending<Position> { it.order }.thenByDescending { it.entry.id })
        var rows: ImmutableList<ChatRow> = persistentListOf()
        var dirty = false
        var loaded = false
        var error: String? = null
        var loadJob: Job? = null
        var unread = 0
        var unreadUnmuted = 0
    }

    // Only the app's serialized TDLib dispatcher accesses these collections.
    private val chats = mutableMapOf<Long, Entry>()
    private val lists = mutableMapOf<ChatListId, ChatListCache>()
    private val userNames = mutableMapOf<Long, String>()
    private val chatsBySender = mutableMapOf<Sender, MutableSet<Entry>>()
    private val scopeMuted = mutableMapOf<NotificationScope, Boolean>()

    private var connectionStatus: Int? = null
    private var ready = false
    private var activated = false
    private var selectionLoaded = false
    private val preferenceIo = Dispatchers.IO.limitedParallelism(1)
    private val preferences by lazy {
        context.getSharedPreferences(client.slot.localName("chat_folders"), Context.MODE_PRIVATE)
    }
    private var preferredList: ChatListId? = null
    private var selected = ChatListId.Main
    private var visibleFolders = emptySet<ChatListId>()
    private var tabs = emptyList<ChatFolderTab>()
    private var folderInfos = emptyArray<TdApi.ChatFolderInfo>()
    private var enrichPreviews = false
    private var railDirty = false
    private var rail: ImmutableList<ChatFolderTab> = persistentListOf()
    private val defaultIcons = mutableMapOf<ChatListId, Int>()
    private var folderIconsJob: Job? = null
    private var notificationJob: Job? = null
    private var snapshotJob: Job? = null
    private var clock: ChatClock? = null
    private val selectionActions = Mutex()
    private val archiveKeeper = ArchiveKeeper(SystemClock::elapsedRealtime, keepArchived) { chatId ->
        scope.launch {
            try {
                client.send(TdApi.AddChatToList(chatId, TdApi.ChatListArchive()))
            } catch (error: TdException) {
                Log.w("ChatRepository", "Could not return a chat to the archive (${error.code})")
            }
        }
    }

    private val mutableState = MutableStateFlow(ChatListState())
    internal val state = mutableState.asStateFlow()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect(::handle)
        }
    }

    internal fun activate() {
        if (activated) return
        activated = true
        scope.launch {
            val stored = withContext(preferenceIo) {
                startupTrace("tg:ChatList.selectedFolder") {
                    ChatListId(preferences.getInt("selected_list", ChatListId.Main.value))
                }
            }
            preferredList = preferredList ?: stored
            selectionLoaded = true
            selectList(tabs.firstOrNull { it.id == preferredList }?.id ?: ChatListId.Main)
            loadVisibleChatLists()
            if (ready) loadNotificationScopes()
            scheduleSnapshot()
            initialDisplay.await()
            enrichPreviews = true
            loadDefaultIcons(folderInfos)
            for (entry in chats.values) entry.message?.let { loadAlbumPreview(entry, it) }
        }
    }

    private fun loadVisibleChatLists() {
        loadChats(selected)
        for (id in visibleFolders) if (list(id).error == null) loadChats(id)
    }

    private fun handle(update: TdApi.Update) {
        archiveKeeper.handle(update)
        when (update) {
            is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                is TdApi.AuthorizationStateReady -> if (!ready) {
                    ready = true
                    if (selectionLoaded) {
                        loadVisibleChatLists()
                        loadNotificationScopes()
                    }
                }
                is TdApi.AuthorizationStateLoggingOut -> {
                    scope.launch(preferenceIo) { preferences.edit().remove("selected_list").apply() }
                    reset()
                }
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
            is TdApi.UpdateOption -> if (update.name == "my_id") {
                chats[client.myUserId]?.let(::invalidate)
            }
            is TdApi.UpdateChatFolders -> updateFolders(update)
            is TdApi.UpdateUnreadChatCount -> updateUnreadCount(update)
            is TdApi.UpdateChatPosition -> chats[update.chatId]?.let { setPosition(it, update.position) }
            is TdApi.UpdateChatLastMessage -> updateChat(update.chatId) {
                setLastMessage(it, update.lastMessage)
                setPositions(it, update.positions)
            }
            is TdApi.UpdateChatDraftMessage -> updateChat(update.chatId) {
                it.draft = update.draftMessage
                setPositions(it, update.positions)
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
            is TdApi.UpdateMessageMentionRead -> updateChat(update.chatId) {
                it.mentions = update.unreadMentionCount
            }
            is TdApi.UpdateChatUnreadReactionCount -> updateChat(update.chatId) {
                it.reactions = update.unreadReactionCount
                if (!hasUnreadReactions(it.reactions)) it.reactionPreview = null
            }
            is TdApi.UpdateMessageUnreadReactions -> updateChat(update.chatId) {
                updateReactionPreview(it, update)
            }
            is TdApi.UpdateChatIsMarkedAsUnread -> updateChat(update.chatId) {
                it.markedUnread = update.isMarkedAsUnread
            }
            is TdApi.UpdateChatBlockList -> updateChat(update.chatId) {
                it.blocked = update.blockList is TdApi.BlockListMain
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
            is TdApi.UpdateMessageContent -> updateChat(update.chatId) { entry ->
                if (entry.message?.id == update.messageId) {
                    entry.content = update.newContent
                    entry.mediaPreviewDirty = true
                } else if (entry.albumParts.any { it.id == update.messageId }) {
                    entry.albumParts = entry.albumParts.map {
                        if (it.id == update.messageId) AlbumPreviewPart(it.id, update.newContent) else it
                    }
                    entry.mediaPreviewDirty = true
                } else return
            }
            is TdApi.UpdateDeleteMessages -> if (!update.fromCache) updateChat(update.chatId) { entry ->
                val removedPreview = entry.reactionPreview?.messageId?.let { it in update.messageIds } == true
                if (removedPreview) entry.reactionPreview = null
                if (entry.albumParts.isEmpty()) {
                    if (removedPreview) invalidate(entry)
                    return
                }
                val remaining = entry.albumParts.filterNot { it.id in update.messageIds }
                if (remaining.size == entry.albumParts.size && !removedPreview) return
                entry.albumParts = remaining
                entry.mediaPreviewDirty = true
            }
            is TdApi.UpdateMessageSendSucceeded -> updateLastMessage(update.message.chatId, update.oldMessageId) {
                setLastMessage(it, update.message)
            }
            is TdApi.UpdateMessageSendFailed -> updateLastMessage(update.message.chatId, update.oldMessageId) {
                setLastMessage(it, update.message)
            }
        }
    }

    internal fun retry(id: ChatListId) {
        scope.launch { loadChats(id) }
    }

    internal fun showPages(ids: Set<ChatListId>) {
        scope.launch {
            val visible = ids.filterTo(mutableSetOf()) { id -> tabs.any { it.id == id } }
            if (visibleFolders == visible) return@launch
            visibleFolders = visible
            for (id in visible) if (list(id).error == null) loadChats(id)
            scheduleSnapshot()
        }
    }

    internal fun select(id: ChatListId) {
        scope.launch {
            if (tabs.any { it.id == id } && selected != id) {
                rememberSelection(id)
                selectList(id)
            }
        }
    }

    internal suspend fun applySelection(list: ChatListId, ids: Set<Long>, action: ChatAction, muteFor: Int): Boolean =
        scope.async {
            selectionActions.withLock {
                var success = true
                suspend fun attempt(block: suspend () -> Unit) {
                    try {
                        block()
                    } catch (_: TdException) {
                        success = false
                    }
                }
                suspend fun send(request: TdApi.Function<TdApi.Ok>) = attempt { client.send(request) }

                val tdList = list.toTdList()
                for (id in ids) {
                    if (!ready) return@withLock false
                    val entry = chats[id] ?: continue
                    when (action) {
                        ChatAction.Mute -> send(TdApi.SetChatNotificationSettings(
                            id, entry.notifications.withMuteFor(muteFor, scopeMuted[entry.notificationScope])
                        ))
                        ChatAction.MarkRead -> {
                            entry.message?.id?.let { messageId ->
                                send(TdApi.ViewMessages(id, longArrayOf(messageId), TdApi.MessageSourceChatList(), true))
                            }
                            send(TdApi.ReadAllChatMentions(id))
                            send(TdApi.ReadAllChatReactions(id))
                            if (entry.markedUnread) send(TdApi.ToggleChatIsMarkedAsUnread(id, false))
                        }
                        ChatAction.MarkUnread -> send(TdApi.ToggleChatIsMarkedAsUnread(id, true))
                        ChatAction.Pin, ChatAction.Unpin -> {
                            val pinned = action == ChatAction.Pin
                            val position = entry.positions[list]
                            if (position != null && position.pinned != pinned) {
                                send(TdApi.ToggleChatIsPinned(tdList, id, pinned))
                            }
                        }
                        ChatAction.Archive, ChatAction.Unarchive -> {
                            val archive = action == ChatAction.Archive
                            if (entry.positions.containsKey(ChatListId.Archive) != archive) {
                                if (!archive) archiveKeeper.release(id)
                                val target = if (archive) ChatListId.Archive else ChatListId.Main
                                send(TdApi.AddChatToList(id, target.toTdList()))
                            }
                        }
                        ChatAction.Delete -> attempt { deleteChat(entry, forAll = false) }
                        ChatAction.DeleteForAll -> attempt { deleteChat(entry, forAll = entry.deletableForAll) }
                        ChatAction.Block, ChatAction.Unblock -> {
                            val userId = entry.privateUserId?.takeIf { it != client.myUserId } ?: continue
                            val list = TdApi.BlockListMain().takeIf { action == ChatAction.Block }
                            send(TdApi.SetMessageSenderBlockList(TdApi.MessageSenderUser(userId), list))
                        }
                    }
                }
                success
            }
        }.await()

    /** [forAll] never reaches groups: there it would delete the whole group for its members. */
    private suspend fun deleteChat(entry: Entry, forAll: Boolean) {
        when {
            entry.basicGroupId != null -> {
                // A group that was closed or upgraded can't be left, only taken out of the list.
                if (client.send(TdApi.GetBasicGroup(entry.basicGroupId)).isActive) client.send(TdApi.LeaveChat(entry.id))
                client.send(TdApi.DeleteChatHistory(entry.id, true, false))
            }
            entry.notificationScope != NotificationScope.Private -> client.send(TdApi.LeaveChat(entry.id))
            else -> client.send(TdApi.DeleteChatHistory(entry.id, true, forAll))
        }
    }

    internal fun onClockChanged() {
        scope.launch {
            discardFormattedRows()
            scheduleSnapshot()
        }
    }

    private fun list(id: ChatListId) = lists.getOrPut(id, ::ChatListCache)

    private fun loadChats(id: ChatListId) {
        if (!ready || !selectionLoaded) return
        val list = list(id)
        if (list.loaded || list.loadJob != null) return
        list.error = null
        scheduleSnapshot()
        list.loadJob = scope.launch {
            try {
                val tdList = id.toTdList()
                while (true) client.send(TdApi.LoadChats(tdList, 100))
            } catch (failure: TdException) {
                if (failure.code == 404) {
                    list.loaded = true
                } else {
                    list.error = context.getString(R.string.request_error, failure.code)
                }
            }
            list.loadJob = null
            if (id == selected || id in visibleFolders) scheduleSnapshot()
        }
    }

    private fun rememberSelection(id: ChatListId) {
        preferredList = id
        scope.launch(preferenceIo) { preferences.edit().putInt("selected_list", id.value).apply() }
    }

    private fun selectList(id: ChatListId) {
        if (selected == id) return
        selected = id
        if (list(id).error == null) loadChats(id)
        scheduleSnapshot()
    }

    private fun updateFolders(update: TdApi.UpdateChatFolders) {
        val folders = update.chatFolders.map { folder ->
            ChatFolderTab(ChatListId(folder.id), folder.name.text.text, folderIcon(folder.icon?.name), folder.colorId)
        }
        val newTabs = folders.toMutableList().apply {
            add(update.mainChatListPosition.coerceIn(0, size), ChatFolderTab(ChatListId.Main, "", ChatListId.Main.builtInFolderIcon()))
            add(ChatFolderTab(ChatListId.Archive, "", ChatListId.Archive.builtInFolderIcon()))
        }
        for (oldTab in tabs) {
            val id = oldTab.id
            if (id == ChatListId.Main || id == ChatListId.Archive || newTabs.any { it.id == id }) continue
            val removed = lists.remove(id) ?: continue
            removed.loadJob?.cancel()
            removed.ordered.forEach { it.entry.positions.remove(id) }
        }

        val preferred = preferredList ?: ChatListId.Main
        val next = if (newTabs.any { it.id == preferred }) preferred else ChatListId.Main
        if (preferred != next && tabs.any { it.id == preferred }) rememberSelection(next)
        tabs = newTabs
        visibleFolders = visibleFolders.filterTo(mutableSetOf()) { id -> newTabs.any { it.id == id } }
        selectList(next)
        folderInfos = update.chatFolders
        if (enrichPreviews) loadDefaultIcons(folderInfos)
        railDirty = true
        scheduleSnapshot()
    }

    private fun loadDefaultIcons(folders: Array<TdApi.ChatFolderInfo>) {
        folderIconsJob?.cancel()
        defaultIcons.clear()
        val missing = folders.filter { it.icon?.name.isNullOrBlank() }
        if (missing.isEmpty()) return
        folderIconsJob = scope.launch {
            for (info in missing) launch {
                try {
                    val folder = client.send(TdApi.GetChatFolder(info.id))
                    val icon = client.send(TdApi.GetChatFolderDefaultIconName(folder))
                    folderIcon(icon.name)?.let { drawable ->
                        defaultIcons[ChatListId(info.id)] = drawable
                        railDirty = true
                        scheduleSnapshot()
                    }
                } catch (_: TdException) {
                    // Keep the generic icon if the folder is no longer available.
                }
            }
        }
    }

    private fun updateUnreadCount(update: TdApi.UpdateUnreadChatCount) {
        val id = ChatListId.from(update.chatList) ?: return
        val list = list(id)
        if (list.unread == update.unreadCount && list.unreadUnmuted == update.unreadUnmutedCount) return
        list.unread = update.unreadCount
        list.unreadUnmuted = update.unreadUnmutedCount
        if (tabs.any { it.id == id }) {
            railDirty = true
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
        for (chat in chats.values) {
            if (chat.notificationScope == kind && chat.notifications.useDefaultMuteFor) invalidate(chat)
        }
    }

    private fun addChat(chat: TdApi.Chat) {
        val entry = Entry(chat)
        val old = chats.put(chat.id, entry)
        if (old != null) {
            for ((id, position) in old.positions) {
                lists.getValue(id).ordered.remove(position)
                invalidateList(id)
            }
            setLastMessage(old, null)
        }
        setPhoto(entry, chat.photo)
        setLastMessage(entry, chat.lastMessage)
        setPositions(entry, chat.positions)
        invalidateSender(Sender.Chat(chat.id))
    }

    private fun setPositions(entry: Entry, positions: Array<TdApi.ChatPosition>) {
        val current = entry.positions.iterator()
        while (current.hasNext()) {
            val (id, position) = current.next()
            if (positions.none { ChatListId.from(it.list) == id }) {
                current.remove()
                lists.getValue(id).ordered.remove(position)
                invalidateList(id)
                if (id == ChatListId.Archive) invalidate(entry)
            }
        }
        for (position in positions) setPosition(entry, position)
    }

    private fun setPosition(entry: Entry, position: TdApi.ChatPosition) {
        val id = ChatListId.from(position.list) ?: return
        val previous = entry.positions[id]
        if (position.order == 0L && previous == null) return
        if (previous?.order == position.order && previous.pinned == position.isPinned) return
        val list = list(id)
        if (previous != null) list.ordered.remove(previous)
        if (position.order == 0L) {
            entry.positions.remove(id)
        } else {
            val next = Position(entry, position.order, position.isPinned)
            entry.positions[id] = next
            list.ordered.add(next)
        }
        invalidateList(id)
        if (id == ChatListId.Archive && (previous == null || position.order == 0L)) invalidate(entry)
    }

    private fun invalidateList(id: ChatListId) {
        lists.getValue(id).dirty = true
        if (id == selected || id in visibleFolders) scheduleSnapshot()
    }

    private fun setPhoto(entry: Entry, photo: TdApi.ChatPhotoInfo?) {
        val file = photo?.small?.takeIf { it.id > 0 }
        file?.let(files::track)
        entry.avatarFileId = file?.id
    }

    private fun setLastMessage(entry: Entry, message: TdApi.Message?) {
        val previousMessage = entry.message
        val previousContent = entry.content
        if (message != null && message.id > (previousMessage?.id ?: 0L) &&
            entry.reactionPreview?.let { message.date.toLong() >= it.observedAt / 1000L } == true
        ) entry.reactionPreview = null
        entry.message = message
        entry.content = message?.content
        entry.mediaPreviewDirty = true
        if (message?.id != previousMessage?.id || message?.mediaAlbumId != previousMessage?.mediaAlbumId) {
            entry.albumJob?.cancel()
            entry.albumJob = null
            if (message?.mediaAlbumId != previousMessage?.mediaAlbumId) entry.albumParts = emptyList()
            if (message != null && message.mediaAlbumId != 0L) {
                entry.albumParts = entry.albumParts.filter { it.id < message.id }
                if (previousContent != null && previousMessage != null && previousMessage.id < message.id &&
                    previousMessage.mediaAlbumId == message.mediaAlbumId
                ) {
                    entry.albumParts += AlbumPreviewPart(previousMessage.id, previousContent)
                }
                if (enrichPreviews) loadAlbumPreview(entry, message)
            }
        }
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

    private fun loadAlbumPreview(entry: Entry, message: TdApi.Message) {
        if (message.mediaAlbumId == 0L) return
        entry.albumJob = scope.launch {
            val parts = client.previewAlbum(message)
            if (chats[entry.id] === entry && entry.message?.id == message.id && parts.isNotEmpty()) {
                entry.albumParts = (parts + entry.albumParts)
                    .associateBy(AlbumPreviewPart::id).values.sortedBy(AlbumPreviewPart::id)
                entry.mediaPreviewDirty = true
                invalidate(entry)
            }
        }
    }

    private fun updateReactionPreview(entry: Entry, update: TdApi.UpdateMessageUnreadReactions) {
        entry.reactions = update.unreadReactionCount
        val current = entry.reactionPreview
        val reactions = update.unreadReactions.orEmpty()
        if (!hasUnreadReactions(entry.reactions) || reactions.isEmpty()) {
            if (!hasUnreadReactions(entry.reactions) || current?.messageId == update.messageId) {
                entry.reactionPreview = null
            }
            return
        }
        val byKey = reactions.associateBy(TdApi.UnreadReaction::key)
        val sameMessage = current?.takeIf { it.messageId == update.messageId }
        val latest = byKey.entries.firstOrNull { it.key !in sameMessage?.reactions.orEmpty() }
        if (latest == null) {
            if (sameMessage != null && sameMessage.key in byKey) sameMessage.reactions = byKey.keys
            else entry.reactionPreview = null
            return
        }
        val candidate = ReactionPreview(
            update.messageId, System.currentTimeMillis(), byKey.keys, latest.key, latest.value.senderId, latest.value.type
        )
        entry.reactionPreview = candidate
        scope.launch {
            try {
                val name = when (val sender = candidate.sender) {
                    is TdApi.MessageSenderUser -> userNames[sender.userId]?.takeIf(String::isNotBlank) ?: run {
                        val user = client.send(TdApi.GetUser(sender.userId))
                        singleLine("${user.firstName} ${user.lastName}")
                    }
                    is TdApi.MessageSenderChat -> chats[sender.chatId]?.title?.takeIf(String::isNotBlank)
                        ?: singleLine(client.send(TdApi.GetChat(sender.chatId)).title)
                    else -> return@launch
                }
                if (name.isBlank() || entry.reactionPreview !== candidate) return@launch
                val message = entry.message?.takeIf { it.id == candidate.messageId }
                    ?: client.send(TdApi.GetMessage(entry.id, candidate.messageId))
                if (chats[entry.id] !== entry || entry.reactionPreview !== candidate) return@launch
                val content = (if (message.id == entry.message?.id) entry.content else message.content) ?: return@launch
                val emoji = ReactionText.emoji(client, candidate.type)
                if (chats[entry.id] !== entry || entry.reactionPreview !== candidate) return@launch
                candidate.text = ReactionText.describe(context, name, emoji, content)
                invalidate(entry)
            } catch (_: TdException) {
                // Keep the normal preview if the reactor or message cannot be resolved.
            }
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
        entry.pinnedRow = null
        entry.positions.keys.forEach(::invalidateList)
    }

    private fun discardFormattedRows() {
        for (entry in chats.values) {
            entry.row = null
            entry.pinnedRow = null
        }
        lists.values.forEach { it.dirty = true }
    }

    private fun scheduleSnapshot() {
        if (!selectionLoaded || snapshotJob != null) return
        snapshotJob = scope.launch {
            delay(16)
            startupTrace("tg:ChatList.snapshot") { publishSnapshot() }
            snapshotJob = null
        }
    }

    private fun publishSnapshot() {
        val now = ChatClock(ZoneId.systemDefault(), locale = context.resources.configuration.locales[0])
        if (clock != now) {
            clock = now
            discardFormattedRows()
        }
        val pages = persistentMapOf<ChatListId, ChatFolderPage>().builder()
        for (id in visibleFolders + selected) {
            val list = list(id)
            if (list.dirty) {
                list.rows = persistentListOf<ChatRow>().builder().apply {
                    for ((entry, _, pinned) in list.ordered) {
                        val row = entry.row ?: makeRow(entry, now).also { entry.row = it }
                        val displayRow = if (pinned) {
                            entry.pinnedRow ?: row.copy(pinned = true).also { entry.pinnedRow = it }
                        } else row
                        add(displayRow)
                    }
                }.build()
                list.dirty = false
            }
            pages[id] = ChatFolderPage(list.rows, !list.loaded && list.error == null, list.error)
        }
        if (railDirty) {
            rail = tabs.map { tab ->
                val counts = lists[tab.id]
                tab.copy(
                    icon = defaultIcons[tab.id] ?: tab.icon,
                    unread = counts?.unread ?: 0,
                    unreadUnmuted = counts?.unreadUnmuted ?: 0
                )
            }.toImmutableList()
            railDirty = false
        }
        mutableState.value = ChatListState(connectionStatus, selected, rail, pages.build())
    }

    private fun makeRow(entry: Entry, clock: ChatClock): ChatRow {
        val draft = entry.draft
        if (draft == null && entry.mediaPreviewDirty) {
            val content = entry.content
            entry.mediaCaption = content?.let {
                mediaCaption(context, it, entry.albumParts, entry.message?.mediaAlbumId?.let { id -> id != 0L } == true)
            }
            entry.previewThumbnail = if (entry.message?.selfDestructType == null) {
                (entry.albumParts.firstOrNull()?.content ?: content)?.let { thumbnailContent ->
                    thumbnailContent.previewThumbnail { entry.mediaCaption?.label ?: thumbnailContent.preview(context) }
                }
            } else {
                null
            }
            entry.mediaPreviewDirty = false
        }
        val media = entry.mediaCaption.takeIf { draft == null }
        val thumbnail = entry.previewThumbnail.takeIf { draft == null }
        val body = when {
            thumbnail != null && media != null -> media.caption
            media != null -> media.text(context)
            else -> entry.content?.preview(context).orEmpty()
        }
        val sender = when (val author = entry.sender) {
            Sender.Self -> context.getString(R.string.you)
            is Sender.User -> userNames[author.id]?.ifBlank { context.getString(R.string.user_unknown) } ?: context.getString(R.string.user_unknown)
            is Sender.Chat -> chats[author.id]?.title?.ifBlank { context.getString(R.string.sender_unknown) } ?: context.getString(R.string.sender_unknown)
            null -> null
        }
        val preview = draft?.preview(context) ?: if (body.isNotEmpty() && sender != null) context.getString(R.string.author_preview, sender, body) else body
        val accent = if (media != null && thumbnail == null) {
            val bodyStart = preview.lastIndexOf(body)
            val labelStart = body.indexOf(media.label)
            if (bodyStart >= 0 && labelStart >= 0) {
                val start = bodyStart + labelStart
                start until (start + media.label.length)
            } else null
        } else null
        val reaction = entry.reactionPreview
        val reactionPreview = unreadReactionPreview(
            entry.reactions, reaction?.observedAt, entry.message?.date ?: 0, draft != null, reaction?.text
        )
        val unread = when {
            entry.unread > 0 && entry.mentions > 0 -> context.getString(R.string.mention_count, entry.unread.grouped())
            entry.unread > 0 -> entry.unread.grouped()
            entry.mentions > 0 -> context.getString(R.string.mention_badge)
            entry.markedUnread -> context.getString(R.string.unread_badge)
            else -> null
        }
        val muted = if (entry.notifications.useDefaultMuteFor) {
            scopeMuted[entry.notificationScope] == true
        } else {
            entry.notifications.muteFor > 0
        }

        val saved = entry.privateUserId == client.myUserId
        val title = if (saved) context.getString(R.string.saved_messages)
            else entry.title.ifBlank { context.getString(R.string.untitled_chat) }
        return ChatRow(
            id = entry.id,
            title = title,
            preview = reactionPreview ?: preview,
            time = clock.time(draft?.date ?: entry.message?.date ?: 0),
            avatar = ChatAvatar(
                entry.avatarFileId.takeUnless { saved }, chatInitials(context, title), Math.floorMod(entry.id.hashCode(), 8), saved
            ),
            unread = unread,
            muted = muted,
            pinned = false,
            draft = draft != null,
            archived = ChatListId.Archive in entry.positions,
            unreadChannel = entry.notificationScope == NotificationScope.Channel && entry.unread > 0,
            previewThumbnail = thumbnail.takeIf { reactionPreview == null },
            previewAccent = accent.takeIf { reactionPreview == null },
            unreadReactions = entry.reactions,
            unreadCount = entry.unread,
            unreadMentions = entry.mentions,
            blocked = entry.blocked,
            leavable = entry.notificationScope != NotificationScope.Private,
            deletableForAll = entry.deletableForAll
        )
    }

    private fun reset() {
        archiveKeeper.clear()
        ready = false
        connectionStatus = null
        preferredList = null
        selected = ChatListId.Main
        visibleFolders = emptySet()
        tabs = emptyList()
        railDirty = true
        defaultIcons.clear()
        folderIconsJob?.cancel()
        notificationJob?.cancel()
        lists.values.forEach { it.loadJob?.cancel() }
        lists.clear()
        chats.values.forEach { it.albumJob?.cancel() }
        chats.clear()
        userNames.clear()
        chatsBySender.clear()
        scopeMuted.clear()
        scheduleSnapshot()
    }
}
