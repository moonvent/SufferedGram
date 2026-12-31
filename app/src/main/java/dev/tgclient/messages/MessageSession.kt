package dev.tgclient.messages

import dev.tgclient.ui.grouped
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Stable
import dev.tgclient.bots.BotKeyboardHistory
import dev.tgclient.bots.BotSession
import dev.tgclient.R
import dev.tgclient.chats.isSavedMessages
import dev.tgclient.chats.singleLine
import dev.tgclient.archive.ArchivedMessage
import dev.tgclient.archive.archiveContent
import dev.tgclient.archive.archivedMessage
import dev.tgclient.archive.disappears
import dev.tgclient.archive.MessageArchive
import dev.tgclient.archive.shouldArchiveDeletion
import dev.tgclient.archive.sameAs
import dev.tgclient.export.ChatExporter
import dev.tgclient.export.ExportOptions
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.PlaybackItem
import dev.tgclient.media.RecordedFiles
import dev.tgclient.stickers.GifLibrary
import dev.tgclient.stickers.StickerLibrary
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.util.TreeMap
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

private const val pageSize = 48
private const val aroundOffset = -10
// Zero asks TDLib for the latest messages. ID 1 is its first valid history cursor.
private const val beforeFirstMessage = 1L

@Stable
internal class MessageSession(
    private val context: Context,
    private val client: TdClient,
    private val files: FileRepository,
    private val archive: MessageArchive,
    private val recordedFiles: RecordedFiles,
    private val appScope: CoroutineScope,
    val chatId: Long,
    initialTitle: String,
    private val initialAnchor: Long,
    private val fromNotification: Boolean,
    private val thread: MessageThread?,
    commenterAvatars: CommenterAvatars,
    private val playback: MediaPlaybackController,
    botKeyboards: BotKeyboardHistory,
    val stickers: StickerLibrary,
    val gifs: GifLibrary
) {
    private sealed interface Load {
        data object Initial : Load
        data object Older : Load
        data object Newer : Load
        data object Latest : Load
        data class Around(val id: Long) : Load
    }

    private val shared: OpenChat = OpenChat(
        context, client, files, archive, appScope, chatId, initialTitle, thread,
        timeline = {
            MessageTimeline(context, shared.formatting, ::reveal, commenterAvatars.takeIf { thread == null }, thread?.rootIds.orEmpty()) {
                it == client.repliesBotChatId
            }
        },
        people = {
            MessagePeople(context, client, files, shared.scope) {
                timeline.invalidateLabels()
                draft.updateBar()
                publish()
            }
        },
        publish = ::publish
    )
    private val scope: CoroutineScope = shared.scope
    val threadTopic = shared.threadTopic
    private val timeline: MessageTimeline get() = shared.timeline
    private val people: MessagePeople get() = shared.people
    private val formatting get() = shared.formatting
    private val mutableComposer get() = shared.composer
    val composer = shared.composer.asStateFlow()
    val textAllowed = composer.map { it.allowed }.distinctUntilChanged()
    val actionErrors = shared.errors.asSharedFlow()
    private val deleted = shared.deleted
    private val active by shared::active
    private var kind by shared::kind
    private var title by shared::title

    val bots = BotSession(chatId, client, scope, thread == null, botKeyboards) { draft.applyForceReply(it) }
    private val replies = ReplySources(shared) { draft.updateBar() }
    val payments = PaidMessages(shared)
    val draft: MessageDraft = MessageDraft(shared, playback, bots, replies)
    val outbox = MessageOutbox(shared, recordedFiles, draft, payments, bots, ::showSent, ::latest, ::rememberSend)
    val forwarding = MessageForwarding(shared, payments, ::rememberSend)
    val polls = MessagePolls(shared)
    val maps = MapPictures(shared)
    val reactions = ReactionActions(shared)
    val viewer = ChatMediaSource(shared)
    val sharedMedia = SharedMedia(shared)
    private val rights = ComposerRights(shared, payments, bots)
    val slot get() = client.slot
    private val pinnedMessages = PinnedMessages(chatId, client, scope, threadTopic) { formatting.preview(it) }
    val pins = pinnedMessages.state
    val deletions = MessageDeletions(shared, forget = { remove(it, retain = true) }, discard = ::discard, unpin = { pinnedMessages.remove(it) })
    private val scheduledMessages = ScheduledMessages(chatId, client, archive, scope, thread?.key) {
        shared.errors.tryEmit(R.string.scheduled_action_error)
    }
    val scheduled = scheduledMessages.state
    private val channelAds by lazy(LazyThreadSafetyMode.NONE) {
        ChannelAds(chatId, client, files::loadForExport, scope, { formatting.body(it, album = false, revealed = emptySet()) {} }) {
            shared.errors.tryEmit(it)
        }
    }
    val ad get() = channelAds.ad
    val adReport get() = channelAds.report
    fun adViewed() = channelAds.viewed()
    fun adClicked(media: Boolean) = channelAds.clicked(media)
    fun reportAd(option: AdReportOption? = null) = channelAds.report(option)
    fun dismissAdReport() = channelAds.dismissReport()
    private var markedUnread: Boolean? = null
    private val recentMarks = LinkedHashMap<Long, Int>()

    suspend fun exportChat(title: String, options: ExportOptions, progress: (Int) -> Unit) =
        ChatExporter(context, client, archive, files, chatId, title, options).export(progress)

    suspend fun personName(key: SenderKey): String = shared.onSession { people.resolve(key).name }

    fun refreshScheduled() = scheduledMessages.refresh()
    fun sendScheduledNow(id: Long) = scheduledMessages.sendNow(id)
    fun deleteScheduled(id: Long) = scheduledMessages.delete(id)

    private val missingJump = Channel<Unit>(Channel.CONFLATED)
    val missingJumps = missingJump.receiveAsFlow()

    private val mutableFeed = MutableStateFlow(MessageFeedState(initialTitle))
    val feed = mutableFeed.asStateFlow()

    private var opened = false
    private var chatLoaded = false
    private var secretChat = false
    private var initialized = false
    private var hasOlder = true
    private var hasNewer = false
    private var exhaustedNewerFrom: Long? = null
    private var latestId = thread?.info?.replyInfo?.lastMessageId ?: 0L
    private var lastReadInbox = thread?.info?.replyInfo?.lastReadInboxMessageId ?: 0L
    private var inboxUpdated = false
    private var unreadCount = thread?.info?.unreadMessageCount?.coerceAtLeast(0) ?: 0
    private var visibleKeys = emptyList<Long>()
    private val visibleMessageIds = HashSet<Long>()
    private val reactionReadAgain = HashSet<Long>()
    private var openingUnread = false
    private var openingReadId = 0L
    private var unreadDivider: Long? = null
    private var error: Int? = null
    private var retryLoad: Load? = null

    private var historyJob: Job? = null
    private var queuedLoad: Load? = null
    private var snapshotJob: Job? = null
    private var scrollRequest = 0
    private data class ScrollRequest(val request: Int, val id: Long, val highlightId: Long?, val quote: QuoteRange?)

    private var jumpQuote: QuoteHighlight? = null

    private var requestedScroll: ScrollRequest? = null
    private var onLatest = false

    private var loadedFirst = Long.MAX_VALUE
    private var loadedLast = 0L
    private var archiveRange: LongRange? = null
    private val pendingPatches = HashMap<Long, MessagePatch>()
    private val deletedDuringLoad = HashSet<Long>()
    private val liveTail = TreeMap<Long, TdApi.Message>()
    private val seen = HashSet<Long>()
    private val viewing = HashSet<Long>()
    private val unseenLive = HashSet<Long>()

    private val liveEntrances = HashMap<Long, MessageEntrance>()

    val jumps = UnreadJumps(shared, viewing, isJumping = { requestedScroll?.highlightId != null }) { jump(it) }
    val selectedMedia = SelectedMediaSource(shared, rows = { mutableFeed.value.rows }, latestId = { latestId }) { first, last ->
        (!hasOlder || first > loadedFirst) && (!hasNewer || last < loadedLast)
    }

    internal fun startAfter(previous: Job?) {
        scope.launch {
            previous?.join()
            scope.launch(start = CoroutineStart.UNDISPATCHED) { client.updates.collect(::handle) }
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                archive.deletedMessages.collect { messages ->
                    val visible = messages.filter {
                        it.chatId == chatId && inThread(it) &&
                            (timeline.contains(it.id) || it.id in (archiveRange ?: LongRange.EMPTY))
                    }
                    if (visible.isNotEmpty()) {
                        visible.forEach(::addArchived)
                        publish()
                    }
                }
            }
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                archive.erasedMessages.collect { (id, messages) -> if (id == chatId) discard(messages) }
            }
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                archive.sendMarkUpdates.collect { (id, flags) ->
                    if (id == chatId) {
                        for ((message, bits) in flags) {
                            recentMarks[message] = (recentMarks[message] ?: 0) or bits
                            if (recentMarks.size > 1024) recentMarks.remove(recentMarks.keys.first())
                        }
                        if (timeline.mark(flags)) publish()
                    }
                }
            }
            load(Load.Initial)
        }
    }

    internal fun stop() {
        shared.active = false
        payments.cancel()
        deletions.commitAll()
        scope.cancel()
    }

    internal suspend fun finish() {
        outbox.await()
        deletions.await()
        if (!opened) return
        try {
            draft.save()
        } catch (_: TdException) {
            // Closing the chat must still run if TDLib rejects the draft.
        } finally {
            try {
                client.send(TdApi.CloseChat(chatId))
            } catch (_: TdException) {
                // The chat may already be gone after an authorization change.
            }
        }
    }

    internal fun refreshClock() {
        timeline.refreshClock()
        publish()
    }

    fun retry() = scope.launch { retryLoad?.let(::load) }

    fun dismissError() = scope.launch {
        if (retryLoad == null && error != null) {
            error = null
            publish()
        }
    }
    fun page(nearOlder: Boolean, nearNewer: Boolean) = scope.launch {
        if (!initialized || retryLoad != null) return@launch
        if (nearNewer && hasNewer && loadedLast != exhaustedNewerFrom) load(Load.Newer)
        else if (nearOlder && hasOlder) load(Load.Older)
    }

    fun latest() = scope.launch {
        if (hasNewer || historyJob?.isActive == true) load(Load.Latest)
        else requestScroll(0L)
    }

    fun jump(id: Long, quote: QuoteRange? = null) = scope.launch {
        val target = shared.current(id)
        jumpQuote = quote?.let { QuoteHighlight(target, it) }
        if (!initialized && historyJob?.isActive != true && retryLoad == null) {
            queuedLoad = Load.Around(target)
        } else if (hasJumpTarget(target) && historyJob?.isActive != true) {
            requestScroll(target, highlightId = target)
        } else {
            load(Load.Around(target))
        }
    }

    fun finishJump(request: Int) = scope.launch {
        if (requestedScroll?.request != request) return@launch
        requestedScroll = null
        val current = mutableFeed.value
        if (current.scrollTarget?.request == request) mutableFeed.value = current.copy(scrollTarget = null)
    }

    private fun hasJumpTarget(id: Long): Boolean =
        timeline[id]?.let { it.archived != null || id !in deleted } == true

    fun setAtLatest(atLatest: Boolean) = scope.launch { onLatest = atLatest && !hasNewer }

    fun visible(keys: List<Long>) = scope.launch {
        visibleKeys = keys
        markVisibleMessages()
    }

    private suspend fun markVisibleMessages() {
        visibleMessageIds.clear()
        if (!initialized) return
        val ids = ArrayList<Long>()
        for (key in visibleKeys) {
            val row = timeline.row(key) ?: continue
            for (id in row.messageIds) {
                val item = timeline[id] ?: continue
                if (item.archived != null || id in deleted) continue
                replies.request(item.message)
                if (thread != null && id in thread.rootIds) continue
                visibleMessageIds.add(id)
                val hasUnread = item.unreadReactions.isNotEmpty()
                if ((id !in seen || hasUnread) && item.message.sendingState == null && viewing.add(id)) {
                    ids += id
                    if (hasUnread && timeline.pulseUnreadReactions(id, SystemClock.elapsedRealtime())) publish()
                }
            }
        }
        if (ids.isNotEmpty()) {
            try {
                val source = if (thread == null) TdApi.MessageSourceChatHistory() else TdApi.MessageSourceMessageThreadHistory()
                client.send(TdApi.ViewMessages(chatId, ids.toLongArray(), source, thread != null))
                seen.addAll(ids)
                if (thread != null) readThreadTo(ids.max())
            } catch (_: TdException) {
                // A later viewport change can retry the read receipt.
            } finally {
                var refresh = false
                for (id in ids) {
                    viewing.remove(id)
                    if (reactionReadAgain.remove(id) && id in visibleMessageIds &&
                        timeline[id]?.unreadReactions?.isNotEmpty() == true
                    ) refresh = true
                }
                if (refresh) scope.launch { markVisibleMessages() }
            }
        }
    }

    suspend fun prefetchMedia(keys: List<Long>) = withContext(appScope.coroutineContext.minusKey(Job)) {
        if (!active || !initialized) return@withContext
        val rows = keys.mapNotNull(timeline::row)
        if (kind == ChatKind.Channel) {
            archive.prefetchChannelViewport(rows.flatMap { row ->
                row.messageIds.mapNotNull { id ->
                    val item = timeline[id] ?: return@mapNotNull null
                    val message = item.message
                    item.content.takeIf {
                        item.archived == null && id !in deleted && message.selfDestructType == null &&
                            message.sendingState == null && message.schedulingState == null
                    }
                }
            })
        }
        coroutineScope {
            for (row in rows) {
                val fileId = row.playbackItem?.takeIf { it.archivedPath == null }?.fileId ?: continue
                launch { files.prefetchMedia(fileId) }
            }
        }
    }

    suspend fun <T : TdApi.Object> botRequest(request: TdApi.Function<T>): T = client.send(request)

    suspend fun botUser(id: Long): TdApi.User? = shared.onSession { bots.findUser(id) }

    fun setBotKeyboardOpen(id: Long, open: Boolean) = scope.launch { bots.setKeyboardOpen(id, open) }

    suspend fun pressBotKeyboard(id: Long) = shared.onSession { bots.pressKeyboard(id) }

    /** Adds the GIF of a message to the user's saved ones; false when Telegram does not take it. */
    suspend fun saveGif(id: Long): Boolean = shared.onSession {
        val file = (timeline[shared.current(id)]?.content as? TdApi.MessageAnimation)?.animation?.animation ?: return@onSession false
        try {
            client.send(TdApi.AddSavedAnimation(TdApi.InputFileId(file.id)))
            true
        } catch (_: TdException) {
            false
        }
    }

    /** People of this chat that [query], a part of a name or username, can mention. */
    suspend fun mentionCandidates(query: String): List<MentionCandidate> = shared.onSession {
        if (kind == ChatKind.Channel) return@onSession emptyList()
        try {
            val found = client.send(
                TdApi.SearchChatMembers(chatId, query, 30, TdApi.ChatMembersFilterMention(threadTopic))
            )
            found.members.mapNotNull { (it.memberId as? TdApi.MessageSenderUser)?.userId }
                .filter { it != client.myUserId }.distinct()
                .mapNotNull { id ->
                    val user = client.send(TdApi.GetUser(id))
                    if (user.type is TdApi.UserTypeDeleted) return@mapNotNull null
                    val person = people.resolve(SenderKey(id, user = true))
                    MentionCandidate(
                        id, person.name, singleLine(user.firstName).ifBlank { person.name },
                        user.usernames?.activeUsernames?.firstOrNull(), person.avatar
                    )
                }
        } catch (_: TdException) {
            // Suggestions are optional. The name can still be typed by hand.
            emptyList()
        }
    }

    /** Emoji for [query], the beginning of a keyword in one of the [languages]. */
    suspend fun emojiFor(query: String, languages: Array<String>): List<String> = client.emojiFor(query, languages)

    suspend fun openMediaTimestamp(
        sourceId: Long,
        seconds: Int,
        onVideo: (MediaTap) -> Unit
    ) {
        val target = shared.onSession {
            val source = timeline[shared.current(sourceId)] ?: return@onSession null
            val (ref, position) = resolveMediaTimestamp(
                MessageRef(chatId, source.id), source.content.supportsTimecode(), source.replyTarget, seconds
            ) {
                val item = timeline[it.id]
                it.id !in deleted && item != null && item.archived == null &&
                    item.message.selfDestructType == null && item.content.supportsTimecode()
            } ?: return@onSession null
            val item = timeline[ref.id] ?: return@onSession null
            val index = timeline.indexOfMessage(ref.id)
            val albumIds = feed.value.rows.getOrNull(index)?.messageIds.orEmpty()
            val video = item.body().image?.takeIf { it.viewerMessageId != null && item.content is TdApi.MessageVideo }
                ?.let { MediaTap(ref.id, albumIds, it, null, startPositionMs = position) }
            val audio = if (video == null) item.playbackItem(people) else null
            if (video == null && audio == null) return@onSession null
            TimestampPlayback(video, audio, position, timeline.playbackQueue)
        } ?: return
        target.video?.let(onVideo)
        target.audio?.let { playback.play(it, target.queue, target.positionMs) }
    }

    private data class TimestampPlayback(
        val video: MediaTap?, val audio: PlaybackItem?, val positionMs: Long, val queue: List<PlaybackItem>
    )

    private fun rememberSend(message: TdApi.Message, mode: SendMode) {
        archive.recordSendMarks(message.chatId, message.id, mode.marks)
        if (active && message.chatId == chatId && shouldClearManualUnreadAfterSend(markedUnread, message)) {
            scope.launch { clearManualUnread() }
        }
        if (message.chatId != chatId) return
        if (mode.marks != 0 && active) {
            recentMarks[message.id] = (recentMarks[message.id] ?: 0) or mode.marks
            if (recentMarks.size > 1024) recentMarks.remove(recentMarks.keys.first())
            if (timeline.mark(mapOf(message.id to mode.marks))) publish()
        }
        if (message.schedulingState != null && active) scheduledMessages.refresh()
    }

    suspend fun messageActions(id: Long): MessageActions = shared.onSession {
        val properties = client.send(TdApi.GetMessageProperties(chatId, id))
        val choices = reactions.choices(id)
        val pin = if (properties.canBePinned) pinOptions() else null
        val edit = timeline[id]?.takeIf { properties.canBeEdited && it.archived == null }
            ?.let { it.message.editTarget(it.content) }
        MessageActions(
            choices, properties.canBeReplied, properties.canBeForwarded, pin, edit,
            MessageDeletionOptions.forChat(
                properties.canBeDeletedOnlyForSelf, properties.canBeDeletedForAllUsers, shared.savedMessages
            ),
            properties.canBeEdited && timeline[id]?.message?.isOutgoing == true && polls.live(id) != null
        )
    }

    suspend fun selectionActions(ids: List<Long>): SelectionMessageActions? = shared.onSession {
        if (ids.size !in 1..maxSelectionActionIds) return@onSession null
        coroutineScope {
            val choices = ids.map { id -> async { reactions.choices(id) } }
            val pinPermissions = ids.map { id ->
                async { client.send(TdApi.GetMessageProperties(chatId, id)).canBePinned }
            }
            // Every target shares the chat's pin options when all targets grant pin permission.
            val pin = if (pinPermissions.awaitAll().all { it }) pinOptions() else null
            SelectionMessageActions(commonSelectionReactions(choices.awaitAll()), pin)
        }
    }

    private suspend fun pinOptions(): PinOptions = when (kind) {
        ChatKind.Private -> if (rights.isSelf()) PinOptions.Silent else PinOptions.Private
        ChatKind.Group -> PinOptions.Group
        ChatKind.Channel -> PinOptions.Silent
    }

    fun beginEdit(edit: MessageEdit) = scope.launch {
        if (edit.id in deleted || mutableComposer.value.sending) return@launch
        mutableComposer.value = mutableComposer.value.copy(edit = edit, editError = false)
    }

    suspend fun beginScheduledEdit(message: TdApi.Message): Boolean = shared.onSession {
        val edit = message.editTarget() ?: return@onSession false
        if (!client.send(TdApi.GetMessageProperties(chatId, edit.id)).canBeEdited ||
            mutableComposer.value.sending
        ) return@onSession false
        mutableComposer.value = mutableComposer.value.copy(edit = edit, editError = false)
        true
    }

    fun cancelEdit() = scope.launch {
        if (!mutableComposer.value.sending) {
            mutableComposer.value = mutableComposer.value.copy(edit = null, editError = false)
        }
    }

    fun applyEdit(edit: MessageEdit, text: TdApi.FormattedText) = scope.launch {
        val state = mutableComposer.value
        if (state.edit !== edit || state.sending || (!edit.caption && text.text.isBlank())) return@launch
        if (text === edit.original) {
            mutableComposer.value = state.copy(edit = null, editError = false)
            return@launch
        }
        mutableComposer.value = state.copy(sending = true, editError = false)
        var failed = false
        try {
            edit.apply(client, text)
            if (edit.message.schedulingState != null) scheduledMessages.refresh()
        } catch (_: TdException) {
            failed = true
        } finally {
            mutableComposer.value = mutableComposer.value.copy(
                sending = false, edit = edit.takeIf { failed && edit.id !in deleted }, editError = failed
            )
        }
    }

    suspend fun setPinned(prompt: PinPrompt, notify: Boolean, onlyMe: Boolean) =
        shared.onSession {
            for ((id, pin, notifyForMessage) in selectionPinChanges(prompt, notify)) {
                val pinned = timeline[id]?.pinned ?: client.send(TdApi.GetMessage(chatId, id)).isPinned
                if (pinned == pin) continue
                if (pin) client.send(TdApi.PinChatMessage(chatId, id, !notifyForMessage, onlyMe))
                else client.send(TdApi.UnpinChatMessage(chatId, id))
            }
            pinnedMessages.refresh(resetCurrent = !prompt.pinned)
        }

    fun openPin(id: Long) = scope.launch {
        pinnedMessages.opened(id)
        jump(id)
    }

    fun loadPins(retry: Boolean = false) = scope.launch {
        if (retry) pinnedMessages.retry() else pinnedMessages.loadMore()
    }

    private suspend fun clearManualUnread() {
        if (thread != null || !active || markedUnread != true) return
        try {
            client.send(TdApi.ToggleChatIsMarkedAsUnread(chatId, false))
        } catch (_: TdException) {
            // A rejected toggle must not prevent opening the chat or sending messages.
        }
    }

    private suspend fun openChat() {
        if (chatLoaded) return
        val chat = client.send(TdApi.GetChat(chatId))
        if (markedUnread == null) markedUnread = chat.isMarkedAsUnread
        if (!opened) {
            // Queue CloseChat even if the screen leaves before OpenChat returns.
            opened = true
            client.send(TdApi.OpenChat(chatId))
        }
        clearManualUnread()
        shared.savedMessages = chat.isSavedMessages(client.myUserId)
        if (thread == null) title = if (shared.savedMessages) context.getString(R.string.saved_messages) else chat.title
        shared.defaultSilent = chat.defaultDisableNotification
        scheduledMessages.initialize(chat.hasScheduledMessages)
        secretChat = chat.type is TdApi.ChatTypeSecret
        archive.observeChat(chat)
        kind = when (val type = chat.type) {
            is TdApi.ChatTypeBasicGroup -> ChatKind.Group
            is TdApi.ChatTypeSupergroup -> if (type.isChannel) ChatKind.Channel else ChatKind.Group
            else -> ChatKind.Private
        }
        if (thread == null) {
            latestId = maxOf(latestId, chat.lastMessage?.id ?: 0L)
            if (!inboxUpdated) {
                lastReadInbox = chat.lastReadInboxMessageId
                unreadCount = chat.unreadCount
            }
            if (jumps.reactions == null) jumps.reactions = chat.unreadReactionCount
            if (jumps.mentions == null) jumps.mentions = chat.unreadMentionCount
            timeline.updateReadOutbox(chat.lastReadOutboxMessageId)
        } else {
            archive.seen(thread.roots.toTypedArray())
            thread.info.replyInfo?.let { timeline.updateReadOutbox(it.lastReadOutboxMessageId) }
        }
        openingUnread = initialAnchor == 0L && unreadCount > 0
        openingReadId = lastReadInbox

        draft.load(if (thread == null) chat.draftMessage else thread.info.draftMessage)
        rights.open(chat)
        draft.applyQueuedForceReply()
        draft.updateBar()
        bots.initialize(chat)
        chatLoaded = true
        pinnedMessages.refresh()
        rights.load()
    }

    private fun load(request: Load) {
        if (historyJob?.isActive == true) {
            if (request is Load.Around || request == Load.Latest) queuedLoad = request
            return
        }
        error = null
        retryLoad = null
        historyJob = scope.launch {
            try {
                when (request) {
                    Load.Initial -> {
                        openChat()
                        val loaded = when {
                            fromNotification && initialAnchor != 0L && initialAnchor == latestId -> {
                                loadLatest(initialAnchor)
                                true
                            }
                            initialAnchor != 0L -> loadAround(initialAnchor).also { found ->
                                if (!found && queuedLoad == null) missingJump.trySend(Unit)
                            }
                            openingUnread -> loadUnread()
                            else -> false
                        }
                        if (!loaded) loadLatest()
                    }
                    Load.Older -> hasOlder = loadOlder(loadedFirst)
                    Load.Newer -> loadNewer()
                    Load.Latest -> {
                        if (hasNewer || !initialized) loadLatest()
                        else requestScroll(0L)
                    }
                    is Load.Around -> {
                        if (!chatLoaded) openChat()
                        if (hasJumpTarget(request.id)) requestScroll(request.id, highlightId = request.id)
                        else if (!loadAround(request.id) && queuedLoad == null) missingJump.trySend(Unit)
                    }
                }
                thread?.roots?.forEach { root ->
                    if (root.id !in deleted && root.id !in deletedDuringLoad) {
                        timeline.add(root, pendingPatches.remove(root.id))
                    }
                }
                mergeArchived()
                initialized = true
                if (!hasNewer) mergeTail()
                if (kind == ChatKind.Channel && thread == null) channelAds.load()
            } catch (_: TdException) {
                error = R.string.message_loading_error
                retryLoad = request
            } finally {
                pendingPatches.keys.retainAll(liveTail.keys)
                deletedDuringLoad.clear()
                historyJob = null
                publish()
                val next = queuedLoad
                queuedLoad = null
                if (next != null) load(next)
            }
        }
        publish()
    }

    private suspend fun history(from: Long, offset: Int, limit: Int): Array<TdApi.Message> {
        val messages = if (thread == null) {
            client.send(TdApi.GetChatHistory(chatId, from, offset, limit, false)).messages
        } else {
            client.send(TdApi.GetMessageThreadHistory(chatId, thread.key.id, from, offset, limit)).messages
                .filter { thread.key.contains(it) && it.id !in thread.rootIds }.toTypedArray()
        }
        archive.seen(messages)
        return messages
    }

    private suspend fun loadLatest(notificationId: Long? = null) {
        val page = history(0L, 0, pageSize)
        if (thread != null) latestId = maxOf(page.firstOrNull()?.id ?: 0L, liveTail.lastEntry()?.key ?: 0L)
        clearTimeline()
        hasNewer = false
        exhaustedNewerFrom = null
        addPage(page)
        mergeTail()
        hasOlder = page.isNotEmpty() && loadOlder(page.last().id, pageSize - page.size)
        mergeTail()
        val isFirstUnread = notificationId != null && unreadCount == 1 &&
            notificationId == timeline.firstIncomingAfter(openingReadId)
        if (isFirstUnread) {
            unreadDivider = notificationId
            timeline.setUnread(notificationId)
        }
        requestScroll(0L, highlightId = if (isFirstUnread) null else notificationId)
    }

    private suspend fun loadOlder(from: Long, count: Int = pageSize): Boolean {
        var cursor = from
        var fetched = 0
        while (fetched < count) {
            val limit = count - fetched
            val page = if (thread == null) history(cursor, 0, limit) else {
                history(cursor, 0, limit + 1).filter { cursor == 0L || it.id < cursor }.toTypedArray()
            }
            if (page.isEmpty()) return false
            addPage(page)
            val oldest = page.last().id
            if (cursor != 0L && oldest >= cursor) return false
            cursor = oldest
            fetched += page.size
        }
        return true
    }

    private suspend fun loadUnread(): Boolean {
        val from = openingReadId.takeIf { it > 0 } ?: thread?.key?.id ?: beforeFirstMessage
        val page = history(from, -20, pageSize)
        if (page.isEmpty()) return false
        addPage(page)
        hasNewer = loadedLast < latestId
        var firstUnread = timeline.firstIncomingAfter(openingReadId)
        while (firstUnread == null && hasNewer && loadNewer()) {
            firstUnread = timeline.firstIncomingAfter(openingReadId)
        }
        if (firstUnread == null) return false
        unreadDivider = firstUnread
        timeline.setUnread(firstUnread)
        requestScroll(firstUnread)
        val count = pageSize - timeline.size
        hasOlder = count <= 0 || loadOlder(loadedFirst, count)
        if (!hasNewer) mergeTail()
        return true
    }

    private suspend fun loadAround(id: Long): Boolean {
        val target = if (id in deleted) null else try {
            client.send(TdApi.GetMessage(chatId, id)).takeIf { thread == null || thread.key.contains(it) || id in thread.rootIds }
        } catch (failure: TdException) {
            if (failure.code != 404 && (failure.code != 400 || failure.message != "Message not found")) throw failure
            null
        }
        var archived = if (target == null || id in deleted) shared.archivedMessages(id, id).firstOrNull() else null
        if (target == null && archived == null) return false
        val page = history(id, aroundOffset, pageSize)
        if ((id in deleted || id in deletedDuringLoad) && archived == null) {
            archived = shared.archivedMessages(id, id).firstOrNull() ?: return false
        }
        clearTimeline()
        if (archived != null || page.isEmpty() || page.last().id <= id && page.first().id >= id) addPage(page)
        if (archived != null) {
            extendLoadedRange(id)
            addArchived(archived)
        } else if (target != null) {
            archive.seen(arrayOf(target))
            addPage(arrayOf(target))
        }
        exhaustedNewerFrom = null
        hasNewer = loadedLast < latestId
        if (!hasNewer) mergeTail()
        val count = pageSize - timeline.size
        hasOlder = count <= 0 || loadOlder(loadedFirst, count)
        if (!hasNewer) mergeTail()
        if (!hasJumpTarget(id)) return false
        requestScroll(id, highlightId = id)
        return true
    }

    private suspend fun loadNewer(): Boolean {
        val from = loadedLast
        if (from == 0L) {
            loadLatest()
            return false
        }
        val page = history(from, -pageSize, pageSize)
        addPage(page.filter { it.id > from }.toTypedArray())
        val advanced = loadedLast > from
        exhaustedNewerFrom = if (advanced) null else from
        hasNewer = loadedLast < latestId && (thread == null || advanced)
        if (!hasNewer) mergeTail()
        return advanced
    }

    private suspend fun addPage(page: Array<TdApi.Message>) {
        val flags = archive.sendMarks(chatId, page.map { it.id })
        for (message in page) {
            extendLoadedRange(message.id)
            if (message.id !in deleted && message.id !in deletedDuringLoad) {
                timeline.add(message, pendingPatches.remove(message.id))
                timeline.mark(message.id, (flags[message.id] ?: 0) or (recentMarks[message.id] ?: 0))
            }
        }
    }

    private fun extendLoadedRange(id: Long) {
        loadedFirst = minOf(loadedFirst, id)
        loadedLast = maxOf(loadedLast, id)
    }

    private fun clearTimeline() {
        timeline.clear()
        loadedFirst = Long.MAX_VALUE
        loadedLast = 0L
        archiveRange = null
    }

    private fun inThread(message: ArchivedMessage): Boolean =
        thread == null || thread.key.contains(message.chatId, message.threadId) || message.id in thread.rootIds

    private suspend fun mergeArchived() {
        val first = if (hasOlder) loadedFirst else thread?.key?.id ?: 1L
        val last = if (hasNewer) loadedLast else Long.MAX_VALUE
        if (first > last) return
        val previous = archiveRange
        archiveRange = first..last
        if (previous == null || last < previous.first || first > previous.last) {
            addArchivedPage(shared.archivedMessages(first, last))
        } else {
            if (first < previous.first) addArchivedPage(shared.archivedMessages(first, previous.first - 1))
            if (last > previous.last) addArchivedPage(shared.archivedMessages(previous.last + 1, last))
        }
    }

    private suspend fun addArchivedPage(messages: List<ArchivedMessage>) {
        val flags = archive.sendMarks(chatId, messages.map { it.id })
        for (message in messages) {
            addArchived(message)
            timeline.mark(message.id, flags[message.id] ?: 0)
        }
    }

    private fun addArchived(message: ArchivedMessage) {
        deleted += message.id
        timeline.addArchived(message)
        timeline.mark(message.id, recentMarks[message.id] ?: 0)
    }

    suspend fun editHistory(id: Long): List<ArchivedMessage> {
        val stored = archive.versions(chatId, id)
        return withContext(appScope.coroutineContext.minusKey(Job)) {
            val item = timeline[id] ?: return@withContext stored
            if (item.archived != null) return@withContext stored.ifEmpty { listOf(item.archived) }
            val current = item.message.archivedMessage().copy(
                content = item.content.archiveContent(), editDate = item.editDate
            )
            val last = stored.lastOrNull()
            if (last != null && last.content.sameAs(current.content)) stored
            else stored + current
        }
    }

    private fun mergeTail() {
        for (message in liveTail.values) if (message.id !in deleted) {
            extendLoadedRange(message.id)
            timeline.add(message, pendingPatches.remove(message.id), liveEntrances.remove(message.id))
            timeline.mark(message.id, recentMarks[message.id] ?: 0)
        }
        liveTail.clear()
        liveEntrances.clear()
    }

    /** Shows a message that TDLib has just accepted, unless its update came first. */
    private fun showSent(message: TdApi.Message) {
        if (!timeline.contains(message.id) && message.id !in deleted && message.id !in liveTail) insertLive(message)
    }

    private fun insertLive(message: TdApi.Message, replacementEntrance: MessageEntrance? = null) {
        if (message.schedulingState != null || message.id in deleted || message.id in deletedDuringLoad ||
            thread != null && (!thread.key.contains(message) || message.id in thread.rootIds)
        ) return
        bots.newMessage(message)
        val entrance = replacementEntrance ?: outbox.takeEntrance(message)
        latestId = maxOf(latestId, message.id)
        if (!message.isOutgoing && message.id > lastReadInbox) unseenLive += message.id
        if (!initialized || hasNewer) {
            liveTail[message.id] = message
            if (entrance != null) liveEntrances[message.id] = entrance
        } else {
            val newest = message.id > loadedLast
            extendLoadedRange(message.id)
            timeline.add(message, pendingPatches.remove(message.id), entrance)
            timeline.mark(message.id, recentMarks[message.id] ?: 0)
            if (newest && onLatest) requestScroll(0L)
        }
        publish()
    }

    private fun requestScroll(id: Long, highlightId: Long? = null) {
        onLatest = id == 0L && !hasNewer
        val quote = jumpQuote?.takeIf { it.messageId == highlightId }?.quote
        requestedScroll = ScrollRequest(++scrollRequest, id, highlightId, quote)
        publish()
    }

    private fun reveal(id: Long, offset: Int) {
        scope.launch {
            timeline.reveal(shared.current(id), offset)
            publish()
        }
    }

    private fun handle(update: TdApi.Update) {
        bots.handle(update)
        scheduledMessages.handle(update)
        rights.handle(update)
        when (update) {
            is TdApi.UpdateNewMessage -> if (update.message.chatId == chatId) {
                insertLive(update.message)
                draft.applyForceReply(update.message)
                if (update.message.content is TdApi.MessagePinMessage && thread?.key?.contains(update.message) != false) {
                    pinnedMessages.refresh(resetCurrent = true)
                }
            }
            is TdApi.UpdateMessageContent -> if (update.chatId == chatId) {
                patch(chatId, update.messageId) { content = update.newContent }
                pinnedMessages.contentChanged(update.messageId, update.newContent)
            }
            is TdApi.UpdatePoll -> if (timeline.updatePoll(update.poll)) publish()
            is TdApi.UpdateMessageContentOpened -> {
                patch(update.chatId, update.messageId) { contentOpened = true }
                if (update.chatId == chatId) sharedMedia.listened(update.messageId)
            }
            is TdApi.UpdateMessageEdited -> patch(update.chatId, update.messageId) {
                editDate = update.editDate
                replyMarkup = update.replyMarkup
            }
            is TdApi.UpdateMessageInteractionInfo -> {
                val replyInfo = update.interactionInfo?.replyInfo
                patch(update.chatId, update.messageId) {
                    views = update.interactionInfo?.viewCount ?: 0
                    reactions = update.interactionInfo?.reactions.chips(update.messageId)
                    this.replyInfo = replyInfo
                    interactionChanged = true
                }
                if (thread != null && update.chatId == chatId && update.messageId == thread.key.id && replyInfo != null) {
                    latestId = maxOf(replyInfo.lastMessageId, loadedLast, liveTail.lastEntry()?.key ?: 0L)
                    timeline.updateReadOutbox(replyInfo.lastReadOutboxMessageId)
                    readThreadTo(replyInfo.lastReadInboxMessageId)
                    publish()
                }
            }
            is TdApi.UpdateChatUnreadMentionCount -> if (thread == null && update.chatId == chatId) {
                jumps.mentions = update.unreadMentionCount
                publish()
            }
            is TdApi.UpdateMessageMentionRead -> if (thread == null && update.chatId == chatId) {
                jumps.mentions = update.unreadMentionCount
                publish()
            }
            is TdApi.UpdateChatUnreadReactionCount -> if (thread == null && update.chatId == chatId) {
                jumps.reactions = update.unreadReactionCount
                publish()
            }
            is TdApi.UpdateMessageUnreadReactions -> if (update.chatId == chatId) {
                if (thread != null && !thread.containsUpdate(chatId, update.messageId, ::knowsThreadMessage) &&
                    historyJob?.isActive != true
                ) return
                if (thread == null) jumps.reactions = update.unreadReactionCount
                val reactions = update.unreadReactions.orEmpty().map(TdApi.UnreadReaction::key).toSet()
                patch(chatId, update.messageId) { unreadReactions = reactions }
                if (reactions.isNotEmpty() && update.messageId in visibleMessageIds) {
                    if (update.messageId in viewing) reactionReadAgain.add(update.messageId)
                    else scope.launch {
                        if (update.messageId in visibleMessageIds) markVisibleMessages()
                    }
                }
                publish()
            }
            is TdApi.UpdateMessageIsPinned -> if (update.chatId == chatId) {
                patch(chatId, update.messageId) { pinned = update.isPinned }
                val inScope = thread == null || thread.containsUpdate(chatId, update.messageId, ::knowsThreadMessage)
                if (update.isPinned) {
                    if (inScope) pinnedMessages.refresh(resetCurrent = true)
                } else pinnedMessages.remove(longArrayOf(update.messageId), refreshIfUnknown = inScope)
            }
            is TdApi.UpdateDefaultReactionType -> reactions.defaultType = update.reactionType.toReaction()
            is TdApi.UpdateMessageSendSucceeded -> replace(update.message, update.oldMessageId)
            is TdApi.UpdateMessageSendFailed -> {
                replace(update.message, update.oldMessageId)
                payments.onUnpaid(update.message)
            }
            is TdApi.UpdateDeleteMessages -> if (update.chatId == chatId && !update.fromCache) {
                val retain = shouldArchiveDeletion(update.isPermanent, update.fromCache)
                if (thread == null) {
                    remove(update.messageIds, retain)
                    pinnedMessages.remove(update.messageIds)
                } else {
                    val ids = update.messageIds.filter { id -> thread.containsUpdate(chatId, id, ::knowsThreadMessage) }
                    if (historyJob?.isActive == true) deletedDuringLoad.addAll(update.messageIds.toList())
                    if (ids.isNotEmpty()) remove(ids.toLongArray(), retain)
                    pinnedMessages.remove(update.messageIds)
                }
            }
            is TdApi.UpdateChatLastMessage -> if (thread == null && update.chatId == chatId) {
                latestId = update.lastMessage?.id ?: 0L
            }
            is TdApi.UpdateChatReadInbox -> if (thread == null && update.chatId == chatId) {
                inboxUpdated = true
                lastReadInbox = update.lastReadInboxMessageId
                unreadCount = update.unreadCount
                unseenLive.removeAll { it <= lastReadInbox }
                publish()
            }
            is TdApi.UpdateChatReadOutbox -> if (thread == null && update.chatId == chatId) {
                timeline.updateReadOutbox(update.lastReadOutboxMessageId)
                publish()
            }
            is TdApi.UpdateChatTitle -> {
                people.updateTitle(update.chatId, update.title)
                if (update.chatId == chatId) {
                    if (thread == null && rights.partner != client.myUserId) title = update.title
                    publish()
                }
            }
            is TdApi.UpdateChatPhoto -> people.updatePhoto(update.chatId, update.photo)
            is TdApi.UpdateUser -> people.update(update.user)
            is TdApi.UpdateChatIsMarkedAsUnread -> if (update.chatId == chatId) {
                markedUnread = update.isMarkedAsUnread
            }
            is TdApi.UpdateChatDefaultDisableNotification -> if (update.chatId == chatId) {
                shared.defaultSilent = update.defaultDisableNotification
            }
        }
    }

    private fun knowsThreadMessage(id: Long): Boolean = timeline.contains(id) || id in liveTail

    private fun readThreadTo(id: Long) {
        if (id <= lastReadInbox) return
        unreadCount = if (id >= latestId) 0 else {
            (unreadCount - timeline.incomingCount(lastReadInbox, id, thread?.rootIds.orEmpty())).coerceAtLeast(0)
        }
        lastReadInbox = id
        unseenLive.removeAll { it <= id }
        publish()
    }

    private inline fun patch(id: Long, messageId: Long, apply: MessagePatch.() -> Unit) {
        if (id != chatId || messageId in deleted || messageId in deletedDuringLoad) return
        if (timeline.contains(messageId)) {
            timeline.patch(messageId, MessagePatch().apply(apply))
            if (draft.target?.id == messageId) draft.updateBar()
            publish()
        } else if (historyJob?.isActive == true || messageId in liveTail || thread?.rootIds?.contains(messageId) == true) {
            pendingPatches.getOrPut(messageId, ::MessagePatch).apply(apply)
        }
    }

    private fun replace(message: TdApi.Message, oldId: Long) {
        if (message.chatId != chatId || thread != null && !thread.key.contains(message)) return
        if (oldId != message.id) {
            shared.replacements[oldId] = message.id
            deleted += oldId
            val scroll = requestedScroll
            if (scroll?.id == oldId) requestedScroll = scroll.copy(id = message.id)
            if (draft.target?.id == oldId) draft.target = MessageRef(chatId, message.id)
        }
        liveTail.remove(oldId)
        val entrance = liveEntrances.remove(oldId)
        if (timeline.contains(oldId)) {
            extendLoadedRange(message.id)
            val marks = (timeline[oldId]?.sendMarks ?: 0) or (recentMarks[message.id] ?: 0)
            timeline.replace(oldId, message, pendingPatches.remove(message.id))
            timeline.mark(message.id, marks)
            if (onLatest && !hasNewer) requestScroll(0L)
        } else {
            insertLive(message, entrance)
        }
        draft.updateBar()
        publish()
    }

    private fun canRetainDeletion(item: MessageItem): Boolean =
        item.isDeleted || archive.enabled.value && item.message.sendingState == null && !item.message.disappears(secretChat)

    private fun remove(ids: LongArray, retain: Boolean) {
        sharedMedia.remove(ids)
        for (id in ids) {
            if (!deleted.add(id)) continue
            liveTail.remove(id)
            liveEntrances.remove(id)
            unseenLive.remove(id)
            pendingPatches.remove(id)
            val item = timeline[id]
            timeline.invalidateReply(MessageRef(chatId, id))
            // TDLib can deliver the update before it returns from DeleteMessages.
            if (item != null && (retain || deletions.isCommitting(id)) && canRetainDeletion(item)) {
                if (!item.isDeleted) {
                    timeline.markRetainedDeletion(id)
                    archive.seenDeletion(item.message, item.content, item.editDate)
                }
            } else {
                timeline.remove(id)
            }
        }
        if (unreadDivider in deleted) {
            unreadDivider = timeline.firstIncomingAfter(openingReadId)
            timeline.setUnread(unreadDivider)
        }
        if (draft.target?.id in deleted) draft.cancelReply()
        if (mutableComposer.value.edit?.id in deleted && !mutableComposer.value.sending) cancelEdit()
        publish()
    }

    /** Takes out messages that are not kept as deleted ones either. */
    private fun discard(ids: Collection<Long>) {
        deleted += ids
        ids.forEach(timeline::remove)
        publish()
    }

    private fun publish() {
        if (snapshotJob != null || !active) return
        snapshotJob = scope.launch {
            delay(16)
            val allRows = timeline.rows(kind, people, replies::find, replies::isUnavailable)
            val erasedIds = deletions.erasedIds()
            val pendingIds = deletions.ids()
            val rows = if (pendingIds.isNotEmpty() || erasedIds.isNotEmpty()) {
                allRows.mapNotNull { row ->
                    val targets = row.messageIds.filter { it in pendingIds }
                    when {
                        row.messageIds.all { it in erasedIds } -> null
                        targets.isEmpty() || row.deleted -> row
                        targets.all { id -> timeline[id]?.let(::canRetainDeletion) == true } ->
                            row.copy(deleted = true, delivery = null, actionable = false, botKeyboard = null, entrance = null)
                        else -> null
                    }
                }.toImmutableList()
            } else allRows
            val scroll = requestedScroll?.let { (request, id, highlightId, quote) ->
                val index = when {
                    id == 0L -> 0
                    pendingIds.isNotEmpty() -> rows.indexOfFirst { id in it.messageIds }
                    else -> timeline.indexOfMessage(id)
                }
                val align = when {
                    id == 0L -> ScrollAlign.Latest
                    highlightId != null -> ScrollAlign.Center
                    else -> ScrollAlign.Top // The first unread message.
                }
                if (index >= 0) ScrollTarget(request, index, highlightId, align, quote) else null
            }
            mutableFeed.value = MessageFeedState(
                title, rows, channel = kind == ChatKind.Channel, loading = !initialized && error == null, hasOlder = initialized && hasOlder,
                hasNewer = initialized && hasNewer, unread = unreadBadge(), unreadReactions = jumps.reactions ?: 0,
                unreadMentions = jumps.mentions ?: 0,
                scrollTarget = scroll, error = error, playbackQueue = timeline.playbackQueue, lastReadInbox = lastReadInbox
            )
            snapshotJob = null
        }
    }

    private fun unreadBadge(): UnreadBadge? {
        val count = maxOf(unreadCount, unseenLive.size)
        if (count == 0) return null
        return UnreadBadge(
            context.getString(R.string.message_count, count.grouped()),
            context.resources.getQuantityString(R.plurals.message_jump_unread, count, count)
        )
    }
}

internal fun shouldClearManualUnreadAfterSend(markedUnread: Boolean?, message: TdApi.Message): Boolean =
    markedUnread == true && message.schedulingState == null && message.sendingState !is TdApi.MessageSendingStateFailed
