package dev.tgclient.messages

import dev.tgclient.media.videoNoteParts
import dev.tgclient.stars.StarsForm
import dev.tgclient.stars.StarsOffer
import dev.tgclient.stars.StarsPayment
import dev.tgclient.stars.groupMessagePrice
import dev.tgclient.stars.lacksStars
import dev.tgclient.stars.messagePrice
import dev.tgclient.stars.pay
import dev.tgclient.stars.starBalance
import dev.tgclient.stars.starsForm
import dev.tgclient.ui.grouped
import android.content.Context
import android.database.sqlite.SQLiteException
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import dev.tgclient.bots.BotChatType
import dev.tgclient.bots.BotKeyboardHistory
import dev.tgclient.bots.BotSession
import dev.tgclient.bots.PrivateBot
import dev.tgclient.bots.botCommandText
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
import dev.tgclient.media.PlaybackState
import dev.tgclient.media.RecordedFiles
import dev.tgclient.media.prepareVideoNotes
import dev.tgclient.media.RecordedVideoNote
import dev.tgclient.media.RecordedVoice
import dev.tgclient.media.VIDEO_NOTE_THUMBNAIL_SIZE
import dev.tgclient.stickers.GifItem
import dev.tgclient.stickers.GifLibrary
import dev.tgclient.stickers.StickerLibrary
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.File
import java.time.Instant
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

private const val pageSize = 48
private const val aroundOffset = -10
// Zero asks TDLib for the latest messages. ID 1 is its first valid history cursor.
private const val beforeFirstMessage = 1L
private val nextSendingId = AtomicInteger()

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

    private val scope = CoroutineScope(appScope.coroutineContext + SupervisorJob(appScope.coroutineContext[Job]))
    val bots = BotSession(chatId, client, scope, thread == null, botKeyboards, ::applyForceReply)
    val slot get() = client.slot
    val threadTopic = thread?.topic
    private val viewerClock by lazy(LazyThreadSafetyMode.NONE) { MessageClock(context) }
    private val formatting by lazy(LazyThreadSafetyMode.NONE) {
        MessageFormatting(context, files) { action -> scope.launch { action() } }
    }
    private val timeline by lazy(LazyThreadSafetyMode.NONE) {
        MessageTimeline(context, formatting, ::reveal, commenterAvatars.takeIf { thread == null }, thread?.rootIds.orEmpty()) {
            it == client.repliesBotChatId
        }
    }
    private val people by lazy(LazyThreadSafetyMode.NONE) {
        MessagePeople(context, client, files, scope) {
            timeline.invalidateLabels()
            updateReplyBar()
            publish()
        }
    }
    private val pinnedMessages = PinnedMessages(chatId, client, scope, threadTopic) { formatting.preview(it) }
    val pins = pinnedMessages.state
    private val scheduledMessages = ScheduledMessages(chatId, client, archive, scope, thread?.key) {
        mutableActionErrors.tryEmit(R.string.scheduled_action_error)
    }
    val scheduled = scheduledMessages.state
    private val channelAds by lazy(LazyThreadSafetyMode.NONE) {
        ChannelAds(chatId, client, files::loadForExport, scope, { formatting.body(it, album = false, revealed = emptySet()) {} }) {
            mutableActionErrors.tryEmit(it)
        }
    }
    val ad get() = channelAds.ad
    val adReport get() = channelAds.report
    fun adViewed() = channelAds.viewed()
    fun adClicked(media: Boolean) = channelAds.clicked(media)
    fun reportAd(option: AdReportOption? = null) = channelAds.report(option)
    fun dismissAdReport() = channelAds.dismissReport()
    private var defaultSilent = false
    private var markedUnread: Boolean? = null
    private var privatePollsAllowed = false
    private var basicPollGroupId: Long? = null
    private var superPollGroupId: Long? = null
    private var pollMemberStatus: TdApi.ChatMemberStatus? = null
    private var pollGroupActive = true
    private var defaultPermissions: TdApi.ChatPermissions? = null
    private var basicGroupActive = true
    private var partnerName: String? = null
    private var partnerNotesRestricted = false
    private var partnerRestrictsNewChats = false
    private var pollPermission = false
    private val pendingPollRequests = HashSet<Long>()
    private val recentMarks = LinkedHashMap<Long, Int>()

    suspend fun exportChat(title: String, options: ExportOptions, progress: (Int) -> Unit) =
        ChatExporter(context, client, archive, files, chatId, title, options).export(progress)

    fun refreshScheduled() = scheduledMessages.refresh()
    fun sendScheduledNow(id: Long) = scheduledMessages.sendNow(id)
    fun deleteScheduled(id: Long) = scheduledMessages.delete(id)

    private val mutableStarsOffer = MutableStateFlow<StarsOffer?>(null)
    val starsOffer = mutableStarsOffer.asStateFlow()
    private var starsAnswer: CompletableDeferred<Boolean>? = null
    private val starsQuestion = Mutex()
    private var agreedPrice = 0L
    private val unpaidMessages = sortedSetOf<Long>()
    private var unpaidJob: Job? = null

    private val mutableActionErrors = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val actionErrors = mutableActionErrors.asSharedFlow()
    private val missingJump = Channel<Unit>(Channel.CONFLATED)
    val missingJumps = missingJump.receiveAsFlow()
    private val emojiThumbnails = mutableMapOf<Long, Deferred<Int?>>()
    private val reacting = mutableSetOf<Long>()
    private var defaultReactionType: Reaction? = null
    private var privatePartner: Long? = null
    private var partnerIsRegular = false
    private var myId = 0L

    private val mutableFeed = MutableStateFlow(MessageFeedState(initialTitle))
    val feed = mutableFeed.asStateFlow()
    private val mutableComposer = MutableStateFlow(ComposerState())
    val composer = mutableComposer.asStateFlow()
    val textAllowed = composer.map { it.allowed }.distinctUntilChanged()

    private var title = initialTitle
    private var opened = false
    private var chatLoaded = false
    private var kind = ChatKind.Private
    private var secretChat = false
    private var channelId: Long? = null
    private var initialized = false
    private var hasOlder = true
    private var hasNewer = false
    private var exhaustedNewerFrom: Long? = null
    private var latestId = thread?.info?.replyInfo?.lastMessageId ?: 0L
    private var lastReadInbox = thread?.info?.replyInfo?.lastReadInboxMessageId ?: 0L
    private var inboxUpdated = false
    private var unreadCount = thread?.info?.unreadMessageCount?.coerceAtLeast(0) ?: 0
    private var unreadReactions: Int? = null
    private var unreadMentions: Int? = null
    private var mentionJob: Job? = null
    private var reactionJumpJob: Job? = null
    private var markReactionsJob: Job? = null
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
    private val deleted = HashSet<Long>()
    private val replacements = HashMap<Long, Long>()
    private val pendingPatches = HashMap<Long, MessagePatch>()
    private val deletedDuringLoad = HashSet<Long>()
    private val liveTail = TreeMap<Long, TdApi.Message>()
    private val seen = HashSet<Long>()
    private val viewing = HashSet<Long>()
    private val unseenLive = HashSet<Long>()
    private val replyLookup = HashSet<MessageRef>()
    private val missingReplies = HashSet<MessageRef>()
    private val resolvedReplies = HashMap<MessageRef, ReplySource>()

    private var originalDraft: TdApi.DraftMessage? = null
    /** The composer's text with its entities: mentions of people without a username, formatting of a draft from another device. */
    @Volatile
    private var draftContent = plainText("")

    /** What is typed now. The composer leaves the screen while messages are selected and starts from this when it returns. */
    val draftText: String get() = draftContent.text
    private var draftReply: MessageRef? = null
        set(value) {
            if (field != value) draftQuote = null
            field = value
        }
    private var draftQuote: TdApi.InputTextQuote? = null
    private val notePreparation = Mutex()
    private var draftTopic: TdApi.MessageTopic? = null
    private var draftChanged = false
    private var forceReplyId = 0L
    private var lastForceReplyId = 0L
    private var forceReplyPlaceholder: String? = null
    private var queuedForceReply: TdApi.Message? = null
    private val mutableTimecode = MutableStateFlow<TimecodeReply?>(null)
    val timecode = mutableTimecode.asStateFlow()
    private var timecodeTracking: Job? = null
    private var sendJob: Job? = null
    private var pendingEntrance: PendingMessageEntrance? = null
    private val liveEntrances = HashMap<Long, MessageEntrance>()
    private val mutablePendingDeletion = MutableStateFlow<PendingMessageDeletion?>(null)
    val pendingDeletion = mutablePendingDeletion.asStateFlow()
    private val pendingDeletions = LinkedHashMap<PendingMessageDeletion, Job>()
    private val committingDeletions = HashSet<PendingMessageDeletion>()
    private val deletionJobs = HashSet<Job>()
    private var savedMessages = false
    private var active = true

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
        active = false
        starsAnswer?.complete(false)
        commitPendingDeletions()
        scope.cancel()
    }

    internal suspend fun finish() {
        sendJob?.join()
        deletionJobs.toList().joinAll()
        if (!opened) return
        try {
            if (draftChanged) {
                val original = originalDraft?.content as? TdApi.DraftMessageContentText
                val formatted = draftContent.withTimecode(timecode.value?.seconds)
                val draft = if (draftText.isBlank()) null else TdApi.DraftMessage(
                    draftReply?.toInputReply(draftQuote), Instant.now().epochSecond.toInt(),
                    TdApi.DraftMessageContentText(formatted, original?.linkPreviewOptions), 0, null
                )
                client.send(TdApi.SetChatDraftMessage(chatId, threadTopic, draft))
            }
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
        val target = replacements[id] ?: id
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

    fun jumpToUnreadReaction() = scope.launch {
        if ((unreadReactions ?: 0) <= 0 || reactionJumpJob?.isActive == true || markReactionsJob?.isActive == true ||
            requestedScroll?.highlightId != null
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
                if ((unreadReactions ?: 0) > 0 && target != null &&
                    target !in deleted && target !in viewing &&
                    timeline[target]?.unreadReactions?.isEmpty() != true
                ) jump(target)
            } catch (_: TdException) {
                mutableActionErrors.tryEmit(R.string.unread_reactions_error)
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
                mutableActionErrors.tryEmit(R.string.unread_reactions_mark_error)
            }
        }
    }

    fun jumpToUnreadMention() = scope.launch {
        if ((unreadMentions ?: 0) <= 0 || mentionJob?.isActive == true || requestedScroll?.highlightId != null) return@launch
        mentionJob = scope.launch {
            try {
                client.oldestUnreadMention(chatId) { it.id !in deleted && it.id !in viewing }?.let { jump(it) }
            } catch (_: TdException) {
                mutableActionErrors.tryEmit(R.string.unread_mentions_error)
            }
        }
    }

    fun markMentionsRead() = scope.launch {
        mentionJob?.cancel()
        mentionJob = scope.launch {
            try {
                client.send(TdApi.ReadAllChatMentions(chatId))
            } catch (_: TdException) {
                mutableActionErrors.tryEmit(R.string.unread_mentions_mark_error)
            }
        }
    }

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
                requestOriginal(item.message)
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

    /** [mention] is the entity of a person who was just put into [text]. */
    fun type(text: String, start: PlaybackState?, mention: TdApi.TextEntity? = null) = scope.launch {
        val firstInput = draftText.isEmpty() && text.isNotEmpty()
        if (draftText != text) {
            draftContent = draftContent.replacingText(text).withEntity(mention)
            draftChanged = true
        }
        if (start != null && timecode.value == null) attachTimecode(start, firstInput)
    }

    private fun attachTimecode(start: PlaybackState, firstInput: Boolean) {
        val controls = start.controls
        val item = controls.item ?: return
        val ref = MessageRef(item.key.chatId, item.key.messageId)
        if (ref.chatId != chatId || item.archivedPath != null || ref.id in deleted) return
        val target = timeline[ref.id]?.takeIf { it.archived == null && it.content.supportsTimecode() } ?: return
        val message = target.message
        val inScope = thread == null || thread.key.contains(message) || message.id in thread.rootIds
        val canReply = message.sendingState == null && message.schedulingState == null && message.selfDestructType == null
        if (!canAttachTimecode(
                firstInput, composer.value, ref, draftReply,
                startedInScope = inScope && canReply && controls.started &&
                    playback.controls.value.instance == controls.instance
            )
        ) return
        val owner = Any().takeIf { controls.playRequested }
        val attached = TimecodeReply(
            item, controls.instance, start.positionMs.coerceAtLeast(0) / 1000, addedReply = draftReply == null,
            pauseOwner = owner
        )
        mutableTimecode.value = attached
        draftReply = ref
        draftTopic = message.topicId
        draftChanged = true
        updateReplyBar()
        if (owner != null) {
            scope.launch(Dispatchers.Main.immediate) { playback.pauseForTimecode(attached.instance, owner) }
        }
        timecodeTracking = scope.launch {
            playback.state.collect { position ->
                val current = timecode.value ?: return@collect
                val next = current.follow(position, draftText.isNotEmpty())
                if (next == null) detachTimecode()
                else {
                    mutableTimecode.value = next
                    if (!next.following) timecodeTracking?.cancel()
                }
            }
        }
    }

    private fun clearTimecode() {
        timecodeTracking?.cancel()
        timecodeTracking = null
        mutableTimecode.value = null
    }

    private fun detachTimecode() {
        val current = timecode.value ?: return
        clearTimecode()
        if (current.addedReply) {
            draftReply = null
            draftTopic = null
            draftChanged = true
            updateReplyBar()
        }
    }

    // Resume as soon as TDLib has accepted the message: waiting for the server would restart playback
    // minutes later when the phone is offline.
    private fun resumeTimecode(timecode: TimecodeReply) {
        val owner = timecode.pauseOwner ?: return
        appScope.launch(Dispatchers.Main.immediate) { playback.resumeAfterTimecode(timecode.instance, owner) }
    }

    fun reply(id: Long) = scope.launch {
        val composer = mutableComposer.value
        if (!composer.allowed && !composer.voiceAllowed && !composer.videoNoteAllowed &&
            !composer.attachmentsAllowed && !composer.stickersAllowed
        ) return@launch
        val item = timeline[replacements[id] ?: id]?.takeIf { it.archived == null } ?: return@launch
        clearTimecode()
        draftReply = MessageRef(chatId, item.message.id)
        draftQuote = null
        draftTopic = item.message.topicId
        draftChanged = true
        updateReplyBar()
    }

    /** The text to pick a quote from: of a message, or of the album member that has the caption. */
    suspend fun quoteSource(ids: List<Long>): QuoteSource? = onSession {
        val item = ids.mapNotNull { timeline[replacements[it] ?: it] }.firstOrNull {
            it.archived == null && !it.isDeleted && it.content !is TdApi.MessageRichMessage &&
                !it.content.formattedText()?.text.isNullOrBlank()
        } ?: return@onSession null
        val text = item.content.formattedText() ?: return@onSession null
        val limit = try {
            (client.send(TdApi.GetOption("message_reply_quote_length_max")) as? TdApi.OptionValueInteger)?.value?.toInt()
        } catch (_: TdException) {
            null
        }
        QuoteSource(item.id, text, limit?.takeIf { it > 0 } ?: 1024)
    }

    fun replyWithQuote(id: Long, quote: TdApi.InputTextQuote) = scope.launch {
        reply(id).join()
        if (draftReply?.id != (replacements[id] ?: id)) return@launch
        draftQuote = quote
        draftChanged = true
        updateReplyBar()
    }

    fun cancelReply() = scope.launch {
        clearTimecode()
        draftReply = null
        draftTopic = null
        draftChanged = true
        updateReplyBar()
    }

    fun send(
        text: String, mode: SendMode, origin: Rect?,
        shownTimecode: TimecodeReply? = null, standalone: Boolean = false
    ) = scope.launch {
        if (sendJob?.isActive == true) return@launch
        val outgoingText = mutableComposer.value.textToSend(text) ?: return@launch
        draftContent = draftContent.replacingText(text)
        draftChanged = true
        val outgoing = if (outgoingText == text) draftContent else plainText(outgoingText)
        val seconds = timecode.value.secondsForSend(shownTimecode)
        sendContent(
            TdApi.InputMessageText(outgoing.withTimecode(seconds), null, false),
            text = text, mode = mode, standalone = standalone,
            entrance = origin?.let { MessageEntranceOrigin(MessageEntranceKind.Text, it) }
        )
    }

    /**
     * The price of one message once the user has agreed to pay for [count] of them, 0 when writing is free, or null when
     * they declined. The server refuses a price that is out of date, so nobody pays more than the question said.
     */
    private suspend fun approvePrice(count: Int, mode: SendMode? = null, recording: Boolean = false, resend: Boolean = false): Long? {
        if (mutableComposer.value.messagePrice == 0L) return 0L
        if (mode?.schedule != null) {
            mutableActionErrors.tryEmit(R.string.stars_no_schedule)
            return null
        }
        return starsQuestion.withLock {
            val price = mutableComposer.value.messagePrice
            if (price == agreedPrice && !resend) return@withLock price
            price.takeIf { askStars(price * count, count, recording, resend, canRemember = true) }
        }
    }

    private suspend fun askStars(
        total: Long, count: Int, recording: Boolean = false, resend: Boolean = false, canRemember: Boolean = false
    ): Boolean {
        val balance = client.starBalance()
        if (!active) return false
        val answer = CompletableDeferred<Boolean>()
        starsAnswer = answer
        mutableStarsOffer.value = StarsOffer(total, count, balance, recording, resend, canRemember)
        return try {
            answer.await()
        } finally {
            starsAnswer = null
            mutableStarsOffer.value = null
        }
    }

    fun answerStars(offer: StarsOffer, accept: Boolean, remember: Boolean) = scope.launch {
        if (mutableStarsOffer.value !== offer) return@launch
        if (accept && remember && offer.canRemember) agreedPrice = offer.total / offer.count
        starsAnswer?.complete(accept)
    }

    private fun setMessagePrice(price: Long) {
        if (mutableComposer.value.messagePrice != price) mutableComposer.value = mutableComposer.value.copy(messagePrice = price)
    }

    /** A message can fail because its price was not known yet or has changed: offer to send it again for the right one. */
    private fun onUnpaid(message: TdApi.Message) {
        val failed = message.sendingState as? TdApi.MessageSendingStateFailed ?: return
        if (message.chatId != chatId || !failed.canRetry || failed.requiredPaidMessageStarCount <= 0L) return
        setMessagePrice(failed.requiredPaidMessageStarCount)
        unpaidMessages += message.id
        if (unpaidJob?.isActive == true) return
        unpaidJob = scope.launch {
            // The parts of an album fail one after another.
            delay(300)
            while (unpaidMessages.isNotEmpty()) {
                val ids = unpaidMessages.toLongArray()
                unpaidMessages.clear()
                val price = approvePrice(ids.size, resend = true) ?: continue
                try {
                    client.send(TdApi.ResendMessages(chatId, ids, null, price * ids.size))
                } catch (failure: TdException) {
                    mutableActionErrors.tryEmit(if (failure.lacksStars) R.string.stars_not_enough else R.string.stars_payment_failed)
                }
            }
        }
    }

    suspend fun mediaPurchase(messageId: Long): StarsForm? =
        onSession { client.starsForm(TdApi.InputInvoiceMessage(chatId, messageId)) }

    // Leaving the chat must not lose the answer to a payment that is already on its way.
    suspend fun pay(form: StarsForm): StarsPayment = appScope.async { client.pay(form) }.await()

    private fun sendError(failure: TdException): String =
        if (failure.lacksStars) context.getString(R.string.stars_not_enough)
        else context.getString(R.string.message_send_error, failure.code)

    suspend fun <T : TdApi.Object> botRequest(request: TdApi.Function<T>): T = client.send(request)

    suspend fun botUser(id: Long): TdApi.User? = onSession { bots.findUser(id) }

    suspend fun sendBotCommand(command: String, senderId: Long? = null) = onSession {
        val group = bots.chatType == BotChatType.Group
        val sender = if (group && '@' !in command && senderId != null) bots.findUser(senderId) else null
        val username = sender?.takeIf { it.type is TdApi.UserTypeBot }?.usernames?.activeUsernames?.firstOrNull()
        sendBotContent(TdApi.InputMessageText(plainText(botCommandText(command, group, username)), null, false))
    }

    suspend fun startBot(bot: PrivateBot, parameter: String? = null) = onSession {
        val current = bots.info.value.privateBot?.takeIf { it.id == bot.id } ?: return@onSession
        if (current.blocked) {
            client.send(TdApi.SetMessageSenderBlockList(TdApi.MessageSenderUser(bot.id), null))
            bots.setBlocked(false)
        }
        if (parameter == null) sendBotContent(TdApi.InputMessageText(plainText("/start"), null, false))
        else client.send(TdApi.SendBotStartMessage(bot.id, chatId, parameter))
    }

    suspend fun sendBotButton(text: String, replyId: Long?, topic: TdApi.MessageTopic?) = onSession {
        sendBotContent(TdApi.InputMessageText(plainText(text), null, false), replyId, topic)
    }

    suspend fun sendBotContact(replyId: Long?, topic: TdApi.MessageTopic?) = onSession {
        val me = client.send(TdApi.GetMe())
        if (me.phoneNumber.isNullOrBlank()) {
            mutableActionErrors.tryEmit(R.string.bot_action_failed)
            return@onSession
        }
        val contact = TdApi.Contact(me.phoneNumber, me.firstName, me.lastName, "", me.id)
        sendBotContent(TdApi.InputMessageContact(contact), replyId, topic)
    }

    private suspend fun sendBotContent(
        content: TdApi.InputMessageContent, replyId: Long? = null, topic: TdApi.MessageTopic? = null
    ) {
        if (!active || !composer.value.allowed) return
        val mode = SendMode(silent = defaultSilent)
        val price = approvePrice(1) ?: return
        val message = client.send(TdApi.SendMessage(
            chatId, threadTopic ?: topic, replyId?.let { MessageRef(chatId, it).toInputReply() },
            mode.options(stars = price), null, content
        ))
        rememberSend(message, mode)
        if (active) {
            if (!timeline.contains(message.id) && message.id !in deleted && message.id !in liveTail) insertLive(message)
            latest()
        }
    }

    /** Forwards the selected messages into this same chat (and thread), as Reply does for several messages. */
    fun forwardHere(ids: List<Long>) = scope.launch {
        if (!active || !composer.value.allowed) return@launch
        val mode = SendMode(silent = defaultSilent)
        val price = approvePrice(ids.distinct().size) ?: return@launch
        for (chunk in ids.distinct().sorted().chunked(100)) {
            try {
                val result = client.send(
                    TdApi.ForwardMessages(chatId, threadTopic, chatId, chunk.toLongArray(), mode.options(stars = price * chunk.size), false, false)
                )
                for (message in result.messages) {
                    if (message == null || message.sendingState is TdApi.MessageSendingStateFailed) continue
                    rememberSend(message, mode)
                    if (active && !timeline.contains(message.id) && message.id !in deleted && message.id !in liveTail) {
                        insertLive(message)
                    }
                }
            } catch (_: TdException) {
                mutableActionErrors.tryEmit(R.string.message_forward_error)
                break
            }
        }
        if (active) latest()
    }

    fun setBotKeyboardOpen(id: Long, open: Boolean) = scope.launch { bots.setKeyboardOpen(id, open) }

    suspend fun pressBotKeyboard(id: Long) = onSession { bots.pressKeyboard(id) }

    fun sendSticker(sticker: TdApi.Sticker, mode: SendMode, suggestionText: String? = null) = scope.launch {
        val composer = mutableComposer.value
        if (!active || !composer.stickersAllowed || composer.edit != null || sendJob?.isActive == true) return@launch
        val input = TdApi.InputSticker(TdApi.InputFileId(sticker.sticker.id), null, sticker.width, sticker.height)
        sendContent(TdApi.InputMessageSticker(input, sticker.emoji), text = suggestionText, mode = mode)
    }

    fun sendGif(gif: GifItem, mode: SendMode) = scope.launch {
        val composer = mutableComposer.value
        if (!active || !composer.stickersAllowed || composer.edit != null || sendJob?.isActive == true) return@launch
        val content = with(gif.animation) {
            TdApi.InputMessageAnimation(
                TdApi.InputAnimation(TdApi.InputFileId(animation.id), null, intArrayOf(), duration, width, height), null, false, false
            )
        }
        sendContent(mode = mode) { flowOf(OutgoingContent(content, emptyList(), gif.takeIf { it.queryId != 0L })) }
    }

    /** Adds the GIF of a message to the user's saved ones; false when Telegram does not take it. */
    suspend fun saveGif(id: Long): Boolean = onSession {
        val file = (timeline[replacements[id] ?: id]?.content as? TdApi.MessageAnimation)?.animation?.animation ?: return@onSession false
        try {
            client.send(TdApi.AddSavedAnimation(TdApi.InputFileId(file.id)))
            true
        } catch (_: TdException) {
            false
        }
    }

    suspend fun loadPollLimits() = onSession {
        try {
            val count = (client.send(TdApi.GetOption("poll_answer_count_max")) as? TdApi.OptionValueInteger)?.value
            val period = (client.send(TdApi.GetOption("poll_open_period_max")) as? TdApi.OptionValueInteger)?.value
            val composer = mutableComposer.value
            mutableComposer.value = composer.copy(
                maxPollOptions = count?.takeIf { it in 2..Int.MAX_VALUE.toLong() }?.toInt() ?: composer.maxPollOptions,
                maxPollPeriod = period?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt() ?: composer.maxPollPeriod
            )
        } catch (_: TdException) {
            // Older option sets can use the fallback limits.
        }
    }

    fun sendPoll(draft: PollDraft, mode: SendMode) = scope.launch {
        val composer = mutableComposer.value
        if (!active || !composer.pollsAllowed || composer.edit != null || sendJob?.isActive == true ||
            !draft.isValid(composer.maxPollOptions, composer.maxPollPeriod)
        ) return@launch
        sendContent(draft.toInput(composer.channelPoll), mode = mode)
    }

    private fun livePoll(id: Long): TdApi.MessagePoll? = timeline[id]?.takeIf {
        it.archived == null && it.message.sendingState == null && it.message.schedulingState == null
    }?.content as? TdApi.MessagePoll

    fun answerPoll(id: Long, positions: IntArray) = scope.launch {
        val poll = livePoll(id)?.poll ?: return@launch
        if (poll.isClosed || poll.voteRestrictionReason != null || poll.options.any { it.isBeingChosen }) return@launch
        val voted = poll.options.any { it.isChosen }
        if (positions.isEmpty()) {
            if (!voted || poll.type is TdApi.PollTypeQuiz || !poll.allowsRevoting) return@launch
        } else if (voted || positions.any { it !in poll.options.indices } ||
            positions.size > 1 && !poll.allowsMultipleAnswers
        ) return@launch
        pollRequest(id, TdApi.SetPollAnswer(chatId, id, positions), R.string.poll_vote_failed)
    }

    fun stopPoll(id: Long) = scope.launch {
        if (livePoll(id)?.poll?.isClosed != false || timeline[id]?.message?.isOutgoing != true) return@launch
        pollRequest(id, TdApi.StopPoll(chatId, id, null), R.string.poll_stop_failed)
    }

    suspend fun addPollOption(id: Long, text: String): Boolean = onSession {
        val content = livePoll(id) ?: return@onSession false
        if (!content.canAddOption || content.poll.isClosed || !text.trim().fitsPollText(pollOptionLimit)) {
            return@onSession false
        }
        try {
            client.send(TdApi.AddPollOption(chatId, id, inputPollOption(text)))
            true
        } catch (_: TdException) {
            false
        }
    }

    private suspend fun pollRequest(id: Long, request: TdApi.Function<TdApi.Ok>, error: Int) {
        if (!pendingPollRequests.add(id)) return
        try {
            client.send(request)
        } catch (_: TdException) {
            mutableActionErrors.tryEmit(error)
        } finally {
            pendingPollRequests.remove(id)
        }
    }

    suspend fun pollVoters(id: Long, option: Int, offset: Int): PollVoterPage = onSession {
        val result = client.send(TdApi.GetPollVoters(chatId, id, option, offset, 40))
        val keys = result.voters.mapNotNull { it.voterId.senderKey() }.distinct()
        val voters = coroutineScope { keys.map { key -> async { Reactor(key, people.resolve(key)) } }.awaitAll() }
        val count = offset + result.voters.size
        PollVoterPage(voters, count.takeIf { result.voters.isNotEmpty() && count < result.totalCount })
    }

    /** People of this chat that [query], a part of a name or username, can mention. */
    suspend fun mentionCandidates(query: String): List<MentionCandidate> = onSession {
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

    fun sendAttachments(
        selection: StagedAttachments, text: String, mode: SendMode,
        shownTimecode: TimecodeReply? = null, standalone: Boolean = false
    ) = scope.launch {
        val permissions = mutableComposer.value
        if (!active || selection.sources.isEmpty() || sendJob?.isActive == true || !selection.canSend(permissions)) return@launch
        if (selection.shareCache?.acquire() == false) return@launch
        val asMedia = selection.asMedia
        val captionText = draftContent.replacingText(text)
        val reply = draftReply
        val quote = draftQuote
        val timecode = timecode.value
        val seconds = timecode.secondsForSend(shownTimecode)
        val topic = threadTopic ?: draftTopic
        val effectiveMode = mode.copy(silent = mode.silent || defaultSilent)
        mutableComposer.value = permissions.copy(sending = true, sendError = null)
        sendJob = appScope.launch {
            var accepted = 0
            var error: String? = null
            var remaining = emptyList<Attachment>()
            try {
                val price = approvePrice(selection.sources.size, mode) ?: return@launch
                remaining = prepareAttachments(context, recordedFiles, selection.sources, asMedia, permissions)
                for (size in attachmentBatchSizes(remaining.map(Attachment::isGif), asMedia)) {
                    val batch = remaining.take(size)
                    val contents = batch.mapIndexed { index, item ->
                        val caption = if (accepted == 0 && index == 0) {
                            captionText.withTimecode(seconds).takeIf { it.text.isNotBlank() }
                        } else null
                        item.content(asMedia, caption)
                    }
                    val inputReply = reply?.takeIf { accepted == 0 && !standalone }?.toInputReply(quote)
                    val options = effectiveMode.options(stars = price * size)
                    val messages = if (size == 1) {
                        val request = TdApi.SendMessage(chatId, topic, inputReply, options, null, contents.single())
                        listOf(recordedFiles.send(request, batch.single().cacheFiles()))
                    } else {
                        val request = TdApi.SendMessageAlbum(chatId, topic, inputReply, options, contents.toTypedArray())
                        recordedFiles.sendAlbum(request, batch.map(Attachment::cacheFiles))
                    }
                    remaining = remaining.drop(size)
                    if (accepted == 0) {
                        if (timecode != null && messages.none { it.sendingState is TdApi.MessageSendingStateFailed }) {
                            resumeTimecode(timecode)
                        }
                        if (draftText == text || draftReply == reply && reply != null) draftChanged = true
                        if (draftText == text) draftContent = plainText("")
                        if (draftReply == reply) {
                            clearTimecode()
                            draftReply = null
                            draftTopic = null
                        }
                    }
                    accepted += messages.size
                    messages.forEach { rememberSend(it, effectiveMode) }
                    if (active) for (message in messages) {
                        if (!timeline.contains(message.id) && message.id !in deleted) insertLive(message)
                    }
                }
            } catch (failure: TdException) {
                error = sendError(failure)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: java.io.IOException) {
                error = context.getString(R.string.attachment_prepare_error)
            } catch (_: RuntimeException) {
                error = context.getString(R.string.attachment_prepare_error)
            } finally {
                recordedFiles.discard(remaining.flatMap(Attachment::cacheFiles))
                // Sent captures live on as upload copies, and nobody can retry in a chat that has been left.
                if (accepted > 0 || !active) selection.deleteCaptures()
                if (active) {
                    updateReplyBar()
                    val current = mutableComposer.value
                    mutableComposer.value = current.copy(
                        sending = false, accepted = current.accepted + if (accepted > 0) 1 else 0, sendError = error
                    )
                    if (accepted > 0 && mode.schedule == null) latest()
                }
            }
        }.also { job -> job.invokeOnCompletion { selection.shareCache?.release() } }
    }

    suspend fun openMediaTimestamp(
        sourceId: Long,
        seconds: Int,
        onVideo: (MediaTap) -> Unit
    ) {
        val target = onSession {
            val source = timeline[replacements[sourceId] ?: sourceId] ?: return@onSession null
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

    suspend fun viewerSeed(tap: MediaTap): List<ViewerMedia> = onSession {
        tap.archivedVersion?.let { version ->
            return@onSession listOfNotNull(archivedViewerMedia(version, tap.thumbnail))
        }
        if (tap.richMediaId != null) {
            val item = timeline[replacements[tap.messageId] ?: tap.messageId] ?: return@onSession emptyList()
            val message = item.message
            val visuals = item.body().richPage?.visuals.orEmpty()
            if (message.selfDestructType != null || visuals.none { it.id == tap.richMediaId }) return@onSession emptyList()
            val signature = message.authorSignature.takeIf { it.isNotBlank() }
            val senderKey = item.sender.takeIf { signature == null }
            val sender = signature ?: people.cachedName(senderKey) ?: title
            val date = viewerClock.dateTime(message.date)
            return@onSession visuals.map { visual ->
                ViewerMedia(
                    visual.id, sender, senderKey, date,
                    if (visual.id == tap.richMediaId) tap.thumbnail else visual.image,
                    visual.fileId, visual.mime, visual.fileName, visual.motion, visual.loop,
                    previewOnly = false, canSave = message.canBeSaved, isPhoto = visual.isPhoto,
                    sourceMessageId = message.id, streamSize = visual.streamSize, silentLoop = visual.silentLoop
                )
            }
        }
        (tap.albumIds + tap.messageId).distinct().sorted().mapNotNull { id ->
            val item = timeline[replacements[id] ?: id] ?: return@mapNotNull null
            val image = if (id == tap.messageId) tap.thumbnail else item.body().image
            val archived = item.archived
            if (archived != null && image != null) {
                archivedViewerMedia(archived, image)
            } else viewerMedia(item.message, item.content, image)
        }
    }

    private fun archivedViewerMedia(message: ArchivedMessage, image: MediaImage): ViewerMedia? {
        val path = message.content.media?.localPath ?: return null
        val kind = message.content.kind
        val animation = kind == TdApi.MessageAnimation.CONSTRUCTOR
        val gif = animation && path.endsWith(".gif", ignoreCase = true)
        val motion = kind == TdApi.MessageVideo.CONSTRUCTOR || animation && !gif
        val sender = SenderKey(message.senderId, message.senderIsUser)
        return ViewerMedia(
            message.id, message.signature.ifBlank { title }, sender.takeIf { message.signature.isBlank() },
            viewerClock.dateTime(message.date), image, null,
            if (gif) "image/gif" else if (motion) "video/mp4" else "image/jpeg", "",
            motion, animation, previewOnly = false, canSave = message.canCopy,
            archivedPath = path, isPhoto = kind == TdApi.MessagePhoto.CONSTRUCTOR, caption = message.content.text
        )
    }

    suspend fun viewerPage(from: Long, newer: Boolean): ViewerPage = onSession {
        val result = client.send(TdApi.SearchChatMessages(
            chatId, threadTopic, "", null, from, if (newer) -viewerPageSize else 0,
            viewerPageSize + 1, TdApi.SearchMessagesFilterPhotoAndVideo()
        ))
        val messages = result.messages.filter { if (newer) it.id > from else it.id <= from }
        val items = messages.mapNotNull { message ->
            if (message.id in deleted) null else {
                val image = formatting.viewerImage(message.content, message.mediaAlbumId != 0L)
                viewerMedia(message, message.content, image)
            }
        }
        ViewerPage(items, result.nextFromMessageId, messages.maxOfOrNull { it.id })
    }

    suspend fun viewerSender(media: ViewerMedia): String = onSession {
        val key = media.senderKey ?: return@onSession media.sender
        people.cachedName(key)?.let { return@onSession it }
        try {
            if (key.user) {
                val user = client.send(TdApi.GetUser(key.id))
                listOf(user.firstName, user.lastName).filter(String::isNotBlank).joinToString(" ").ifBlank { media.sender }
            } else client.send(TdApi.GetChat(key.id)).title.ifBlank { media.sender }
        } catch (_: TdException) {
            media.sender
        }
    }

    suspend fun viewerCanSave(id: Long): Boolean = onSession {
        id !in deleted && client.send(TdApi.GetMessageProperties(chatId, id)).canBeSaved
    }

    suspend fun viewerCanReply(target: ViewerVideoReply): Boolean = onSession {
        try {
            target.messageId !in deleted && client.send(TdApi.GetMessageProperties(chatId, target.messageId)).canBeReplied
        } catch (_: TdException) {
            false
        }
    }

    suspend fun sendViewerReply(target: ViewerVideoReply, seconds: Long?, text: String): Boolean = onSession {
        if (!active || !mutableComposer.value.allowed || target.messageId in deleted || text.isBlank()) {
            return@onSession false
        }
        try {
            val reply = MessageRef(chatId, target.messageId).toInputReply()
            val content = TdApi.InputMessageText(plainText(timecodeText(text, seconds)), null, false)
            val mode = SendMode(silent = defaultSilent)
            val price = approvePrice(1) ?: return@onSession false
            val message = client.send(TdApi.SendMessage(
                chatId, threadTopic ?: target.topic, reply, mode.options(stars = price), null, content
            ))
            rememberSend(message, mode)
            message.sendingState !is TdApi.MessageSendingStateFailed
        } catch (_: TdException) {
            false
        }
    }

    suspend fun selectedMediaMessages(rows: List<MessageRow>): List<SelectedMediaMessage> = onSession {
        val selected = LinkedHashMap<Long, SelectedMediaMessage>()
        val albumIds = rows.mapNotNull { it.mediaAlbumId.takeUnless { id -> id == 0L } }.toSet()
        val visibleParts = if (albumIds.isEmpty()) emptyList() else {
            mutableFeed.value.rows.filter { it.mediaAlbumId in albumIds }
        }
        val albums = (rows + visibleParts).filter { it.mediaAlbumId != 0L }.groupBy(MessageRow::mediaAlbumId)
        for (row in rows) {
            for (original in row.messageIds) {
                val id = replacements[original] ?: original
                selected[id] = SelectedMediaMessage(id, row.deleted)
            }
        }
        for ((albumId, parts) in albums) {
            val ids = parts.flatMap(MessageRow::messageIds).map { replacements[it] ?: it }.distinct().sorted()
            for (id in ids) selected.putIfAbsent(id, SelectedMediaMessage(id, false))
            val loaded = ids.all(timeline::contains) &&
                (!hasOlder || ids.first() > loadedFirst) && (!hasNewer || ids.last() < loadedLast)
            if (ids.size >= 10 || loaded) continue
            val anchor = ids[ids.size / 2]
            val members = ids.toHashSet()
            suspend fun loadMembers(from: Long, offset: Int, limit: Int): Array<TdApi.Message> {
                val page = try {
                    client.send(TdApi.GetChatHistory(chatId, from, offset, limit, false)).messages
                } catch (_: TdException) {
                    // Items present in the feed are still available to save.
                    return emptyArray()
                }
                for (message in page) {
                    if (message.mediaAlbumId == albumId && message.id !in deleted) {
                        members.add(message.id)
                        selected[message.id] = SelectedMediaMessage(message.id, false, message)
                    }
                }
                return page
            }
            val page = loadMembers(anchor, -10, 20)
            // TDLib can return a short cached page at a history boundary.
            val newest = page.firstOrNull()
            if (members.size < 10 && newest?.mediaAlbumId == albumId && newest.id < latestId) {
                loadMembers(newest.id, -10, 10)
            }
            var oldest = page.lastOrNull()
            while (members.size < 10 && oldest?.mediaAlbumId == albumId) {
                val next = loadMembers(oldest.id, 0, 10).lastOrNull()
                if (next == null || next.id >= oldest.id) break
                oldest = next
            }
        }
        selected.values.toList()
    }

    suspend fun selectedMediaFile(selected: SelectedMediaMessage): SelectedMediaFile? = onSession {
        val id = replacements[selected.id] ?: selected.id
        val item = timeline[id]
        val archived = item?.archived ?: if (selected.archived || id in deleted) {
            archivedMessages(id, id).firstOrNull()
        } else null
        if (archived != null) {
            archived.selectedMediaFile()?.let { return@onSession it }
            val remoteId = archived.recoverableVideoNoteId() ?: return@onSession null
            val file = client.send(TdApi.GetRemoteFile(remoteId, TdApi.FileTypeVideoNote()))
            files.track(file)
            return@onSession SelectedMediaFile.Download(file, "", "video/mp4", gallery = true)
        }
        if (selected.archived || id in deleted) return@onSession null

        val message = item?.message ?: selected.message ?: client.send(TdApi.GetMessage(chatId, id))
        val canSave = message.selfDestructType == null &&
            client.send(TdApi.GetMessageProperties(chatId, id)).canBeSaved
        if (!canSave) return@onSession SelectedMediaFile.Protected
        if (id in deleted) return@onSession null
        (timeline[id]?.content ?: item?.content ?: message.content).selectedMediaFile()?.also {
            files.track(it.file)
        }
    }

    private fun viewerMedia(message: TdApi.Message, content: TdApi.MessageContent, image: MediaImage?): ViewerMedia? {
        if (image == null || message.selfDestructType != null) return null
        val source = content.viewerSource() ?: return null
        archive.seen(arrayOf(message))
        files.track(source.file)
        val signature = message.authorSignature.takeIf { it.isNotBlank() }
        val senderKey = message.senderId.senderKey().takeIf { signature == null }
        val sender = signature ?: people.cachedName(senderKey) ?: title
        return ViewerMedia(
            message.id, sender, senderKey, viewerClock.dateTime(message.date), image, source.file.id, source.mime, source.name,
            source.motion, source.loop, source.previewOnly, message.canBeSaved,
            attachment = if (content is TdApi.MessageDocument) FileAttachment(
                fileId = source.file.id,
                name = source.name,
                mime = source.mime,
                size = source.file.size.takeIf { it > 0 } ?: source.file.expectedSize,
                canExport = message.canBeSaved
            ) else null,
            isPhoto = content is TdApi.MessagePhoto, streamSize = source.streamSize, caption = content.formattedText(),
            videoReply = if (content is TdApi.MessageVideo && message.sendingState == null && message.schedulingState == null) {
                ViewerVideoReply(message.id, message.topicId)
            } else null
        )
    }

    fun cancelUpload(id: Long) = scope.launch {
        if (timeline[id]?.message?.sendingState !is TdApi.MessageSendingStatePending) return@launch
        try {
            client.send(TdApi.DeleteMessages(chatId, longArrayOf(id), true))
        } catch (_: TdException) {
            mutableActionErrors.tryEmit(R.string.attachment_cancel_error)
        }
    }

    fun sendVoice(recording: RecordedVoice, mode: SendMode, origin: Rect?) = appScope.launch {
        if (!active || !mutableComposer.value.voiceAllowed) {
            recordedFiles.discard(listOf(recording.file))
            return@launch
        }
        // Another message on its way must not cost the user their recording, even if they leave the chat meanwhile.
        while (true) (sendJob?.takeIf { it.isActive } ?: break).join()
        val voice = TdApi.InputVoiceNote(
            TdApi.InputFileLocal(recording.file.absolutePath), recording.duration, recording.waveform
        )
        sendContent(
            TdApi.InputMessageVoiceNote(voice, null, null), recordings = listOf(recording.file), mode = mode,
            entrance = origin?.let { MessageEntranceOrigin(MessageEntranceKind.Voice, it) }
        )
    }

    fun sendVideoNote(raw: File, mode: SendMode, origin: Rect?) = appScope.launch {
        if (!active || !mutableComposer.value.videoNoteAllowed) {
            recordedFiles.discard(listOf(raw))
            return@launch
        }
        // A long recording goes out as several messages, and each of them costs.
        var paidParts = if (mutableComposer.value.messagePrice == 0L) 1 else videoNoteParts(raw)
        var price = approvePrice(paidParts, mode, recording = true)
        if (price == null || !active) {
            recordedFiles.discard(listOf(raw))
            return@launch
        }
        // Cropping a long recording takes a while. It must hold neither the composer nor the closing of the chat,
        // so the draft it answers is taken now and the clips follow on their own.
        val draft = takeDraft()
        val effectiveMode = mode.copy(silent = mode.silent || defaultSilent)
        val animation = origin?.takeIf { mode.schedule == null }?.let {
            PendingMessageEntrance(nextSendingId.incrementAndGet(), MessageEntranceOrigin(MessageEntranceKind.VideoNote, it))
        }
        var remaining = emptyList<File>()
        var error: String? = null
        updatePreparing(1)
        try {
            var first = true
            notePreparation.withLock {
                prepareVideoNotes(context, raw).collect { recording ->
                    remaining = listOf(recording.file, recording.thumbnail)
                    // Cuts fall on key frames, so there can be one part more than the question counted.
                    if (paidParts-- <= 0 && price != null && price != 0L) price = approvePrice(1, mode, recording = true)
                    val stars = price ?: return@collect recordedFiles.discard(remaining)
                    if (first && active) pendingEntrance = animation
                    val message = recordedFiles.send(TdApi.SendMessage(
                        chatId, draft.topic, draft.reply?.takeIf { first }?.toInputReply(draft.quote),
                        effectiveMode.options(if (first) animation?.sendingId ?: 0 else 0, stars), null, recording.inputContent()
                    ), remaining)
                    remaining = emptyList()
                    if (first && draft.timecode != null && message.sendingState !is TdApi.MessageSendingStateFailed) {
                        resumeTimecode(draft.timecode)
                    }
                    first = false
                    sent(message, effectiveMode)
                }
            }
        } catch (failure: TdException) {
            error = sendError(failure)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            error = context.getString(R.string.video_record_error)
        } catch (_: RuntimeException) {
            error = context.getString(R.string.video_record_error)
        } finally {
            recordedFiles.discard(remaining)
            if (pendingEntrance === animation) pendingEntrance = null
            updatePreparing(-1)
            if (active && error != null) mutableComposer.value = mutableComposer.value.copy(sendError = error)
        }
    }

    private class TakenDraft(
        val reply: MessageRef?, val quote: TdApi.InputTextQuote?, val topic: TdApi.MessageTopic?, val timecode: TimecodeReply?
    )

    /** Moves the reply out of the composer into a message that is sent later. The text stays. */
    private fun takeDraft(): TakenDraft {
        val taken = TakenDraft(draftReply, draftQuote, threadTopic ?: draftTopic, timecode.value)
        clearTimecode()
        if (draftReply != null) draftChanged = true
        draftReply = null
        draftTopic = null
        updateReplyBar()
        return taken
    }

    private fun updatePreparing(change: Int) {
        mutableComposer.value = mutableComposer.value.let { it.copy(preparingNotes = it.preparingNotes + change) }
    }

    private suspend fun sent(message: TdApi.Message, mode: SendMode) {
        rememberSend(message, mode)
        if (!active) return
        if (!timeline.contains(message.id) && message.id !in deleted) insertLive(message)
        updateReplyBar()
        if (mode.schedule == null) latest()
    }

    private fun RecordedVideoNote.inputContent(): TdApi.InputMessageContent {
        val picture = TdApi.InputThumbnail(
            TdApi.InputFileLocal(thumbnail.absolutePath), VIDEO_NOTE_THUMBNAIL_SIZE, VIDEO_NOTE_THUMBNAIL_SIZE
        )
        return TdApi.InputMessageVideoNote(
            TdApi.InputVideoNote(TdApi.InputFileLocal(file.absolutePath), picture, duration, length), null
        )
    }

    private data class OutgoingContent(
        val content: TdApi.InputMessageContent, val recordings: List<File>, val found: GifItem? = null
    )

    private fun sendContent(
        content: TdApi.InputMessageContent, text: String? = null, recordings: List<File> = emptyList(), mode: SendMode,
        entrance: MessageEntranceOrigin? = null, standalone: Boolean = false
    ) = sendContent(text, mode, entrance, standalone) { flowOf(OutgoingContent(content, recordings)) }

    private fun sendContent(
        text: String? = null, mode: SendMode, entrance: MessageEntranceOrigin? = null, standalone: Boolean = false,
        prepare: () -> Flow<OutgoingContent>
    ) {
        val reply = draftReply
        val quote = draftQuote
        val timecode = timecode.value
        val topic = threadTopic ?: draftTopic
        val effectiveMode = mode.copy(silent = mode.silent || defaultSilent)
        val animation = entrance?.takeIf { mode.schedule == null }?.let {
            PendingMessageEntrance(nextSendingId.incrementAndGet(), it)
        }
        pendingEntrance = animation
        mutableComposer.value = mutableComposer.value.copy(sending = true, sendError = null)
        sendJob = appScope.launch {
            var remaining = emptyList<File>()
            var error: String? = null
            try {
                var first = true
                prepare().collect { item ->
                    remaining = item.recordings
                    val price = approvePrice(1, mode, recording = item.recordings.isNotEmpty()) ?: return@collect
                    // TDLib can keep reading InputFileLocal throughout the upload and any retry.
                    val inputReply = reply?.takeIf { first && !standalone }?.toInputReply(quote)
                    val options = effectiveMode.options(if (first) animation?.sendingId ?: 0 else 0, price)
                    val request = TdApi.SendMessage(chatId, topic, inputReply, options, null, item.content)
                    val message = when {
                        item.found != null -> client.send(TdApi.SendInlineQueryResultMessage(
                            chatId, topic, inputReply, options, item.found.queryId, item.found.resultId, true
                        ))
                        item.recordings.isEmpty() -> client.send(request)
                        else -> recordedFiles.send(request, item.recordings)
                    }
                    remaining = emptyList()
                    if (first) {
                        if (timecode != null && message.sendingState !is TdApi.MessageSendingStateFailed) resumeTimecode(timecode)
                        if (draftText == text) draftContent = plainText("")
                        if (draftReply == reply) {
                            clearTimecode()
                            draftReply = null
                            draftTopic = null
                        }
                        first = false
                    }
                    rememberSend(message, effectiveMode)
                    if (active) {
                        if (!timeline.contains(message.id) && message.id !in deleted) insertLive(message)
                        updateReplyBar()
                        mutableComposer.value = mutableComposer.value.copy(accepted = mutableComposer.value.accepted + 1)
                        if (mode.schedule == null) latest()
                    }
                }
            } catch (failure: TdException) {
                error = sendError(failure)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: java.io.IOException) {
                error = context.getString(R.string.video_record_error)
            } catch (_: RuntimeException) {
                error = context.getString(R.string.video_record_error)
            } finally {
                recordedFiles.discard(remaining)
                if (active) mutableComposer.value = mutableComposer.value.copy(sending = false, sendError = error)
                pendingEntrance = null
            }
        }
    }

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

    suspend fun messageActions(id: Long): MessageActions = onSession {
        val properties = client.send(TdApi.GetMessageProperties(chatId, id))
        val reactions = messageReactionChoices(id)
        val pin = if (properties.canBePinned) pinOptions() else null
        val edit = timeline[id]?.takeIf { properties.canBeEdited && it.archived == null }
            ?.let { it.message.editTarget(it.content) }
        MessageActions(
            reactions, properties.canBeReplied, properties.canBeForwarded, pin, edit,
            MessageDeletionOptions.forChat(
                properties.canBeDeletedOnlyForSelf, properties.canBeDeletedForAllUsers, savedMessages
            ),
            properties.canBeEdited && timeline[id]?.message?.isOutgoing == true && livePoll(id) != null
        )
    }

    suspend fun selectionActions(ids: List<Long>): SelectionMessageActions? = onSession {
        if (ids.size !in 1..maxSelectionActionIds) return@onSession null
        coroutineScope {
            val reactions = ids.map { id -> async { messageReactionChoices(id) } }
            val pinPermissions = ids.map { id ->
                async { client.send(TdApi.GetMessageProperties(chatId, id)).canBePinned }
            }
            // Every target shares the chat's pin options when all targets grant pin permission.
            val pin = if (pinPermissions.awaitAll().all { it }) pinOptions() else null
            SelectionMessageActions(commonSelectionReactions(reactions.awaitAll()), pin)
        }
    }

    private suspend fun messageReactionChoices(id: Long): List<ReactionChoice> = try {
        client.send(TdApi.GetMessageAvailableReactions(chatId, id, 7)).choices()
    } catch (_: TdException) {
        emptyList()
    }

    private suspend fun pinOptions(): PinOptions = when (kind) {
        ChatKind.Private -> {
            if (myId == 0L) myId = client.send(TdApi.GetMe()).id
            if (myId == privatePartner) PinOptions.Silent else PinOptions.Private
        }
        ChatKind.Group -> PinOptions.Group
        ChatKind.Channel -> PinOptions.Silent
    }

    fun beginEdit(edit: MessageEdit) = scope.launch {
        if (edit.id in deleted || mutableComposer.value.sending) return@launch
        mutableComposer.value = mutableComposer.value.copy(edit = edit, editError = false)
    }

    suspend fun beginScheduledEdit(message: TdApi.Message): Boolean = onSession {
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

    suspend fun deletionOptions(ids: List<Long>): MessageDeletionOptions? = onSession {
        if (ids.isEmpty() || ids.any { it in deleted }) return@onSession null
        var self = true
        var everyone = true
        for (id in ids) {
            val properties = client.send(TdApi.GetMessageProperties(chatId, id))
            self = self && properties.canBeDeletedOnlyForSelf
            everyone = everyone && properties.canBeDeletedForAllUsers
            if (!self && !everyone) break
        }
        MessageDeletionOptions.forChat(self, everyone, savedMessages)
    }

    fun queueDeletion(ids: List<Long>, revoke: Boolean) = scope.launch {
        val targets = ids.filterTo(LinkedHashSet()) { id ->
            id !in deleted && pendingDeletions.keys.none { id in it.ids } &&
                committingDeletions.none { id in it.ids }
        }
        if (targets.isEmpty()) return@launch
        val pending = PendingMessageDeletion(targets, revoke)
        pendingDeletions[pending] = scope.launch {
            delay(4_000)
            commitDeletion(pending)
        }
        mutablePendingDeletion.value = pending
        publish()
    }

    fun undoDeletion(pending: PendingMessageDeletion) = scope.launch {
        if (takePendingDeletion(pending)) publish()
    }

    fun flushDeletion() {
        scope.launch { commitPendingDeletions() }
    }

    private fun commitPendingDeletions() {
        pendingDeletions.keys.toList().forEach(::commitDeletion)
    }

    private fun takePendingDeletion(pending: PendingMessageDeletion): Boolean {
        val timeout = pendingDeletions.remove(pending) ?: return false
        timeout.cancel()
        mutablePendingDeletion.value = pendingDeletions.keys.lastOrNull()
        return true
    }

    private fun commitDeletion(pending: PendingMessageDeletion) {
        if (!takePendingDeletion(pending)) return
        committingDeletions += pending
        // The request can outlive the chat screen. Closing the chat waits for it.
        val job = appScope.launch {
            try {
                val targets = pending.ids.filter { it !in deleted }
                if (targets.isEmpty()) return@launch
                val ids = targets.toLongArray()
                client.send(TdApi.DeleteMessages(chatId, ids, pending.revoke))
                remove(ids, retain = true)
                if (active) pinnedMessages.remove(ids)
                if (ids.any { timeline[it]?.isDeleted == true }) {
                    try {
                        archive.awaitPendingWrites()
                    } catch (failure: SQLiteException) {
                        Log.w("MessageSession", "Could not persist deleted messages", failure)
                    }
                }
            } catch (_: TdException) {
                if (active) mutableActionErrors.tryEmit(R.string.message_delete_error)
            } finally {
                committingDeletions -= pending
                deletionJobs.remove(coroutineContext[Job])
                publish()
            }
        }
        deletionJobs += job
    }

    fun react(id: Long, type: Reaction? = null) = scope.launch {
        if (id in deleted || !reacting.add(id)) return@launch
        try {
            val reaction = type ?: run {
                val available = client.send(TdApi.GetMessageAvailableReactions(chatId, id, 7))
                val default = defaultReactionType ?: run {
                    val option = client.send(TdApi.GetOption("default_reaction")) as? TdApi.OptionValueString
                    defaultReactionType ?: option?.value?.let(::defaultReaction)
                }
                val alreadyChosen = timeline[id]?.reactions?.any { it.type == default && it.chosen } == true
                val allowCustom = default is Reaction.Custom && available.allowCustomEmoji &&
                    available.unavailabilityReason == null &&
                    (client.send(TdApi.GetOption("is_premium")) as? TdApi.OptionValueBoolean)?.value == true
                quickReaction(default, available.choices(), alreadyChosen || allowCustom)
            } ?: return@launch
            if (reaction == Reaction.Paid || id in deleted) return@launch
            setReaction(id, reaction, add = !isReactionChosen(id, reaction))
        } catch (_: TdException) {
            mutableActionErrors.tryEmit(R.string.message_reaction_error)
        } finally {
            reacting.remove(id)
        }
    }

    fun react(ids: List<Long>, reaction: Reaction) = scope.launch {
        if (ids.size !in 1..maxSelectionActionIds || reaction == Reaction.Paid ||
            ids.any { it in deleted || it in reacting }
        ) return@launch
        reacting.addAll(ids)
        try {
            val chosen = coroutineScope {
                ids.map { id -> async { id to isReactionChosen(id, reaction) } }.awaitAll().toMap()
            }
            val failed = coroutineScope {
                selectionReactionChanges(chosen).map { (id, add) ->
                    async {
                        if (id in deleted) return@async false
                        try {
                            setReaction(id, reaction, add)
                            true
                        } catch (_: TdException) {
                            false
                        }
                    }
                }.awaitAll().any { !it }
            }
            if (failed) mutableActionErrors.tryEmit(R.string.message_reaction_error)
        } catch (_: TdException) {
            mutableActionErrors.tryEmit(R.string.message_reaction_error)
        } finally {
            reacting.removeAll(ids.toSet())
        }
    }

    private suspend fun isReactionChosen(id: Long, reaction: Reaction): Boolean =
        timeline[id]?.reactions?.any { it.type == reaction && it.chosen }
            ?: client.send(TdApi.GetMessage(chatId, id)).interactionInfo?.reactions
                .chips(id).any { it.type == reaction && it.chosen }

    private suspend fun setReaction(id: Long, reaction: Reaction, add: Boolean) {
        if (add) client.send(TdApi.AddMessageReaction(chatId, id, reaction.toTd(), false, true))
        else client.send(TdApi.RemoveMessageReaction(chatId, id, reaction.toTd()))
    }

    suspend fun emojiThumbnail(id: Long): Int? = onSession {
        emojiThumbnails.getOrPut(id) {
            scope.async {
                try {
                    val sticker = client.send(TdApi.GetCustomEmojiStickers(longArrayOf(id))).stickers
                        .firstOrNull { (it.fullType as? TdApi.StickerFullTypeCustomEmoji)?.customEmojiId == id }
                    val thumbnail = sticker?.thumbnail?.takeIf {
                        it.format is TdApi.ThumbnailFormatWebp || it.format is TdApi.ThumbnailFormatJpeg ||
                            it.format is TdApi.ThumbnailFormatPng
                    }?.file
                    val image = thumbnail ?: sticker?.takeIf { it.format is TdApi.StickerFormatWebp }?.sticker
                    image?.let(files::track)
                    image?.id
                } catch (_: TdException) {
                    null
                }
            }
        }.await()
    }

    suspend fun reactors(chip: ReactionChip, offset: String): ReactorsPage = onSession {
        val page = client.send(TdApi.GetMessageAddedReactions(chatId, chip.messageId, chip.type.toTd(), offset, 40))
        val keys = page.reactions.mapNotNull { it.senderId.senderKey() }.distinct()
        val users = coroutineScope { keys.map { key -> async { Reactor(key, people.resolve(key)) } }.awaitAll() }
        ReactorsPage(users, page.nextOffset.takeUnless { it == offset }.orEmpty())
    }

    suspend fun prepareForward(ids: List<Long>): ForwardRequest? = onSession {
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
        if (paid.isNotEmpty() && !starsQuestion.withLock {
                askStars(paid.sumOf { (price, count) -> price * count }, paid.sumOf { it.second })
            }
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
                    rememberSend(message, mode)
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
                        rememberSend(message, mode)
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

    suspend fun setPinned(prompt: PinPrompt, notify: Boolean, onlyMe: Boolean) =
        onSession {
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

    private suspend fun <T> onSession(block: suspend () -> T): T =
        withContext(scope.coroutineContext.minusKey(Job)) { block() }

    private fun plainText(text: String) = TdApi.FormattedText(text, emptyArray())
    private fun MessageRef.toInputReply(quote: TdApi.InputTextQuote? = null) = TdApi.InputMessageReplyToMessage(id, quote, 0, "")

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
        savedMessages = chat.isSavedMessages(client.myUserId)
        if (thread == null) title = if (savedMessages) context.getString(R.string.saved_messages) else chat.title
        defaultSilent = chat.defaultDisableNotification
        scheduledMessages.initialize(chat.hasScheduledMessages)
        privatePartner = (chat.type as? TdApi.ChatTypePrivate)?.userId
        secretChat = chat.type is TdApi.ChatTypeSecret
        archive.observeChat(chat)
        kind = when (val type = chat.type) {
            is TdApi.ChatTypeBasicGroup -> ChatKind.Group
            is TdApi.ChatTypeSupergroup -> if (type.isChannel) ChatKind.Channel else ChatKind.Group
            else -> ChatKind.Private
        }
        privatePollsAllowed = savedMessages
        pollPermission = chat.permissions.canSendPolls
        basicPollGroupId = (chat.type as? TdApi.ChatTypeBasicGroup)?.basicGroupId
        superPollGroupId = (chat.type as? TdApi.ChatTypeSupergroup)?.supergroupId
        if (kind == ChatKind.Channel) channelId = (chat.type as TdApi.ChatTypeSupergroup).supergroupId
        if (thread == null) {
            latestId = maxOf(latestId, chat.lastMessage?.id ?: 0L)
            if (!inboxUpdated) {
                lastReadInbox = chat.lastReadInboxMessageId
                unreadCount = chat.unreadCount
            }
            if (unreadReactions == null) unreadReactions = chat.unreadReactionCount
            if (unreadMentions == null) unreadMentions = chat.unreadMentionCount
            timeline.updateReadOutbox(chat.lastReadOutboxMessageId)
        } else {
            archive.seen(thread.roots.toTypedArray())
            thread.info.replyInfo?.let { timeline.updateReadOutbox(it.lastReadOutboxMessageId) }
        }
        openingUnread = initialAnchor == 0L && unreadCount > 0
        openingReadId = lastReadInbox

        originalDraft = if (thread == null) chat.draftMessage else thread.info.draftMessage
        draftContent = (originalDraft?.content as? TdApi.DraftMessageContentText)?.text ?: plainText("")
        (originalDraft?.replyTo as? TdApi.InputMessageReplyToMessage)?.let {
            val target = MessageRef(chatId, it.messageId)
            draftReply = target
            draftQuote = it.quote
            requestOriginal(target)
        }
        defaultPermissions = chat.permissions
        val rights = if (channelId == null) SendRights.of(chat.permissions) else SendRights.None
        mutableComposer.value = ComposerState(
            messagePrice = mutableComposer.value.messagePrice,
            ready = true,
            allowed = rights.text,
            voiceAllowed = rights.voice,
            videoNoteAllowed = rights.videoNote,
            photosAllowed = rights.photos,
            videosAllowed = rights.videos,
            documentsAllowed = rights.documents,
            stickersAllowed = rights.stickers,
            pollsAllowed = privatePollsAllowed && pollPermission,
            channelPoll = channelId != null,
        )
        queuedForceReply?.let(::applyForceReply)
        queuedForceReply = null
        updateReplyBar()
        bots.initialize(chat)
        scope.launch {
            try {
                basicPollGroupId?.let { applyBasicPollRights(client.send(TdApi.GetBasicGroup(it))) }
                superPollGroupId?.let { applySupergroupRights(client.send(TdApi.GetSupergroup(it))) }
            } catch (_: TdException) {
                // A chat with unknown membership or posting rights keeps poll creation disabled.
            }
        }
        chatLoaded = true
        pinnedMessages.refresh()
        scope.launch {
            val partner = privatePartner ?: return@launch
            try {
                if (myId == 0L) myId = client.send(TdApi.GetMe()).id
                if (myId != partner) {
                    val user = client.send(TdApi.GetUser(partner))
                    bots.setPartner(user)
                    if (user.type is TdApi.UserTypeBot) {
                        privatePollsAllowed = client.send(TdApi.CanSendMessageToUser(partner, false)) is
                            TdApi.CanSendMessageToUserResultOk
                        refreshPollRights()
                    }
                    partnerIsRegular = user.type is TdApi.UserTypeRegular
                    setPartnerStatus(user.status)
                    if (partnerIsRegular) loadPartnerLimits(user)
                }
            } catch (_: TdException) {
                // A date can still be selected if the partner's status is unavailable.
            }
        }
    }

    /** A user may refuse voice and video messages, or new chats from anyone without Premium: check before sending. */
    private suspend fun loadPartnerLimits(user: TdApi.User) {
        partnerName = user.firstName.ifBlank { user.lastName }.ifBlank { null }
        try {
            partnerNotesRestricted = client.send(TdApi.GetUserFullInfo(user.id)).hasRestrictedVoiceAndVideoNoteMessages
            val access = client.send(TdApi.CanSendMessageToUser(user.id, false))
            partnerRestrictsNewChats = access is TdApi.CanSendMessageToUserResultUserRestrictsNewChats
            setMessagePrice(access.messagePrice)
        } catch (_: TdException) {
            // Unknown limits leave the composer as the chat's permissions set it; a refused send still reports why.
        }
        refreshSendRights()
    }

    /** The composer's rights in a group or private chat, from everything known so far. */
    private fun refreshSendRights() {
        if (channelId != null) return
        val defaults = defaultPermissions ?: return
        val rights = when (kind) {
            ChatKind.Group -> SendRights.inGroup(
                defaults, pollMemberStatus, if (basicPollGroupId != null) basicGroupActive else true
            )
            ChatKind.Private -> SendRights.of(defaults).withPartnerLimits(partnerNotesRestricted, partnerRestrictsNewChats)
            ChatKind.Channel -> return
        }
        val name = partnerName ?: title
        mutableComposer.value = mutableComposer.value.copy(
            allowed = rights.text,
            voiceAllowed = rights.voice,
            videoNoteAllowed = rights.videoNote,
            photosAllowed = rights.photos,
            videosAllowed = rights.videos,
            documentsAllowed = rights.documents,
            stickersAllowed = rights.stickers,
            notesRefusedBy = name.takeIf { kind == ChatKind.Private && partnerNotesRestricted && !partnerRestrictsNewChats },
            premiumOnlyPartner = name.takeIf { kind == ChatKind.Private && partnerRestrictsNewChats }
        )
    }

    private fun applyBasicPollRights(group: TdApi.BasicGroup) {
        if (group.id != basicPollGroupId) return
        pollMemberStatus = group.status
        pollGroupActive = group.isActive
        basicGroupActive = group.isActive
        refreshPollRights()
        refreshSendRights()
    }

    private fun refreshPollRights() {
        val allowed = when (kind) {
            ChatKind.Private -> privatePollsAllowed && pollPermission
            ChatKind.Group -> pollGroupActive && canSendGroupPolls(pollMemberStatus, pollPermission)
            ChatKind.Channel -> return
        }
        mutableComposer.value = mutableComposer.value.copy(pollsAllowed = allowed)
    }

    private var listedPrice: Long? = null

    private fun loadGroupPrice(group: TdApi.Supergroup) {
        if (listedPrice == group.paidMessageStarCount) return
        listedPrice = group.paidMessageStarCount
        scope.launch {
            try {
                setMessagePrice(client.groupMessagePrice(group))
            } catch (_: TdException) {
                // The server names the price when it refuses a message.
            }
        }
    }

    private fun applySupergroupRights(group: TdApi.Supergroup) {
        if (group.id != superPollGroupId) return
        if (channelId == null) {
            pollMemberStatus = group.status
            pollGroupActive = !group.isDirectMessagesGroup
            refreshPollRights()
            refreshSendRights()
            loadGroupPrice(group)
            return
        }
        val canPost = when (val status = group.status) {
            is TdApi.ChatMemberStatusCreator -> true
            is TdApi.ChatMemberStatusAdministrator -> status.rights.canPostMessages
            else -> false
        }
        mutableComposer.value = mutableComposer.value.copy(
            allowed = canPost, voiceAllowed = canPost, videoNoteAllowed = canPost,
            photosAllowed = canPost, videosAllowed = canPost, documentsAllowed = canPost, stickersAllowed = canPost,
            pollsAllowed = canPost && !group.isDirectMessagesGroup
        )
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
        var archived = if (target == null || id in deleted) archivedMessages(id, id).firstOrNull() else null
        if (target == null && archived == null) return false
        val page = history(id, aroundOffset, pageSize)
        if ((id in deleted || id in deletedDuringLoad) && archived == null) {
            archived = archivedMessages(id, id).firstOrNull() ?: return false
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

    private suspend fun archivedMessages(first: Long, last: Long): List<ArchivedMessage> =
        archive.deleted(chatId, first, last, thread?.key?.id, thread?.rootIds.orEmpty())

    private suspend fun mergeArchived() {
        val first = if (hasOlder) loadedFirst else thread?.key?.id ?: 1L
        val last = if (hasNewer) loadedLast else Long.MAX_VALUE
        if (first > last) return
        val previous = archiveRange
        archiveRange = first..last
        if (previous == null || last < previous.first || first > previous.last) {
            addArchivedPage(archivedMessages(first, last))
        } else {
            if (first < previous.first) addArchivedPage(archivedMessages(first, previous.first - 1))
            if (last > previous.last) addArchivedPage(archivedMessages(previous.last + 1, last))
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

    private fun insertLive(message: TdApi.Message, replacementEntrance: MessageEntrance? = null) {
        if (message.schedulingState != null || message.id in deleted || message.id in deletedDuringLoad ||
            thread != null && (!thread.key.contains(message) || message.id in thread.rootIds)
        ) return
        bots.newMessage(message)
        val entrance = replacementEntrance ?: pendingEntrance?.match(message, SystemClock.uptimeMillis())?.also {
            pendingEntrance = null
        }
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

    private fun requestOriginal(message: TdApi.Message) {
        val reply = message.replyTo as? TdApi.MessageReplyToMessage ?: return
        if (reply.messageId == 0L || reply.chatId == 0L || reply.content != null && reply.origin != null) return
        requestOriginal(MessageRef(reply.chatId, reply.messageId), message.id)
    }

    private fun requestOriginal(target: MessageRef, replyingMessage: Long? = null) {
        if (target.chatId == chatId && timeline.contains(target.id)) return
        if (!replyLookup.add(target)) return
        scope.launch {
            try {
                val original = client.send(TdApi.GetMessage(target.chatId, target.id))
                resolvedReplies[target] = formatting.source(original)
            } catch (_: TdException) {
                if (replyingMessage != null) {
                    try {
                        val original = client.send(TdApi.GetRepliedMessage(chatId, replyingMessage))
                        resolvedReplies[target] = formatting.source(original)
                    } catch (_: TdException) {
                        // Quotes or embedded content remain available when the original cannot be fetched.
                    }
                }
            }
            if (target !in resolvedReplies) missingReplies += target
            timeline.invalidateReply(target)
            updateReplyBar()
            publish()
        }
    }

    private fun updateReplyBar() {
        val reply = draftReply?.let { ref ->
            val source = replySource(ref)
            val quote = draftQuote?.let(formatting::quote)
            if (quote != null) ReplyPreview(ref, source?.let { people.name(it.sender) }, quote.first, quote.second)
            else ReplyPreview(
                ref, source?.let { people.name(it.sender) },
                source?.preview ?: context.getString(
                    if (replyUnavailable(ref)) R.string.message_reply_unavailable else R.string.message_reply_loading
                )
            )
        }
        val placeholder = forceReplyPlaceholder.takeIf { draftReply?.id == forceReplyId }
        if (forceReplyId != 0L && draftReply?.id != forceReplyId) {
            bots.dismissReplyMarkup(forceReplyId)
            forceReplyId = 0L
            forceReplyPlaceholder = null
        }
        mutableComposer.value = mutableComposer.value.copy(reply = reply, replyPlaceholder = placeholder)
    }

    private fun replySource(target: MessageRef): ReplySource? =
        if (target.chatId == chatId && target.id in deleted) null
        else (if (target.chatId == chatId) timeline[target.id]?.replySource() else null) ?: resolvedReplies[target]

    private fun reveal(id: Long, offset: Int) {
        scope.launch {
            timeline.reveal(replacements[id] ?: id, offset)
            publish()
        }
    }

    private fun applyForceReply(message: TdApi.Message) {
        val markup = message.replyMarkup as? TdApi.ReplyMarkupForceReply ?: return
        if (message.isOutgoing || message.schedulingState != null || message.id <= lastForceReplyId ||
            !markup.isPersonal || thread != null && !thread.key.contains(message)
        ) return
        if (!composer.value.ready) {
            queuedForceReply = message
            return
        }
        lastForceReplyId = message.id
        if (!composer.value.allowed || draftReply != null || composer.value.edit != null) return
        forceReplyId = message.id
        forceReplyPlaceholder = markup.inputFieldPlaceholder?.takeIf { it.isNotBlank() }
        val target = MessageRef(chatId, message.id)
        draftReply = target
        draftTopic = message.topicId
        draftChanged = true
        requestOriginal(target)
        updateReplyBar()
    }

    private fun handle(update: TdApi.Update) {
        bots.handle(update)
        scheduledMessages.handle(update)
        when (update) {
            is TdApi.UpdateNewMessage -> if (update.message.chatId == chatId) {
                insertLive(update.message)
                applyForceReply(update.message)
                if (update.message.content is TdApi.MessagePinMessage && thread?.key?.contains(update.message) != false) {
                    pinnedMessages.refresh(resetCurrent = true)
                }
            }
            is TdApi.UpdateMessageContent -> if (update.chatId == chatId) {
                patch(chatId, update.messageId) { content = update.newContent }
                pinnedMessages.contentChanged(update.messageId, update.newContent)
            }
            is TdApi.UpdatePoll -> if (timeline.updatePoll(update.poll)) publish()
            is TdApi.UpdateMessageContentOpened -> patch(update.chatId, update.messageId) { contentOpened = true }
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
                unreadMentions = update.unreadMentionCount
                publish()
            }
            is TdApi.UpdateMessageMentionRead -> if (thread == null && update.chatId == chatId) {
                unreadMentions = update.unreadMentionCount
                publish()
            }
            is TdApi.UpdateChatUnreadReactionCount -> if (thread == null && update.chatId == chatId) {
                unreadReactions = update.unreadReactionCount
                publish()
            }
            is TdApi.UpdateMessageUnreadReactions -> if (update.chatId == chatId) {
                if (thread != null && !thread.containsUpdate(chatId, update.messageId, ::knowsThreadMessage) &&
                    historyJob?.isActive != true
                ) return
                if (thread == null) unreadReactions = update.unreadReactionCount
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
            is TdApi.UpdateDefaultReactionType -> defaultReactionType = update.reactionType.toReaction()
            is TdApi.UpdateMessageSendSucceeded -> replace(update.message, update.oldMessageId)
            is TdApi.UpdateMessageSendFailed -> {
                replace(update.message, update.oldMessageId)
                onUnpaid(update.message)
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
                    if (thread == null && privatePartner != client.myUserId) title = update.title
                    publish()
                }
            }
            is TdApi.UpdateChatPhoto -> people.updatePhoto(update.chatId, update.photo)
            is TdApi.UpdateUser -> {
                people.update(update.user)
                if (update.user.id == privatePartner && myId != 0L && myId != update.user.id) {
                    partnerIsRegular = update.user.type is TdApi.UserTypeRegular
                    setPartnerStatus(update.user.status)
                }
            }
            is TdApi.UpdateUserStatus -> if (update.userId == privatePartner && myId != 0L && myId != update.userId) {
                setPartnerStatus(update.status)
            }
            is TdApi.UpdateChatIsMarkedAsUnread -> if (update.chatId == chatId) {
                markedUnread = update.isMarkedAsUnread
            }
            is TdApi.UpdateChatDefaultDisableNotification -> if (update.chatId == chatId) {
                defaultSilent = update.defaultDisableNotification
            }
            is TdApi.UpdateSupergroup -> applySupergroupRights(update.supergroup)
            is TdApi.UpdateBasicGroup -> applyBasicPollRights(update.basicGroup)
            is TdApi.UpdateChatPermissions -> if (update.chatId == chatId && channelId == null && chatLoaded) {
                defaultPermissions = update.permissions
                refreshSendRights()
                pollPermission = update.permissions.canSendPolls
                refreshPollRights()
            }
            is TdApi.UpdateSupergroupFullInfo -> if (update.supergroupId == superPollGroupId && channelId == null) {
                setMessagePrice(update.supergroupFullInfo.outgoingPaidMessageStarCount)
            }
            is TdApi.UpdateUserFullInfo -> if (update.userId == privatePartner && partnerIsRegular) {
                setMessagePrice(update.userFullInfo.outgoingPaidMessageStarCount)
                val restricted = update.userFullInfo.hasRestrictedVoiceAndVideoNoteMessages
                if (restricted != partnerNotesRestricted) {
                    partnerNotesRestricted = restricted
                    refreshSendRights()
                }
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

    private fun setPartnerStatus(status: TdApi.UserStatus) {
        val available = partnerIsRegular && (status is TdApi.UserStatusOnline || status is TdApi.UserStatusOffline)
        if (mutableComposer.value.whenOnline != available) {
            mutableComposer.value = mutableComposer.value.copy(whenOnline = available)
        }
    }

    private inline fun patch(id: Long, messageId: Long, apply: MessagePatch.() -> Unit) {
        if (id != chatId || messageId in deleted || messageId in deletedDuringLoad) return
        if (timeline.contains(messageId)) {
            timeline.patch(messageId, MessagePatch().apply(apply))
            if (draftReply?.id == messageId) updateReplyBar()
            publish()
        } else if (historyJob?.isActive == true || messageId in liveTail || thread?.rootIds?.contains(messageId) == true) {
            pendingPatches.getOrPut(messageId, ::MessagePatch).apply(apply)
        }
    }

    private fun replace(message: TdApi.Message, oldId: Long) {
        if (message.chatId != chatId || thread != null && !thread.key.contains(message)) return
        if (oldId != message.id) {
            replacements[oldId] = message.id
            deleted += oldId
            val scroll = requestedScroll
            if (scroll?.id == oldId) requestedScroll = scroll.copy(id = message.id)
            if (draftReply?.id == oldId) draftReply = MessageRef(chatId, message.id)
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
        updateReplyBar()
        publish()
    }

    private fun canRetainDeletion(item: MessageItem): Boolean =
        item.isDeleted || archive.enabled.value && item.message.sendingState == null && !item.message.disappears(secretChat)

    private fun remove(ids: LongArray, retain: Boolean) {
        for (id in ids) {
            if (!deleted.add(id)) continue
            liveTail.remove(id)
            liveEntrances.remove(id)
            unseenLive.remove(id)
            pendingPatches.remove(id)
            val item = timeline[id]
            timeline.invalidateReply(MessageRef(chatId, id))
            // TDLib can deliver the update before it returns from DeleteMessages.
            if (item != null && (retain || committingDeletions.any { id in it.ids }) && canRetainDeletion(item)) {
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
        if (draftReply?.id in deleted) cancelReply()
        if (mutableComposer.value.edit?.id in deleted && !mutableComposer.value.sending) cancelEdit()
        publish()
    }

    private fun publish() {
        if (snapshotJob != null || !active) return
        snapshotJob = scope.launch {
            delay(16)
            val allRows = timeline.rows(kind, people, ::replySource, ::replyUnavailable)
            val hasPending = pendingDeletions.isNotEmpty() || committingDeletions.isNotEmpty()
            val rows = if (hasPending) {
                val pendingIds = HashSet<Long>()
                for (pending in pendingDeletions.keys) pendingIds.addAll(pending.ids)
                for (pending in committingDeletions) pendingIds.addAll(pending.ids)
                allRows.mapNotNull { row ->
                    val targets = row.messageIds.filter { it in pendingIds }
                    when {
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
                    hasPending -> rows.indexOfFirst { id in it.messageIds }
                    else -> timeline.indexOfMessage(id)
                }
                if (index >= 0) ScrollTarget(request, index, highlightId, center = id != 0L && highlightId != null, quote) else null
            }
            mutableFeed.value = MessageFeedState(
                title, rows, channel = kind == ChatKind.Channel, loading = !initialized && error == null, hasOlder = initialized && hasOlder,
                hasNewer = initialized && hasNewer, unread = unreadBadge(), unreadReactions = unreadReactions ?: 0,
                unreadMentions = unreadMentions ?: 0,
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

    private fun replyUnavailable(target: MessageRef): Boolean =
        target.chatId == chatId && target.id in deleted || target in missingReplies
}


internal fun shouldClearManualUnreadAfterSend(markedUnread: Boolean?, message: TdApi.Message): Boolean =
    markedUnread == true && message.schedulingState == null && message.sendingState !is TdApi.MessageSendingStateFailed
