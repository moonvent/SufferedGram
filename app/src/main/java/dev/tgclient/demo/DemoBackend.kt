package dev.tgclient.demo

import dev.tgclient.archive.MessageArchive
import dev.tgclient.calls.CallsFeature
import dev.tgclient.td.TdBackend
import dev.tgclient.td.TdException
import dev.tgclient.webapps.DEMO_WEB_APP
import java.io.File as DiskFile
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi.*
import org.drinkless.tdlib.TdApi.Function

internal class DemoBackend(
    private val scope: CoroutineScope,
    private val files: DemoFiles,
    private val storage: DemoStorage? = null,
    private val now: () -> Int = { (System.currentTimeMillis() / 1000).toInt() },
    private val inBackground: () -> Boolean = { false },
    private val log: (String) -> Unit = {},
    private val loadText: () -> DemoText
) : TdBackend {
    private val mutex = Mutex()
    private lateinit var model: DemoSeed
    private lateinit var emit: (Update) -> Unit
    private val recent = linkedSetOf<Long>()
    private val unsupported = mutableSetOf<String>()
    private var nextId = 0L
    private var dirty = false
    private var closed = false
    private var nextReply = 0
    private var nextNotification = 1
    private val notifications = linkedMapOf<Int, Long>()

    suspend fun prepare() = withContext(Dispatchers.IO) {
        model = DemoSeed(files, loadText(), now())
        val saved = storage?.restore(model, files)
        recent.addAll(saved?.recent.orEmpty())
        val nextFromHistory = model.chats.values.maxOf { chat -> chat.messages.maxOfOrNull { it.id } ?: 0L } + 2
        nextId = maxOf(nextFromHistory, saved?.nextId ?: 0L)
    }

    fun seedArchive(archive: MessageArchive) {
        val chat = model.chats.getValue(DemoStudio)
        val previous = model.previousEdit
        chat.history.firstOrNull { it.id == previous.id }?.let {
            archive.seen(arrayOf(chat.message(previous.copy(date = it.date)), chat.message(it)))
        }
        val deleted = chat.message(model.deletedExample)
        archive.seenDeletion(deleted, deleted.content, deleted.editDate)
    }

    override fun start(update: (Update) -> Unit) {
        emit = update
        emit(UpdateAuthorizationState(AuthorizationStateReady()))
        emit(UpdateOption("my_id", OptionValueInteger(DemoMe)))
        emit(UpdateConnectionState(ConnectionStateReady()))
        for (user in model.users.values) emit(UpdateUser(user))
        for (group in model.groups.values) emit(UpdateBasicGroup(group))
        for (channel in model.channels.values) emit(UpdateSupergroup(channel))
        for (chat in model.chats.values) {
            emit(UpdateNewChat(chat.toTd(now())))
            chat.positions().forEach { emit(UpdateChatPosition(chat.id, it)) }
            chat.messages.filter { it.schedule != 0 }.forEach { schedule(chat.id, it) }
            if (chat.muted(now()) && chat.muteUntil != Long.MAX_VALUE) scheduleUnmute(chat)
        }
        emit(UpdateChatFolders(model.folders, 0, false))
        emitCounts()
    }

    override suspend fun send(function: Function<*>): Object = withContext(Dispatchers.Default) {
        mutex.withLock {
            if (closed) return@withLock Error(500, "Demo client is closed")
            try {
                val result = respond(function)
                persist()
                result
            } catch (error: TdException) {
                Error(error.code, error.message)
            } catch (_: IOException) {
                Error(500, "DEMO_STORAGE_ERROR")
            }
        }
    }

    suspend fun close() = mutex.withLock { closed = true }

    private suspend fun persist() {
        if (!dirty) return
        if (storage != null) withContext(Dispatchers.IO) { storage.save(model, files, nextId, recent) }
        dirty = false
    }

    private fun chat(id: Long) = model.chats[id] ?: missing()
    private fun user(id: Long) = model.users[id] ?: missing()
    private fun DemoChat.record(id: Long) = messages.firstOrNull { it.id == id || it.pendingId != 0L && it.pendingId == id } ?: missing()
    private fun missing(): Nothing = throw TdException(404, "DEMO_NOT_FOUND")
    private fun invalid(): Nothing = throw TdException(400, "DEMO_INVALID_REQUEST")

    private fun unsupported(function: Function<*>): Error {
        val name = function.javaClass.simpleName
        if (unsupported.add(name)) log("Unsupported function: $name")
        return Error(400, "DEMO_UNSUPPORTED")
    }

    private suspend fun respond(function: Function<*>): Object = when (function) {
        is GetMe -> user(DemoMe)
        is GetUser -> user(function.userId)
        is GetChat -> chat(function.chatId).toTd(now())
        is CreatePrivateChat -> chat(function.userId).toTd(now())
        is GetBasicGroup -> model.groups[function.basicGroupId] ?: missing()
        is GetBasicGroupFullInfo -> model.groupInfo[function.basicGroupId] ?: missing()
        is GetSupergroup -> model.channels[function.supergroupId] ?: missing()
        is GetSupergroupFullInfo -> channelInfo(function.supergroupId)
        is GetUserFullInfo -> userInfo(function.userId)
        is GetCallbackQueryAnswer -> demoCallback(function)
        is SetName -> changeMe { firstName = function.firstName; lastName = function.lastName }
        is SetBio -> {
            bio = function.bio
            Ok()
        }
        is SetProfilePhoto -> {
            val picture = function.photo as? InputChatPhotoStatic ?: invalid()
            val file = withContext(Dispatchers.IO) { files.import(picture.photo) } ?: invalid()
            changeMe { profilePhoto = ProfilePhoto(allocateId(), file, file, null, false, false) }
        }
        is DeleteProfilePhoto -> changeMe { profilePhoto = null }
        is GetSavedAnimations -> Animations(savedGifs.toTypedArray())
        is AddSavedAnimation -> {
            val id = (function.animation as? InputFileId)?.id
            val gif = model.chats.values.flatMap { it.messages }.firstNotNullOfOrNull { record ->
                (record.content as? MessageAnimation)?.animation?.takeIf { it.animation.id == id }
            } ?: invalid()
            savedGifs.removeAll { it.animation.id == id }
            savedGifs.add(0, gif)
            savedGifsChanged()
        }
        is RemoveSavedAnimation -> {
            val id = (function.animation as? InputFileId)?.id
            savedGifs.removeAll { it.animation.id == id }
            savedGifsChanged()
        }
        is OpenWebApp -> WebAppInfo(1, WebAppUrl(DEMO_WEB_APP, true))
        is CloseWebApp -> Ok()
        is CanBotSendMessages -> missing()
        is AllowBotToSendMessages -> Ok()
        is GetUserProfilePhotos -> userPhotos(function.userId, function.offset, function.limit)
        is GetGroupsInCommon -> {
            val ids = commonGroups(function.userId).dropWhile { it <= function.offsetChatId }
            chatIds(ids, function.limit)
        }
        is CanSendMessageToUser -> CanSendMessageToUserResultOk()
        is GetOption -> when (function.name) {
            "my_id" -> OptionValueInteger(DemoMe)
            "is_premium" -> OptionValueBoolean(false)
            "can_set_new_chat_privacy_settings" -> OptionValueBoolean(true)
            "default_reaction" -> OptionValueString("👍")
            "animation_search_bot_username" -> OptionValueString("demo_bot")
            "poll_answer_count_max" -> OptionValueInteger(12)
            "poll_open_period_max" -> OptionValueInteger(600)
            else -> OptionValueEmpty()
        }
        is OpenChat -> {
            if (function.chatId == DemoAlex && !chat(DemoAlex).blocked) {
                emit(UpdateChatAction(DemoAlex, null, MessageSenderUser(DemoAlex), ChatActionTyping()))
            }
            Ok()
        }
        is SetOption, is CloseChat, is SendChatAction, is CancelDownloadFile -> Ok()
        is GetScopeNotificationSettings -> ScopeNotificationSettings().apply { showPreview = true }
        is GetChatFolder -> folder(function.chatFolderId)
        is CreateChatFolder -> saveFolder(null, function.folder)
        is EditChatFolder -> saveFolder(function.chatFolderId, function.folder)
        is DeleteChatFolder -> {
            folder(function.chatFolderId)
            editedFolders -= function.chatFolderId
            showFolders(model.folders.filter { it.id != function.chatFolderId })
            Ok()
        }
        is GetChatFolderDefaultIconName -> function.folder.icon
        // Every list's positions were emitted on startup. 404 is TDLib's end of list.
        is LoadChats -> Error(404, "All chats are loaded")
        is GetChats -> {
            val list = function.chatList ?: ChatListMain()
            val key = list.key()
            val chats = model.chats.values.filter { item -> item.lists().any { it.key() == key } }
                .sortedByDescending { it.position(list).order }
            chatIds(chats.map { it.id }, function.limit)
        }
        is GetChatHistory -> with(chat(function.chatId)) {
            historyPage(history, function.fromMessageId, function.offset, function.limit)
        }
        is GetMessageThread -> {
            val thread = model.commentThread
            val record = chat(function.chatId).record(function.messageId)
            if (!thread.isRoot(function.chatId, record.id) || thread.root == null) missing()
            thread.info()
        }
        is GetMessageThreadHistory -> {
            val thread = requireThread(function.chatId, function.messageId)
            thread.discussion.historyPage(
                listOf(checkNotNull(thread.root)) + thread.replies, function.fromMessageId, function.offset, function.limit
            )
        }
        is GetMessage -> with(chat(function.chatId)) { message(record(function.messageId)) }
        is GetChatPinnedMessage -> with(chat(function.chatId)) { message(history.lastOrNull { it.pinned } ?: missing()) }
        is GetRepliedMessage -> with(chat(function.chatId)) { message(record(record(function.messageId).reply)) }
        is GetMessageProperties -> properties(function.chatId, chat(function.chatId).record(function.messageId))
        is GetChatScheduledMessages -> with(chat(function.chatId)) { messagesResult(messages.filter { it.schedule != 0 }) }
        is SearchChatMessages -> searchInChat(function)
        is GetChatMessageCounts -> with(chat(function.chatId)) {
            ChatMessageCounts(function.filters.map { filter -> history.count { matches(it, "", filter, readInbox) } }.toIntArray())
        }
        is SearchMessages -> searchMessages(function)
        is SearchPublicMessagesByTag -> searchPublicPosts(function)
        is SearchChats -> searchChats(function.query, function.limit, recentWhenBlank = true)
        is SearchChatsOnServer -> searchChats(function.query, function.limit)
        is SearchPublicChats -> searchChats(function.query, 20, publicOnly = true)
        is SearchPublicChat -> model.chats.values.firstOrNull { username(it).equals(function.username, true) }?.toTd(now()) ?: missing()
        is GetInternalLinkType -> function.link.removePrefix("https://t.me/").takeIf { it != function.link && '/' !in it }
            ?.let { InternalLinkTypePublicChat(it, "", false, "") } ?: missing()
        // GIF search needs the network.
        is GetInlineQueryResults -> InlineQueryResults(0L, null, emptyArray(), "")
        is GetContacts -> model.users.values.filter { it.isContact }.map { it.id }.let { Users(it.size, it.toLongArray()) }
        is CheckChatUsername -> when {
            !Regex("[A-Za-z]\\w{4,31}").matches(function.username) -> CheckChatUsernameResultUsernameInvalid()
            model.chats.values.any { username(it).equals(function.username, true) } -> CheckChatUsernameResultUsernameOccupied()
            else -> CheckChatUsernameResultOk()
        }
        is CreateNewBasicGroupChat -> {
            val members = listOf(DemoMe) + function.userIds.asList()
            val id = createdChatId()
            val group = BasicGroup(id, members.size, ChatMemberStatusCreator(false, true), true, 0)
            model.groups[id] = group
            model.createdDescriptions[id] = ""
            model.groupInfo[id] = BasicGroupFullInfo().apply {
                description = ""
                creatorUserId = DemoMe
                this.members = members.map { ChatMember(MessageSenderUser(it), "", DemoMe, now(), ChatMemberStatusMember()) }
                    .toTypedArray()
                botCommands = emptyArray()
            }
            emit(UpdateBasicGroup(group))
            addChat(DemoChat(id, ChatTypeBasicGroup(id), function.title, null, 2), MessageBasicGroupChatCreate(function.title, function.userIds))
            CreatedBasicGroupChat(id, FailedToAddMembers(emptyArray()))
        }
        is CreateNewSupergroupChat -> {
            if (!function.isChannel) invalid()
            val id = createdChatId()
            val channel = Supergroup().apply {
                this.id = id
                date = now()
                memberCount = 1
                status = ChatMemberStatusCreator(false, true)
                isChannel = true
            }
            model.channels[id] = channel
            model.createdDescriptions[id] = function.description
            emit(UpdateSupergroup(channel))
            addChat(DemoChat(id, ChatTypeSupergroup(id, true), function.title, null, 3), MessageSupergroupChatCreate(function.title))
        }
        is SetSupergroupUsername -> {
            val channel = model.channels[function.supergroupId] ?: missing()
            channel.usernames = Usernames(arrayOf(function.username), emptyArray(), function.username, emptyArray(), "")
            emit(UpdateSupergroup(channel))
            Ok()
        }
        is SetChatDescription -> {
            if (!chat(function.chatId).temporary) invalid()
            model.createdDescriptions[function.chatId] = function.description
            model.groupInfo[function.chatId]?.description = function.description
            Ok()
        }
        is SetChatPhoto -> {
            val chat = chat(function.chatId).also { if (!it.temporary) invalid() }
            val photo = (function.photo as? InputChatPhotoStatic)?.photo ?: invalid()
            chat.avatar = withContext(Dispatchers.IO) { files.import(photo) } ?: invalid()
            emit(UpdateChatPhoto(chat.id, chat.toTd(now()).photo))
            Ok()
        }
        is SearchChatMembers -> {
            val members = model.groupInfo[function.chatId]?.members.orEmpty().filter { member ->
                val user = model.users[(member.memberId as? MessageSenderUser)?.userId] ?: return@filter false
                val names = listOf(user.firstName, user.lastName) + user.usernames?.activeUsernames.orEmpty()
                names.any { it.startsWith(function.query, true) }
            }
            ChatMembers(members.size, members.take(function.limit.coerceAtLeast(0)).toTypedArray())
        }
        is SearchContacts -> {
            val users = model.users.values.filter { it.id != DemoMe && "${it.firstName} ${it.lastName}".contains(function.query, true) }
            Users(users.size, users.take(function.limit.coerceAtLeast(0)).map { it.id }.toLongArray())
        }
        is AddRecentlyFoundChat -> {
            chat(function.chatId)
            recent.remove(function.chatId)
            recent.add(function.chatId)
            if (recent.size > 10) recent.remove(recent.first())
            changed()
        }
        is RemoveRecentlyFoundChat -> {
            recent.remove(function.chatId)
            changed()
        }
        is GetFile -> files.get(function.fileId) ?: missing()
        is GetMapThumbnailFile -> files.map(function)
        is GetUserLink -> UserLink("https://t.me/${user(DemoMe).usernames.activeUsernames.first()}", 0, false)
        is DownloadFile -> files.get(function.fileId) ?: missing()
        is GetFileDownloadedPrefixSize -> {
            val file = files.get(function.fileId) ?: missing()
            FileDownloadedPrefixSize((file.size - function.offset).coerceAtLeast(0))
        }
        is ReadFilePart -> {
            val file = files.get(function.fileId) ?: missing()
            if (function.offset < 0 || function.count < 0) invalid()
            withContext(Dispatchers.IO) {
                RandomAccessFile(file.local.path, "r").use { input ->
                    val count = minOf(function.count, (input.length() - function.offset).coerceAtLeast(0), 1024L * 1024)
                    input.seek(function.offset)
                    Data(ByteArray(count.toInt()).also(input::readFully))
                }
            }
        }
        is GetStorageStatisticsFast -> StorageStatisticsFast(files.all().sumOf { it.size }, files.all().size, 0, 0, 0)
        is GetStorageStatistics -> StorageStatistics(files.all().sumOf { it.size }, files.all().size, emptyArray())
        is OptimizeStorage -> StorageStatistics(0, 0, emptyArray())
        is GetTrendingStickerSets -> TrendingStickerSets(0, emptyArray(), false)
        is GetInstalledStickerSets -> StickerSets(0, emptyArray())
        is GetRecentStickers, is GetFavoriteStickers, is GetCustomEmojiStickers, is GetStickers, is SearchStickers ->
            Stickers(emptyArray())
        is SearchEmojis -> EmojiKeywords(
            demoEmoji.filterKeys { it.startsWith(function.text, true) }
                .flatMap { (keyword, emoji) -> emoji.map { EmojiKeyword(it, keyword) } }.toTypedArray()
        )
        is GetKeywordEmojis -> Emojis(demoEmoji[function.text.lowercase()].orEmpty().toTypedArray())
        is GetTextEntities -> TextEntities(demoEntities(function.text))
        is GetMessageAvailableReactions -> {
            chat(function.chatId).record(function.messageId)
            val reactions = listOf("👍", "❤", "🔥", "🎉", "👏", "😊", "🤔")
            AvailableReactions(reactions.map { AvailableReaction(ReactionTypeEmoji(it), false) }.toTypedArray(),
                emptyArray(), emptyArray(), false, false, null)
        }
        is GetMessageAddedReactions -> reactionPeople(function)
        is GetPollVoters -> pollVoters(function)
        is SendMessage -> {
            val chat = writable(function.chatId)
            val content = inputContent(function.inputMessageContent)
            enqueue(chat, listOf(content), function.replyTo, function.options,
                thread = threadId(chat.id, function.topicId)).messages.single()
        }
        is SendMessageAlbum -> {
            val chat = writable(function.chatId)
            if (function.inputMessageContents.isEmpty()) invalid()
            enqueue(chat, function.inputMessageContents.map { inputContent(it) }, function.replyTo, function.options,
                asAlbum = true, thread = threadId(chat.id, function.topicId))
        }
        is ForwardMessages -> forward(function)
        is EditMessageText -> {
            val record = chat(function.chatId).record(function.messageId)
            if (!record.outgoing || record.content !is MessageText) invalid()
            edit(function.chatId, function.messageId, inputContent(function.inputMessageContent))
        }
        is EditMessageCaption -> editCaption(function)
        is EditMessageSchedulingState -> changeSchedule(function)
        is DeleteMessages -> delete(function)
        is PinChatMessage -> pin(function.chatId, function.messageId, true)
        is UnpinChatMessage -> pin(function.chatId, function.messageId, false)
        is AddMessageReaction -> react(function.chatId, function.messageId, function.reactionType, true)
        is RemoveMessageReaction -> react(function.chatId, function.messageId, function.reactionType, false)
        is SetPollAnswer -> vote(function)
        is StopPoll -> changePoll(function.chatId, function.messageId) { poll -> poll.copyWith(closed = true) }
        is AddPollOption -> addPollOption(function)
        is ViewMessages -> if (!function.forceRead && inBackground()) Ok() else view(function.chatId, function.messageIds)
        is ReadAllChatMentions -> clearMentions(chat(function.chatId))
        is ReadAllChatReactions -> clearReactions(chat(function.chatId)) { true }
        is OpenMessageContent -> {
            chat(function.chatId).record(function.messageId)
            emit(UpdateMessageContentOpened(function.chatId, function.messageId))
            Ok()
        }
        is ToggleChatIsMarkedAsUnread -> {
            val chat = chat(function.chatId)
            chat.manualUnread = function.isMarkedAsUnread
            emit(UpdateChatIsMarkedAsUnread(chat.id, chat.manualUnread))
            emitCounts()
            changed()
        }
        is ToggleChatIsPinned -> {
            val chat = chat(function.chatId)
            val list = function.chatList ?: ChatListMain()
            if (function.isPinned) chat.folderPins.add(list.key()) else chat.folderPins.remove(list.key())
            if (chat.lists().any { it.key() == list.key() }) emit(UpdateChatPosition(chat.id, chat.position(list)))
            changed()
        }
        is AddChatToList -> archive(chat(function.chatId), function.chatList is ChatListArchive)
        is SetChatNotificationSettings -> mute(chat(function.chatId), function.notificationSettings)
        is LeaveChat -> {
            val chat = chat(function.chatId).also { if (it.type is ChatTypePrivate) invalid() }
            remove(chat)
        }
        is DeleteChatHistory -> {
            val chat = chat(function.chatId).also { if (it.type is ChatTypeSupergroup) invalid() }
            val ids = chat.messages.map { it.id }.toLongArray()
            if (ids.isNotEmpty()) delete(DeleteMessages(chat.id, ids, function.revoke))
            if (function.removeFromChatList) remove(chat) else changed()
        }
        is SetMessageSenderBlockList -> {
            val id = (function.senderId as? MessageSenderUser)?.userId ?: invalid()
            val chat = moderationChat(id)
            chat.blocked = function.blockList is BlockListMain
            emit(UpdateChatBlockList(id, BlockListMain().takeIf { chat.blocked }))
            if (id == DemoAlex && chat.blocked) {
                emit(UpdateChatAction(id, null, MessageSenderUser(id), ChatActionCancel()))
                clearNotifications { true }
            }
            changed()
        }
        is ReportChat -> {
            val chat = moderationChat(function.chatId)
            if (function.messageIds.isEmpty()) ReportChatResultMessagesRequired()
            else {
                if (function.messageIds.any { chat.record(it).outgoing }) invalid()
                ReportChatResultOk()
            }
        }
        is SetChatDraftMessage -> {
            val chat = chat(function.chatId)
            if (threadId(chat.id, function.topicId) != 0L) chat.threadDraft = function.draftMessage
            else {
                chat.draft = function.draftMessage
                emit(UpdateChatDraftMessage(chat.id, chat.draft, chat.positions()))
            }
            changed()
        }
        is RemoveNotificationGroup -> {
            if (function.notificationGroupId == DemoAlex.toInt()) clearNotifications { it <= function.maxNotificationId }
            Ok()
        }
        is GetBlockedMessageSenders -> {
            val blocked = model.chats.values.filter { it.blocked }.map { MessageSenderUser(it.id) }
            MessageSenders(blocked.size, blocked.drop(function.offset).take(function.limit).toTypedArray())
        }
        is GetSuitablePersonalChats ->
            chatIds(model.channels.values.filter { it.status is ChatMemberStatusCreator && it.usernames != null }.map { it.id }, 100)
        else -> account.respond(function) ?: CallsFeature.demoResponse(function) ?: unsupported(function)
    }

    // Edits of the profile and saved GIFs last until the app restarts.
    private var bio: String? = null
    private val account = DemoAccount(now, emit = { emit(it) }, me = { user(DemoMe) })
    private val editedFolders = mutableMapOf<Int, ChatFolder>()
    private val savedGifs = mutableListOf<Animation>()

    private fun savedGifsChanged(): Ok {
        emit(UpdateSavedAnimations(savedGifs.map { it.animation.id }.toIntArray()))
        return Ok()
    }

    private fun changeMe(change: User.() -> Unit): Ok {
        emit(UpdateUser(user(DemoMe).apply(change)))
        return Ok()
    }

    private fun createdChatId() = maxOf(DemoDiscussion, model.chats.keys.max()) + 1

    private fun addChat(chat: DemoChat, created: MessageContent): Chat {
        chat.temporary = true
        chat.messages += DemoMessage(allocateId(), DemoMe, now(), created)
        model.chats[chat.id] = chat
        return chat.toTd(now()).also { emit(UpdateNewChat(it)) }
    }

    private fun changed(): Ok {
        dirty = true
        return Ok()
    }

    private fun allocateId(): Long = nextId.also { nextId += 2 }

    private fun DemoChat.messagesResult(items: List<DemoMessage>) = Messages(items.size, items.map(::message).toTypedArray())

    private fun DemoChat.historyPage(items: List<DemoMessage>, from: Long, offset: Int, limit: Int): Messages {
        val size = limit.coerceAtMost(100)
        if (size < 1 || offset !in maxOf(-99, -size)..0 || from < 0) invalid()
        return Messages(items.size, demoHistory(items, from, offset, size).map(::message).toTypedArray())
    }

    private fun requireThread(chatId: Long, id: Long): DemoCommentThread =
        model.commentThread.takeIf { it.discussion.id == chatId && it.rootId == id && it.root != null } ?: missing()

    private fun threadId(chatId: Long, topic: MessageTopic?): Long =
        (topic as? MessageTopicThread)?.let { requireThread(chatId, it.messageThreadId).rootId } ?: 0L

    private fun publishThread(chat: DemoChat) {
        val thread = model.commentThread
        if (chat.id != thread.discussion.id) return
        val root = thread.root
        if (root != null) emit(UpdateMessageInteractionInfo(chat.id, root.id, chat.message(root).interactionInfo))
        val channel = this.chat(thread.channelId)
        val post = channel.history.firstOrNull { it.id == thread.postId } ?: return
        emit(UpdateMessageInteractionInfo(channel.id, post.id, channel.message(post).interactionInfo))
    }

    private fun chatIds(ids: List<Long>, limit: Int) = Chats(ids.size, ids.take(limit.coerceAtLeast(0)).toLongArray())

    private fun saveFolder(existing: Int?, folder: ChatFolder): ChatFolderInfo {
        existing?.let(::folder)
        if (folder.name.text.text.isBlank()) invalid()
        val id = existing ?: ((model.folders.maxOfOrNull { it.id } ?: 0) + 1)
        val icon = folder.icon ?: ChatFolderIcon("Custom")
        val info = ChatFolderInfo(id, folder.name, icon, folder.colorId, false, false)
        editedFolders[id] = folder
        for (chat in model.chats.values) if (chat.id in folder.pinnedChatIds) chat.folderPins += id else chat.folderPins -= id
        showFolders(if (existing == null) model.folders.toList() + info else model.folders.map { if (it.id == id) info else it })
        return info
    }

    private fun showFolders(folders: List<ChatFolderInfo>) {
        model.folders = folders.toTypedArray()
        emit(UpdateChatFolders(model.folders, 0, false))
        val ids = folders.map { it.id }
        for (chat in model.chats.values) {
            val before = chat.lists()
            chat.folders = ids.filterTo(mutableSetOf()) { id -> editedFolders[id]?.holds(chat) ?: (id in chat.folders) }
            val now = chat.lists().map { it.key() }
            before.filter { it.key() !in now }.forEach { list ->
                emit(UpdateChatRemovedFromList(chat.id, list))
                emit(UpdateChatPosition(chat.id, ChatPosition(list, 0, false, null)))
            }
            val known = before.map { it.key() }
            chat.lists().filter { it.key() !in known }.forEach { emit(UpdateChatAddedToList(chat.id, it)) }
            chat.positions().forEach { emit(UpdateChatPosition(chat.id, it)) }
        }
        emitCounts()
    }

    /** Muted and read chats are judged when the folder is saved, unlike on a real account. */
    private fun ChatFolder.holds(chat: DemoChat): Boolean {
        if (chat.id in pinnedChatIds || chat.id in includedChatIds) return true
        if (chat.id in excludedChatIds || excludeMuted && chat.muted(now()) || excludeRead && chat.unread == 0) return false
        val person = model.users[chat.id]
        return when {
            person == null -> if (chat.id in model.channels) includeChannels else includeGroups
            person.type is UserTypeBot -> includeBots
            else -> if (person.isContact) includeContacts else includeNonContacts
        }
    }

    private fun folder(id: Int): ChatFolder {
        val info = model.folders.firstOrNull { it.id == id } ?: missing()
        editedFolders[id]?.let { return it }
        return ChatFolder().apply {
            name = info.name
            icon = info.icon
            colorId = info.colorId
            val members = model.chats.values.filter { !it.archived && id in it.folders }
            pinnedChatIds = members.filter { id in it.folderPins }.map { it.id }.toLongArray()
            includedChatIds = members.filterNot { id in it.folderPins }.map { it.id }.toLongArray()
            excludedChatIds = longArrayOf()
            excludeArchived = true
        }
    }

    private fun commonGroups(userId: Long) = model.groupInfo.filterValues { group ->
        group.members.any { (it.memberId as? MessageSenderUser)?.userId == userId }
    }.keys.toList()

    private fun userInfo(id: Long): UserFullInfo {
        user(id)
        return UserFullInfo().apply {
            bio = formatted(if (id == DemoMe) this@DemoBackend.bio ?: model.text.details[0] else model.text.details[0])
            groupInCommonCount = commonGroups(id).size
            if (id == DemoMe) {
                birthdate = account.birthdate
                personalChatId = account.personalChat
            }
            if (id == DemoBot) botInfo = BotInfo().apply {
                description = model.text.botDescription
                shortDescription = description
                commands = listOf("start", "help", "menu").zip(model.text.botCommandDescriptions)
                    .map { (command, label) -> BotCommand(command, label, false) }.toTypedArray()
            }
        }
    }

    private fun demoCallback(request: GetCallbackQueryAnswer): CallbackQueryAnswer {
        if (request.chatId != DemoBot) invalid()
        val message = chat(DemoBot).let { it.message(it.record(request.messageId)) }
        val payload = request.payload as? CallbackQueryPayloadData ?: invalid()
        val keyboard = message.replyMarkup as? ReplyMarkupInlineKeyboard ?: invalid()
        val matches = keyboard.rows.any { row ->
            row.any { (it.type as? InlineKeyboardButtonTypeCallback)?.data?.contentEquals(payload.data) == true }
        }
        if (!matches) invalid()
        val alert = payload.data.contentEquals(byteArrayOf(2))
        return CallbackQueryAnswer(if (alert) model.text.botAlert else model.text.botCallback, alert, "")
    }

    private fun userPhotos(id: Long, offset: Int, limit: Int): ChatPhotos {
        val photo = user(id).profilePhoto ?: return ChatPhotos(0, emptyArray())
        val sizes = arrayOf(PhotoSize("x", photo.big, 320, 320, intArrayOf()))
        val photos = if (offset == 0 && limit > 0) arrayOf(ChatPhoto(photo.id, 0, null, sizes, null, null, null)) else emptyArray()
        return ChatPhotos(1, photos)
    }

    private fun channelInfo(id: Long): SupergroupFullInfo {
        val channel = model.channels[id] ?: missing()
        return SupergroupFullInfo().apply {
            description = model.description(id)
            linkedChatId = if (id == DemoNews) DemoDiscussion else 0
            memberCount = channel.memberCount
            botCommands = emptyArray()
            isAllHistoryAvailable = true
        }
    }

    private fun moderationChat(id: Long) = chat(id).also { if (id == DemoMe || it.type !is ChatTypePrivate) invalid() }

    private fun properties(chatId: Long, message: DemoMessage) = MessageProperties().apply {
        val thread = model.commentThread
        canGetMessageThread = thread.isRoot(chatId, message.id) && thread.root != null
        canBeReplied = true
        canBeForwarded = true
        canBeCopied = true
        canBeSaved = true
        canBeDeletedOnlyForSelf = true
        canBeDeletedForAllUsers = message.outgoing
        canBeEdited = message.outgoing && when (message.content) {
            is MessageText, is MessagePhoto, is MessageVideo, is MessageDocument, is MessageVoiceNote -> true
            else -> false
        }
        canBePinned = true
        canReportChat = chat(chatId).type is ChatTypePrivate && chatId != DemoMe && !message.outgoing
        canEditSchedulingState = message.schedule != 0
        customEmojiIds = longArrayOf()
    }

    private fun username(chat: DemoChat): String =
        (model.channels[chat.id]?.usernames ?: model.users[chat.id]?.usernames)?.activeUsernames?.firstOrNull().orEmpty()

    private fun searchChats(query: String, limit: Int, recentWhenBlank: Boolean = false, publicOnly: Boolean = false): Chats {
        if (query.isBlank() && recentWhenBlank) return chatIds(recent.toList().asReversed(), limit)
        val term = query.removePrefix("@")
        val ids = model.chats.values.filter {
            (!publicOnly || it.id in model.channels) &&
                (it.title.contains(term, true) || username(it).contains(term, true))
        }.map { it.id }
        return chatIds(ids, limit)
    }

    private fun searchInChat(request: SearchChatMessages): FoundChatMessages = with(chat(request.chatId)) {
        val thread = threadId(id, request.topicId)
        val all = history.filter { record ->
            if (thread != 0L && record.thread != thread && record.id != thread) return@filter false
            val sender = request.senderId as? MessageSenderUser
            (sender == null || sender.userId == record.sender) && matches(record, request.query, request.filter, readInbox)
        }
        val slice = demoHistory(all, request.fromMessageId, request.offset, request.limit)
        val next = slice.lastOrNull()?.id?.takeIf { id -> all.any { it.id < id } } ?: 0
        FoundChatMessages(all.size, slice.map(::message).toTypedArray(), next)
    }

    private fun searchMessages(request: SearchMessages): FoundMessages {
        val list = request.chatList
        val chats = model.chats.values.filter { item ->
            (list == null || item.lists().any { it.key() == list.key() }) && item.matchesType(request.chatTypeFilter)
        }
        return globalSearch(chats, request.offset, request.limit) { chat, record ->
            (request.minDate == 0 || record.date >= request.minDate) &&
                (request.maxDate == 0 || record.date <= request.maxDate) &&
                matches(record, request.query, request.filter, chat.readInbox)
        }
    }

    private fun DemoChat.matchesType(filter: SearchMessagesChatTypeFilter?): Boolean = when (filter) {
        null -> true
        is SearchMessagesChatTypeFilterPrivate -> type is ChatTypePrivate
        is SearchMessagesChatTypeFilterGroup -> type is ChatTypeBasicGroup || (type as? ChatTypeSupergroup)?.isChannel == false
        is SearchMessagesChatTypeFilterChannel -> (type as? ChatTypeSupergroup)?.isChannel == true
        else -> true
    }

    private fun searchPublicPosts(request: SearchPublicMessagesByTag) = globalSearch(
        model.chats.values.filter { it.id in model.channels }, request.offset, request.limit
    ) { chat, record -> matches(record, request.tag, null, chat.readInbox) }

    private fun globalSearch(
        chats: Collection<DemoChat>, offset: String, limit: Int, test: (DemoChat, DemoMessage) -> Boolean
    ): FoundMessages {
        val all = chats.flatMap { chat -> chat.history.filter { test(chat, it) }.map { chat to it } }
            .sortedWith(compareByDescending<Pair<DemoChat, DemoMessage>> { it.second.date }.thenByDescending { it.second.id })
        val start = offset.toIntOrNull()?.coerceIn(0, all.size) ?: 0
        val end = (start + limit.coerceIn(0, 100)).coerceAtMost(all.size)
        return FoundMessages(all.size, all.subList(start, end).map { (chat, record) -> chat.message(record) }.toTypedArray(),
            if (end < all.size) end.toString() else "")
    }

    private fun matches(record: DemoMessage, query: String, filter: SearchMessagesFilter?, readInbox: Long): Boolean {
        val content = record.content
        if (query.isNotBlank() && content.demoText()?.text?.contains(query, true) != true &&
            (content as? MessageDocument)?.document?.fileName?.contains(query, true) != true) return false
        return when (filter) {
            null, is SearchMessagesFilterEmpty -> true
            is SearchMessagesFilterPhotoAndVideo -> content is MessagePhoto || content is MessageVideo
            is SearchMessagesFilterVoiceNote -> content is MessageVoiceNote
            is SearchMessagesFilterVideoNote -> content is MessageVideoNote
            is SearchMessagesFilterDocument -> content is MessageDocument
            is SearchMessagesFilterAudio -> content is MessageAudio
            is SearchMessagesFilterAnimation -> content is MessageAnimation
            is SearchMessagesFilterUrl -> content.demoText()?.let { text ->
                text.entities.any { it.type is TextEntityTypeUrl || it.type is TextEntityTypeTextUrl } || "https://" in text.text
            } == true
            is SearchMessagesFilterPinned -> record.pinned
            is SearchMessagesFilterUnreadMention -> record.mention && record.id > readInbox
            is SearchMessagesFilterUnreadReaction -> record.unreadReaction
            else -> false
        }
    }

    private fun writable(chatId: Long) = chat(chatId).also { if (it.type is ChatTypeSupergroup) invalid() }

    private suspend fun inputContent(input: InputMessageContent): MessageContent {
        suspend fun imported(file: InputFile) = withContext(Dispatchers.IO) { files.import(file) } ?: invalid()
        suspend fun thumbnail(input: InputThumbnail?) = input?.let {
            Thumbnail(ThumbnailFormatJpeg(), it.width, it.height, imported(it.thumbnail))
        }
        return when (input) {
            is InputMessageText -> MessageText(input.text.withFoundEntities(), null, null)
            is InputMessagePhoto -> with(input.photo) {
                demoPhoto(imported(photo), width.coerceAtLeast(1), height.coerceAtLeast(1), input.caption ?: formatted(), input.hasSpoiler)
            }
            is InputMessageVideo -> with(input.video) {
                demoVideo(imported(video), duration, width, height, input.caption ?: formatted(), input.hasSpoiler,
                    thumbnail(thumbnail), supportsStreaming)
            }
            is InputMessageAnimation -> with(input.animation) {
                demoAnimation(imported(animation), duration, width, height, input.caption ?: formatted(), thumbnail(thumbnail))
            }
            is InputMessageVoiceNote -> with(input.voiceNote) {
                demoVoice(imported(voiceNote), duration, waveform ?: byteArrayOf(), input.caption ?: formatted())
            }
            is InputMessageVideoNote -> with(input.videoNote) {
                demoVideoNote(imported(videoNote), duration, length, thumbnail(thumbnail))
            }
            is InputMessageDocument -> with(input.document) {
                val file = imported(document)
                val name = (document as? InputFileLocal)?.path ?: file.local.path
                demoDocument(file, DiskFile(name).name, input.caption ?: formatted())
            }
            is InputMessagePoll -> with(input) {
                val quiz = type as? InputPollTypeQuiz
                val pollType = if (quiz == null) PollTypeRegular() else PollTypeQuiz(quiz.correctOptionIds, quiz.explanation, null)
                demoPoll(
                    allocateId(), question, options.mapIndexed { index, option -> demoPollOption(index, option.text) },
                    description, isAnonymous, allowsMultipleAnswers, allowsRevoting, pollType,
                    (type as? InputPollTypeRegular)?.allowAddingOptions == true, isClosed
                )
            }
            is InputMessageContact -> MessageContact(input.contact)
            is InputMessageLocation -> MessageLocation(input.location)
            is InputMessageVenue -> MessageVenue(input.venue)
            else -> throw TdException(400, "DEMO_UNSUPPORTED")
        }
    }

    private fun enqueue(
        chat: DemoChat,
        contents: List<MessageContent>,
        replyTo: InputMessageReplyTo?,
        options: MessageSendOptions?,
        asAlbum: Boolean = false,
        forwards: List<DemoForward?> = List(contents.size) { null },
        thread: Long = 0
    ): Messages {
        val target = replyTo as? InputMessageReplyToMessage
        val reply = target?.messageId ?: thread
        val quote = target?.quote?.let { TextQuote(it.text, emptyArray(), it.position, true) }
        val album = if (asAlbum && contents.size > 1) allocateId() else 0
        val schedule = scheduleTime(options?.schedulingState)
        val messages = contents.mapIndexed { index, content ->
            val id = allocateId()
            DemoMessage(id, DemoMe, now(), content, reply, quote, forwards[index], album,
                pendingId = if (schedule == 0) id - 1 else 0L, sendingId = options?.sendingId ?: 0,
                schedule = schedule, thread = thread)
        }
        chat.messages.addAll(messages)
        chat.removed = false
        if (thread != 0L) chat.threadDraft = null
        else if (chat.draft != null) {
            chat.draft = null
            emit(UpdateChatDraftMessage(chat.id, null, chat.positions()))
        }
        messages.forEach { emit(UpdateNewMessage(chat.message(it))) }
        if (schedule == 0) {
            publishLast(chat)
            scope.launch {
                delay(275)
                backgroundChange {
                    for (message in messages) {
                        val index = chat.messages.indexOfFirst { it.id == message.id }
                        if (index < 0) continue
                        val sent = chat.messages[index].copy(pendingId = 0)
                        chat.messages[index] = sent
                        emit(UpdateMessageSendSucceeded(chat.message(sent), message.pendingId))
                    }
                    publishLast(chat)
                    // The real server takes a chat out of the archive when its owner writes there.
                    if (chat.archived) archive(chat, false)
                    if (thread != 0L) publishThread(chat)
                    emit(UpdateChatReadOutbox(chat.id, chat.last?.id ?: 0))
                    if (chat.id == DemoBot && contents.any { it is MessageText }) replyFromBot(chat)
                }
            }
            if (chat.id == DemoAlex) reply()
        } else {
            emit(UpdateChatHasScheduledMessages(chat.id, true))
            messages.forEach { schedule(chat.id, it) }
        }
        changed()
        return chat.messagesResult(messages)
    }

    private fun forward(request: ForwardMessages): Messages {
        val source = chat(request.fromChatId)
        val messages = request.messageIds.map { source.record(it) }
        val forwards = messages.map {
            if (request.sendCopy) null else it.forward ?: DemoForward(source.id, it.id, it.sender, it.date, source.id in model.channels)
        }
        val album = messages.firstOrNull()?.album ?: 0
        return enqueue(
            writable(request.chatId), messages.map { it.content }, null, request.options,
            asAlbum = album != 0L && messages.all { it.album == album }, forwards = forwards,
            thread = threadId(request.chatId, request.topicId)
        )
    }

    private fun scheduleTime(state: MessageSchedulingState?) = when (state) {
        is MessageSchedulingStateSendAtDate -> state.sendDate
        is MessageSchedulingStateSendWhenOnline -> now() + 1
        else -> 0
    }

    private fun schedule(chatId: Long, message: DemoMessage) {
        scope.launch {
            delay((message.schedule.toLong() - now()).coerceAtLeast(0) * 1000)
            backgroundChange {
                val chat = chat(chatId)
                val index = chat.messages.indexOfFirst { it.id == message.id && it.schedule == message.schedule }
                if (index == -1) return@backgroundChange
                val current = chat.messages.removeAt(index)
                val sent = current.copy(id = allocateId(), date = now(), schedule = 0)
                chat.messages.add(sent)
                emit(UpdateDeleteMessages(chat.id, longArrayOf(message.id), false, false))
                emit(UpdateNewMessage(chat.message(sent)))
                emit(UpdateMessageSendSucceeded(chat.message(sent), message.id))
                emit(UpdateChatHasScheduledMessages(chat.id, chat.messages.any { it.schedule != 0 }))
                publishLast(chat)
                if (sent.thread != 0L) publishThread(chat)
                if (chatId == DemoAlex) reply()
            }
        }
    }

    private fun changeSchedule(request: EditMessageSchedulingState): Ok {
        val chat = chat(request.chatId)
        val previous = chat.record(request.messageId)
        if (previous.schedule == 0) invalid()
        val updated = previous.copy(schedule = scheduleTime(request.schedulingState).takeUnless { it == 0 } ?: now())
        replace(chat, updated)
        schedule(chat.id, updated)
        return changed()
    }

    private fun replace(chat: DemoChat, message: DemoMessage) {
        val index = chat.messages.indexOfFirst { it.id == message.id }
        chat.messages[index] = message
    }

    private fun edit(chatId: Long, id: Long, content: MessageContent): Message {
        val chat = chat(chatId)
        val record = chat.record(id)
        val updated = record.copy(content = content, editDate = now())
        replace(chat, updated)
        emit(UpdateMessageContent(chatId, id, content))
        emit(UpdateMessageEdited(chatId, id, updated.editDate, null))
        if (chat.last?.id == updated.id) publishLast(chat)
        changed()
        return chat.message(updated)
    }

    private fun editCaption(request: EditMessageCaption): Message {
        val record = chat(request.chatId).record(request.messageId)
        if (!record.outgoing) invalid()
        val caption = request.caption
        val updated = when (val content = record.content) {
            is MessagePhoto -> MessagePhoto(content.photo, content.video, caption, request.showCaptionAboveMedia, content.hasSpoiler, false)
            is MessageVideo -> MessageVideo(content.video, content.alternativeVideos, content.storyboards, content.cover,
                content.startTimestamp, caption, request.showCaptionAboveMedia, content.hasSpoiler, false)
            is MessageDocument -> MessageDocument(content.document, caption)
            is MessageVoiceNote -> MessageVoiceNote(content.voiceNote, caption, content.isListened)
            else -> invalid()
        }
        return edit(request.chatId, request.messageId, updated)
    }

    private fun delete(request: DeleteMessages): Ok {
        val chat = chat(request.chatId)
        val ids = request.messageIds.toSet()
        val oldKeyboard = chat.replyKeyboardMessage
        chat.messages.removeAll { it.id in ids || it.pendingId in ids }
        if (oldKeyboard != chat.replyKeyboardMessage) {
            emit(UpdateChatReplyMarkup(chat.id, chat.replyKeyboardMessage?.let(chat::message)))
        }
        emit(UpdateDeleteMessages(chat.id, request.messageIds, true, false))
        emit(UpdateChatHasScheduledMessages(chat.id, chat.messages.any { it.schedule != 0 }))
        publishLast(chat)
        publishRead(chat)
        publishThread(chat)
        emit(UpdateChatUnreadReactionCount(chat.id, chat.unreadReactions))
        if (chat.id == DemoAlex) clearNotifications { notifications[it] in ids }
        return changed()
    }

    private fun pin(chatId: Long, id: Long, pinned: Boolean): Ok {
        val chat = chat(chatId)
        val record = chat.record(id)
        replace(chat, record.copy(pinned = pinned))
        emit(UpdateMessageIsPinned(chatId, id, pinned))
        return changed()
    }

    private fun react(chatId: Long, id: Long, type: ReactionType, add: Boolean): Ok {
        val emoji = (type as? ReactionTypeEmoji)?.emoji ?: invalid()
        val chat = chat(chatId)
        val record = chat.record(id)
        val reactions = record.reactions.toMutableMap()
        val senders = record.reactions[emoji].orEmpty().toMutableSet()
        if (add) senders.add(DemoMe) else senders.remove(DemoMe)
        if (senders.isEmpty()) reactions.remove(emoji) else reactions[emoji] = senders.toList()
        val updated = record.copy(reactions = reactions)
        replace(chat, updated)
        emit(UpdateMessageInteractionInfo(chatId, id, chat.message(updated).interactionInfo))
        return changed()
    }

    private fun reactionPeople(request: GetMessageAddedReactions): AddedReactions {
        val record = chat(request.chatId).record(request.messageId)
        val emoji = (request.reactionType as? ReactionTypeEmoji)?.emoji
        val rows = record.reactions.filterKeys { emoji == null || it == emoji }.flatMap { (type, senders) ->
            senders.map { AddedReaction(ReactionTypeEmoji(type), MessageSenderUser(it), it == DemoMe, record.date) }
        }
        val start = request.offset.toIntOrNull()?.coerceIn(0, rows.size) ?: 0
        val end = (start + request.limit.coerceIn(0, 100)).coerceAtMost(rows.size)
        return AddedReactions(rows.size, rows.subList(start, end).toTypedArray(), if (end == rows.size) "" else end.toString())
    }

    private fun changePoll(chatId: Long, id: Long, transform: (MessagePoll) -> MessagePoll): Ok {
        val chat = chat(chatId)
        val record = chat.record(id)
        val content = transform(record.content as? MessagePoll ?: invalid())
        replace(chat, record.copy(content = content))
        emit(UpdateMessageContent(chatId, id, content))
        emit(UpdatePoll(content.poll))
        return changed()
    }

    private fun MessagePoll.copyWith(options: List<PollOption> = poll.options.toList(), closed: Boolean = poll.isClosed) =
        demoPoll(poll.id, poll.question, options, description, poll.isAnonymous, poll.allowsMultipleAnswers,
            poll.allowsRevoting, poll.type, canAddOption, closed)

    private fun vote(request: SetPollAnswer) = changePoll(request.chatId, request.messageId) { content ->
        val poll = content.poll
        if (poll.isClosed || request.optionIds.any { it !in poll.options.indices } ||
            (!poll.allowsMultipleAnswers && request.optionIds.size > 1) ||
            (!poll.allowsRevoting && poll.options.any { it.isChosen })
        ) invalid()
        val choices = poll.options.mapIndexed { index, option ->
            val voters = option.recentVoterIds.map { (it as MessageSenderUser).userId }.filterNot { it == DemoMe }
            demoPollOption(option.id.toInt(), option.text, if (index in request.optionIds) voters + DemoMe else voters)
        }
        content.copyWith(options = choices)
    }

    private fun pollVoters(request: GetPollVoters): PollVoters {
        val record = chat(request.chatId).record(request.messageId)
        val poll = (record.content as? MessagePoll)?.poll ?: invalid()
        val voters = poll.options.getOrNull(request.optionId)?.recentVoterIds ?: invalid()
        return PollVoters(voters.size, voters.drop(request.offset.coerceAtLeast(0)).take(request.limit.coerceAtLeast(0))
            .map { PollVoter(it, record.date) }.toTypedArray())
    }

    private fun addPollOption(request: AddPollOption) = changePoll(request.chatId, request.messageId) { content ->
        if (!content.canAddOption || content.poll.isClosed) invalid()
        content.copyWith(options = content.poll.options.toList() +
            demoPollOption(content.poll.options.size, request.option.text))
    }

    private fun view(chatId: Long, ids: LongArray): Ok {
        val chat = chat(chatId)
        if (chat.unreadReactions > 0) clearReactions(chat) { it.id in ids }
        val max = ids.maxOrNull() ?: return Ok()
        if (max <= chat.readInbox) return Ok()
        val read = chat.messages.lastOrNull { it.schedule == 0 && it.pendingId == 0L && it.id <= max }?.id ?: return Ok()
        if (read <= chat.readInbox) return Ok()
        chat.readInbox = read
        publishRead(chat)
        publishThread(chat)
        if (chatId == DemoAlex) clearNotifications { (notifications[it] ?: 0) <= read }
        return changed()
    }

    private fun clearReactions(chat: DemoChat, seen: (DemoMessage) -> Boolean): Ok {
        val cleared = chat.messages.indices.filter { chat.messages[it].unreadReaction && seen(chat.messages[it]) }
        if (cleared.isEmpty()) return Ok()
        for (index in cleared) chat.messages[index] = chat.messages[index].copy(unreadReaction = false)
        val count = chat.unreadReactions
        for (index in cleared) emit(UpdateMessageUnreadReactions(chat.id, chat.messages[index].id, emptyArray(), count))
        emit(UpdateChatUnreadReactionCount(chat.id, count))
        return changed()
    }

    private fun clearMentions(chat: DemoChat): Ok {
        for ((index, record) in chat.messages.withIndex()) {
            if (!record.mention) continue
            chat.messages[index] = record.copy(mention = false)
            emit(UpdateMessageMentionRead(chat.id, record.id, 0))
        }
        emit(UpdateChatUnreadMentionCount(chat.id, 0))
        return changed()
    }

    private fun remove(chat: DemoChat): Ok {
        val lists = chat.lists()
        chat.removed = true
        hide(chat, lists)
        emitCounts()
        return changed()
    }

    private fun hide(chat: DemoChat, lists: Array<ChatList>) = lists.forEach { list ->
        emit(UpdateChatRemovedFromList(chat.id, list))
        emit(UpdateChatPosition(chat.id, ChatPosition(list, 0, false, null)))
    }

    private fun archive(chat: DemoChat, archived: Boolean): Ok {
        if (chat.archived == archived) return Ok()
        val lists = chat.lists()
        chat.archived = archived
        hide(chat, lists)
        chat.lists().forEach { list ->
            emit(UpdateChatAddedToList(chat.id, list))
            emit(UpdateChatPosition(chat.id, chat.position(list)))
        }
        emitCounts()
        return changed()
    }

    private fun mute(chat: DemoChat, settings: ChatNotificationSettings): Ok {
        chat.muteUntil = when {
            settings.useDefaultMuteFor || settings.muteFor <= 0 -> 0
            settings.muteFor == Int.MAX_VALUE -> Long.MAX_VALUE
            else -> now().toLong() + settings.muteFor
        }
        emit(UpdateChatNotificationSettings(chat.id, chat.settings(now())))
        if (chat.id == DemoAlex && chat.muted(now())) clearNotifications { true }
        if (chat.muted(now()) && chat.muteUntil != Long.MAX_VALUE) scheduleUnmute(chat)
        emitCounts()
        return changed()
    }

    private fun scheduleUnmute(chat: DemoChat) {
        val until = chat.muteUntil
        scope.launch {
            delay((until - now()).coerceAtLeast(0) * 1000)
            backgroundChange {
                if (chat.muteUntil != until) return@backgroundChange
                emit(UpdateChatNotificationSettings(chat.id, chat.settings(now())))
                emitCounts()
            }
        }
    }

    private fun publishLast(chat: DemoChat) {
        emit(UpdateChatLastMessage(chat.id, chat.last?.let(chat::message), chat.positions()))
    }

    private fun publishRead(chat: DemoChat) {
        emit(UpdateChatReadInbox(chat.id, chat.readInbox, chat.unread))
        emit(UpdateChatUnreadMentionCount(chat.id, chat.unreadMentions))
        emitCounts()
    }

    private fun emitCounts() {
        val lists = listOf(ChatListMain(), ChatListArchive()) + model.folders.map { ChatListFolder(it.id) }
        val time = now()
        for (list in lists) {
            val chats = model.chats.values.filter { chat -> chat.lists().any { it.key() == list.key() } }
            val unread = chats.filter { it.unread > 0 }
            val marked = chats.filter { it.manualUnread && it.unread == 0 }
            emit(UpdateUnreadChatCount(list, chats.size, unread.size, unread.count { !it.muted(time) },
                marked.size, marked.count { !it.muted(time) }))
            emit(UpdateUnreadMessageCount(list, unread.sumOf { it.unread }, unread.filterNot { it.muted(time) }.sumOf { it.unread }))
        }
    }

    private fun replyFromBot(chat: DemoChat) {
        val message = DemoMessage(allocateId(), DemoBot, now(), textMessage(model.text.botReply))
        chat.messages.add(message)
        emit(UpdateNewMessage(chat.message(message)))
        publishLast(chat)
        publishRead(chat)
    }

    private fun reply() {
        scope.launch {
            delay(1800)
            backgroundChange {
                if (!chat(DemoAlex).blocked) emit(UpdateChatAction(DemoAlex, null, MessageSenderUser(DemoAlex), ChatActionTyping()))
            }
            delay(1200)
            backgroundChange {
                val chat = chat(DemoAlex)
                if (chat.blocked) return@backgroundChange
                val replies = model.text.replies
                val message = DemoMessage(allocateId(), DemoAlex, now(), textMessage(replies[nextReply++ % replies.size]))
                chat.messages.add(message)
                emit(UpdateChatAction(chat.id, null, MessageSenderUser(DemoAlex), ChatActionCancel()))
                emit(UpdateNewMessage(chat.message(message)))
                publishLast(chat)
                publishRead(chat)
                if (!chat.muted(now())) {
                    val notificationId = nextNotification++
                    notifications[notificationId] = message.id
                    val notification = Notification(notificationId, message.date, false, NotificationTypeNewMessage(chat.message(message), true))
                    emit(UpdateNotificationGroup(chat.id.toInt(), NotificationGroupTypeMessages(), chat.id, chat.id,
                        -1, notifications.size, arrayOf(notification), intArrayOf()))
                }
            }
        }
    }

    private fun clearNotifications(remove: (Int) -> Boolean) {
        val removed = notifications.keys.filter(remove)
        if (removed.isEmpty()) return
        removed.forEach(notifications::remove)
        emit(UpdateNotificationGroup(DemoAlex.toInt(), NotificationGroupTypeMessages(), DemoAlex, DemoAlex,
            0, notifications.size, emptyArray(), removed.toIntArray()))
    }

    private suspend fun backgroundChange(change: () -> Unit) = mutex.withLock {
        if (closed) return@withLock
        change()
        dirty = true
        try {
            persist()
        } catch (_: IOException) {
            log("snapshot write failed")
        }
    }
}

private val demoEntityPattern = Regex("""https?://[^\s]+|[#@][\p{L}\p{N}_]+""")

/** Adds the links and mentions that the server finds in a sent message. */
private fun FormattedText.withFoundEntities(): FormattedText {
    val own = entities.orEmpty()
    val found = demoEntities(text).filter { entity ->
        own.none { it.offset < entity.offset + entity.length && entity.offset < it.offset + it.length }
    }
    return if (found.isEmpty()) this else FormattedText(text, arrayOf(*own, *found.toTypedArray()))
}

/** A few of the keywords that Telegram's server has for emoji. */
private val demoEmoji = mapOf(
    "heart" to listOf("❤", "💙", "💚", "💛", "🧡", "💜", "🖤", "💔", "💕"),
    "heart eyes" to listOf("😍", "😻"),
    "happy" to listOf("😊", "😀", "😄", "🥳"),
    "smile" to listOf("😊", "🙂", "😀", "😁", "😄", "☺"),
    "laugh" to listOf("😂", "🤣", "😆"),
    "fire" to listOf("🔥", "🚒"),
    "thumbs up" to listOf("👍"),
    "party" to listOf("🎉", "🥳", "🎈"),
    "сердце" to listOf("❤", "💙", "💔")
)

private fun demoEntities(text: String): Array<TextEntity> = demoEntityPattern.findAll(text).map {
    val type = when (it.value.first()) {
        '#' -> TextEntityTypeHashtag()
        '@' -> TextEntityTypeMention()
        else -> TextEntityTypeUrl()
    }
    TextEntity(it.range.first, it.value.length, type)
}.toList().toTypedArray()
