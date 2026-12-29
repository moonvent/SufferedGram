package dev.tgclient.messages

import dev.tgclient.bots.BotSession
import dev.tgclient.R
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.PlaybackState
import dev.tgclient.td.TdException
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/** What is being written: the text, the message it answers, and the moment of a playing recording it refers to. */
internal class MessageDraft(
    chat: OpenChat,
    private val playback: MediaPlaybackController,
    private val bots: BotSession,
    private val replies: ReplySources
) : OpenChatPart(chat) {
    private var original: TdApi.DraftMessage? = null

    /** The composer's text with its entities: mentions of people without a username, formatting of a draft from another device. */
    private val mutableContent = MutableStateFlow(plainText(""))
    val formattedText = mutableContent.asStateFlow()
    private var content by mutableContent::value

    /** What is typed now. The composer leaves the screen while messages are selected and starts from this when it returns. */
    val text: String get() = content.text

    /** The message the text answers. */
    var target: MessageRef? = null
        set(value) {
            if (field != value) quote = null
            field = value
        }
    private var quote: TdApi.InputTextQuote? = null
    private var topic: TdApi.MessageTopic? = null
    private var changed = false
    private var forceReplyId = 0L
    private var lastForceReplyId = 0L
    private var forceReplyPlaceholder: String? = null
    private var queuedForceReply: TdApi.Message? = null
    private val mutableTimecode = MutableStateFlow<TimecodeReply?>(null)
    val timecode = mutableTimecode.asStateFlow()
    private var timecodeTracking: Job? = null

    /** The draft as it is when a message starts on its way. What the user changes meanwhile stays in the composer. */
    class Snapshot(
        val text: TdApi.FormattedText, val reply: MessageRef?, val quote: TdApi.InputTextQuote?,
        val topic: TdApi.MessageTopic?, val timecode: TimecodeReply?
    ) {
        fun inputReply() = reply?.toInputReply(quote)
    }

    fun snapshot() = Snapshot(
        // TDLib refuses a message sent to a topic of Saved Messages explicitly.
        content, target, quote, (threadTopic ?: topic).takeUnless { it is TdApi.MessageTopicSavedMessages }, timecode.value
    )

    /** Moves the reply out of the composer into a message that is sent later. The text stays. */
    fun take(): Snapshot {
        val taken = snapshot()
        clearTimecode()
        if (target != null) changed = true
        target = null
        topic = null
        updateBar()
        return taken
    }

    /** The message [taken] was meant for is not sent after all. A reply chosen since then stays. */
    fun putBack(taken: Snapshot) {
        taken.timecode?.let(::resumeTimecode)
        if (!active || target != null || taken.reply == null || taken.timecode?.addedReply == true) return
        target = taken.reply
        quote = taken.quote
        topic = taken.topic
        changed = true
        updateBar()
    }

    /** The message with [sent] was accepted: clears what the user has not changed since. */
    fun accepted(sent: Snapshot, text: String?) {
        if (this.text == text || target == sent.reply && sent.reply != null) changed = true
        if (this.text == text) content = plainText("")
        if (target == sent.reply) {
            clearTimecode()
            target = null
            topic = null
        }
    }

    fun load(draft: TdApi.DraftMessage?) {
        original = draft
        content = (draft?.content as? TdApi.DraftMessageContentText)?.text ?: plainText("")
        (draft?.replyTo as? TdApi.InputMessageReplyToMessage)?.let {
            val ref = MessageRef(chatId, it.messageId)
            target = ref
            quote = it.quote
            replies.request(ref)
        }
    }

    suspend fun save() {
        if (!changed) return
        val before = original?.content as? TdApi.DraftMessageContentText
        val formatted = content.withTimecode(timecode.value?.seconds)
        val draft = if (text.isBlank()) null else TdApi.DraftMessage(
            target?.toInputReply(quote), Instant.now().epochSecond.toInt(),
            TdApi.DraftMessageContentText(formatted, before?.linkPreviewOptions), 0, null
        )
        client.send(TdApi.SetChatDraftMessage(chatId, threadTopic, draft))
    }

    /** [mention] is the entity of a person who was just put into [input]. */
    fun type(input: String, start: PlaybackState?, mention: TdApi.TextEntity? = null) = scope.launch {
        val firstInput = text.isEmpty() && input.isNotEmpty()
        if (text != input) {
            content = content.replacingText(input).withEntity(mention)
            changed = true
        }
        if (start != null && timecode.value == null) attachTimecode(start, firstInput)
    }

    /** Changes the formats of [input], the text as the composer shows it. */
    fun format(input: String, change: (TdApi.FormattedText) -> TdApi.FormattedText) = scope.launch {
        content = change(content.replacingText(input))
        changed = true
    }

    /** Takes [input] over from the composer, which can be ahead of [type]. */
    fun sync(input: String) {
        content = content.replacingText(input)
        changed = true
    }

    /** [input] with the entities that the draft has for it. */
    fun formatted(input: String): TdApi.FormattedText = content.replacingText(input)

    private fun attachTimecode(start: PlaybackState, firstInput: Boolean) {
        val controls = start.controls
        val item = controls.item ?: return
        val ref = MessageRef(item.key.chatId, item.key.messageId)
        if (ref.chatId != chatId || item.archivedPath != null || ref.id in deleted) return
        val media = timeline[ref.id]?.takeIf { it.archived == null && it.content.supportsTimecode() } ?: return
        val message = media.message
        val inScope = thread == null || thread.key.contains(message) || message.id in thread.rootIds
        val canReply = message.sendingState == null && message.schedulingState == null && message.selfDestructType == null
        if (!canAttachTimecode(
                firstInput, mutableComposer.value, ref, target,
                startedInScope = inScope && canReply && controls.started &&
                    playback.controls.value.instance == controls.instance
            )
        ) return
        val owner = Any().takeIf { controls.playRequested }
        val attached = TimecodeReply(
            item, controls.instance, start.positionMs.coerceAtLeast(0) / 1000, addedReply = target == null,
            pauseOwner = owner
        )
        mutableTimecode.value = attached
        target = ref
        topic = message.topicId
        changed = true
        updateBar()
        if (owner != null) {
            scope.launch(Dispatchers.Main.immediate) { playback.pauseForTimecode(attached.instance, owner) }
        }
        timecodeTracking = scope.launch {
            playback.state.collect { position ->
                val current = timecode.value ?: return@collect
                val next = current.follow(position, text.isNotEmpty())
                if (next == null) detachTimecode()
                else {
                    mutableTimecode.value = next
                    if (!next.following) timecodeTracking?.cancel()
                }
            }
        }
    }

    fun clearTimecode() {
        timecodeTracking?.cancel()
        timecodeTracking = null
        mutableTimecode.value = null
    }

    private fun detachTimecode() {
        val current = timecode.value ?: return
        clearTimecode()
        if (current.addedReply) {
            target = null
            topic = null
            changed = true
            updateBar()
        }
    }

    // Resume as soon as TDLib has accepted the message: waiting for the server would restart playback
    // minutes later when the phone is offline.
    fun resumeTimecode(timecode: TimecodeReply) {
        val owner = timecode.pauseOwner ?: return
        appScope.launch(Dispatchers.Main.immediate) { playback.resumeAfterTimecode(timecode.instance, owner) }
    }

    fun reply(id: Long) = scope.launch {
        val composer = mutableComposer.value
        if (!composer.allowed && !composer.voiceAllowed && !composer.videoNoteAllowed &&
            !composer.attachmentsAllowed && !composer.stickersAllowed
        ) return@launch
        val item = timeline[chat.current(id)]?.takeIf { it.archived == null } ?: return@launch
        clearTimecode()
        target = MessageRef(chatId, item.message.id)
        quote = null
        topic = item.message.topicId
        changed = true
        updateBar()
    }

    /** The text to pick a quote from: of a message, or of the album member that has the caption. */
    suspend fun quoteSource(ids: List<Long>): QuoteSource? = onSession {
        val item = ids.mapNotNull { timeline[chat.current(it)] }.firstOrNull {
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
        if (target?.id != (chat.current(id))) return@launch
        this@MessageDraft.quote = quote
        changed = true
        updateBar()
    }

    fun cancelReply() = scope.launch {
        clearTimecode()
        target = null
        topic = null
        changed = true
        updateBar()
    }

    fun updateBar() {
        val reply = target?.let { ref ->
            val source = replies.find(ref)
            val quoted = quote?.let(chat.formatting::quote)
            if (quoted != null) ReplyPreview(ref, source?.let { people.name(it.sender) }, quoted.first, quoted.second)
            else ReplyPreview(
                ref, source?.let { people.name(it.sender) },
                source?.preview ?: context.getString(
                    if (replies.isUnavailable(ref)) R.string.message_reply_unavailable else R.string.message_reply_loading
                )
            )
        }
        val placeholder = forceReplyPlaceholder.takeIf { target?.id == forceReplyId }
        if (forceReplyId != 0L && target?.id != forceReplyId) {
            bots.dismissReplyMarkup(forceReplyId)
            forceReplyId = 0L
            forceReplyPlaceholder = null
        }
        mutableComposer.value = mutableComposer.value.copy(reply = reply, replyPlaceholder = placeholder)
    }

    /** A bot asked for a reply while the chat was still opening. */
    fun applyQueuedForceReply() {
        queuedForceReply?.let(::applyForceReply)
        queuedForceReply = null
    }

    fun applyForceReply(message: TdApi.Message) {
        val markup = message.replyMarkup as? TdApi.ReplyMarkupForceReply ?: return
        if (message.isOutgoing || message.schedulingState != null || message.id <= lastForceReplyId ||
            !markup.isPersonal || thread != null && !thread.key.contains(message)
        ) return
        if (!mutableComposer.value.ready) {
            queuedForceReply = message
            return
        }
        lastForceReplyId = message.id
        if (!mutableComposer.value.allowed || target != null || mutableComposer.value.edit != null) return
        forceReplyId = message.id
        forceReplyPlaceholder = markup.inputFieldPlaceholder?.takeIf { it.isNotBlank() }
        val ref = MessageRef(chatId, message.id)
        target = ref
        topic = message.topicId
        changed = true
        replies.request(ref)
        updateBar()
    }
}
