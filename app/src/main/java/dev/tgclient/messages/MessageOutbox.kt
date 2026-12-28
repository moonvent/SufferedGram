package dev.tgclient.messages

import java.util.concurrent.atomic.AtomicInteger
import dev.tgclient.media.videoNoteParts
import dev.tgclient.stars.lacksStars
import dev.tgclient.stars.messagePrice
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.geometry.Rect
import dev.tgclient.bots.BotChatType
import dev.tgclient.bots.BotSession
import dev.tgclient.bots.PrivateBot
import dev.tgclient.bots.botCommandText
import dev.tgclient.R
import dev.tgclient.ui.GeoPoint
import dev.tgclient.media.RecordedFiles
import dev.tgclient.media.prepareVideoNotes
import dev.tgclient.media.RecordedVideoNote
import dev.tgclient.media.RecordedVoice
import dev.tgclient.media.RecordingTarget
import dev.tgclient.media.UnsentRecording
import dev.tgclient.media.UnsentRecordings
import dev.tgclient.media.recordingDirectory
import dev.tgclient.media.VIDEO_NOTE_THUMBNAIL_SIZE
import dev.tgclient.stickers.GifItem
import dev.tgclient.td.TdException
import java.io.File
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.TdApi

private val nextSendingId = AtomicInteger()

/**
 * Sends messages. Sending outlives the screen: it runs in the app's scope and touches the chat's state only while the chat
 * is open. [show] puts a message that TDLib accepted into the feed, [remember] keeps the marks it was sent with.
 */
internal class MessageOutbox(
    chat: OpenChat,
    private val recordedFiles: RecordedFiles,
    private val draft: MessageDraft,
    private val payments: PaidMessages,
    private val bots: BotSession,
    private val show: (TdApi.Message) -> Unit,
    private val showLatest: () -> Unit,
    private val remember: (TdApi.Message, SendMode) -> Unit
) : OpenChatPart(chat) {
    private var job: Job? = null
    private val notePreparation = Mutex()
    private var resending = false
    private var pendingEntrance: PendingMessageEntrance? = null

    /** How many recordings for this chat were refused and wait for the user. */
    val unsent = recordedFiles.unsent.items.map { items -> items.count(::belongsHere) }.distinctUntilChanged()

    /** Waits for the message on its way. Recordings that are still being prepared are not waited for. */
    suspend fun await() {
        job?.join()
    }

    /** The animation from the composer for [message], once. */
    fun takeEntrance(message: TdApi.Message): MessageEntrance? =
        pendingEntrance?.match(message, SystemClock.uptimeMillis())?.also { pendingEntrance = null }

    fun send(
        text: String, mode: SendMode, origin: Rect?,
        shownTimecode: TimecodeReply? = null, standalone: Boolean = false
    ) = scope.launch {
        if (job?.isActive == true) return@launch
        val outgoingText = mutableComposer.value.textToSend(text) ?: return@launch
        draft.sync(text)
        val outgoing = if (outgoingText == text) draft.formatted(text) else plainText(outgoingText)
        val seconds = draft.timecode.value.secondsForSend(shownTimecode)
        sendContent(
            TdApi.InputMessageText(outgoing.withTimecode(seconds), null, false),
            text = text, mode = mode, standalone = standalone,
            entrance = origin?.let { MessageEntranceOrigin(MessageEntranceKind.Text, it) }
        )
    }

    private fun sendError(failure: TdException): String {
        if (failure.lacksStars) return context.getString(R.string.stars_not_enough)
        Log.w("MessageOutbox", "Sending failed: ${failure.code} ${failure.message}")
        return listOf(context.getString(R.string.message_send_error, failure.code), failure.message)
            .filter(String::isNotBlank).joinToString("\n")
    }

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
            report(R.string.bot_action_failed)
            return@onSession
        }
        val contact = TdApi.Contact(me.phoneNumber, me.firstName, me.lastName, "", me.id)
        sendBotContent(TdApi.InputMessageContact(contact), replyId, topic)
    }

    private suspend fun sendBotContent(
        content: TdApi.InputMessageContent, replyId: Long? = null, topic: TdApi.MessageTopic? = null
    ) {
        if (!active || !mutableComposer.value.allowed) return
        val mode = SendMode(silent = chat.defaultSilent)
        val price = payments.approve(1) ?: return
        val message = client.send(TdApi.SendMessage(
            chatId, threadTopic ?: topic, replyId?.let { MessageRef(chatId, it).toInputReply() },
            mode.options(stars = price), null, content
        ))
        remember(message, mode)
        if (active) {
            show(message)
            showLatest()
        }
    }

    /** Forwards the selected messages into this same chat (and thread), as Reply does for several messages. */
    fun forwardHere(ids: List<Long>) = scope.launch {
        if (!active || !mutableComposer.value.allowed) return@launch
        val mode = SendMode(silent = chat.defaultSilent)
        val price = payments.approve(ids.distinct().size) ?: return@launch
        for (chunk in ids.distinct().sorted().chunked(100)) {
            try {
                val result = client.send(
                    TdApi.ForwardMessages(chatId, threadTopic, chatId, chunk.toLongArray(), mode.options(stars = price * chunk.size), false, false)
                )
                for (message in result.messages) {
                    if (message == null || message.sendingState is TdApi.MessageSendingStateFailed) continue
                    remember(message, mode)
                    if (active) show(message)
                }
            } catch (_: TdException) {
                report(R.string.message_forward_error)
                break
            }
        }
        if (active) showLatest()
    }

    fun sendSticker(sticker: TdApi.Sticker, mode: SendMode, suggestionText: String? = null) = scope.launch {
        val composer = mutableComposer.value
        if (!active || !composer.stickersAllowed || composer.edit != null || job?.isActive == true) return@launch
        val input = TdApi.InputSticker(TdApi.InputFileId(sticker.sticker.id), null, sticker.width, sticker.height)
        sendContent(TdApi.InputMessageSticker(input, sticker.emoji), text = suggestionText, mode = mode)
    }

    fun sendGif(gif: GifItem, mode: SendMode) = scope.launch {
        val composer = mutableComposer.value
        if (!active || !composer.stickersAllowed || composer.edit != null || job?.isActive == true) return@launch
        val content = with(gif.animation) {
            TdApi.InputMessageAnimation(
                TdApi.InputAnimation(TdApi.InputFileId(animation.id), null, intArrayOf(), duration, width, height), null, false, false
            )
        }
        sendContent(mode = mode) { flowOf(OutgoingContent(content, emptyList(), gif.takeIf { it.queryId != 0L })) }
    }

    fun sendPoll(poll: PollDraft, mode: SendMode) = scope.launch {
        val composer = mutableComposer.value
        if (!active || !composer.pollsAllowed || composer.edit != null || job?.isActive == true ||
            !poll.isValid(composer.maxPollOptions, composer.maxPollPeriod)
        ) return@launch
        sendContent(poll.toInput(composer.channelPoll), mode = mode)
    }

    fun sendLocation(point: GeoPoint, accuracy: Float, mode: SendMode) = scope.launch {
        val composer = mutableComposer.value
        if (!active || !composer.allowed || composer.edit != null || job?.isActive == true) return@launch
        val location = TdApi.Location(point.latitude, point.longitude, accuracy.toDouble())
        sendContent(TdApi.InputMessageLocation(location), mode = mode)
    }

    fun sendAttachments(
        selection: StagedAttachments, text: String, mode: SendMode,
        shownTimecode: TimecodeReply? = null, standalone: Boolean = false
    ) = scope.launch {
        val permissions = mutableComposer.value
        if (!active || selection.sources.isEmpty() || job?.isActive == true || !selection.canSend(permissions)) return@launch
        if (selection.shareCache?.acquire() == false) return@launch
        val asMedia = selection.asMedia
        val captionText = draft.formatted(text)
        val sent = draft.snapshot()
        val timecode = sent.timecode
        val seconds = timecode.secondsForSend(shownTimecode)
        val effectiveMode = mode.copy(silent = mode.silent || chat.defaultSilent)
        mutableComposer.value = permissions.copy(sending = true, sendError = null)
        job = appScope.launch {
            var accepted = 0
            var passed = 0
            var error: String? = null
            var remaining = emptyList<Attachment>()
            try {
                val price = payments.approve(selection.sources.size, mode) ?: return@launch
                remaining = prepareAttachments(context, recordedFiles, selection.sources, asMedia, permissions)
                for (size in attachmentBatchSizes(remaining.map(Attachment::isGif), asMedia, selection.breaks)) {
                    val batch = remaining.take(size)
                    val contents = batch.mapIndexed { index, item ->
                        val caption = if (accepted == 0 && index == 0) {
                            captionText.withTimecode(seconds).takeIf { it.text.isNotBlank() }
                        } else null
                        item.content(asMedia, caption)
                    }
                    val inputReply = if (accepted == 0 && !standalone) sent.inputReply() else null
                    val options = effectiveMode.options(stars = price * size)
                    val messages = if (size == 1) {
                        val request = TdApi.SendMessage(chatId, sent.topic, inputReply, options, null, contents.single())
                        listOf(recordedFiles.send(request, batch.single().cacheFiles()))
                    } else {
                        val request = TdApi.SendMessageAlbum(chatId, sent.topic, inputReply, options, contents.toTypedArray())
                        recordedFiles.sendAlbum(request, batch.map(Attachment::cacheFiles))
                    }
                    remaining = remaining.drop(size)
                    passed += size
                    if (accepted == 0) {
                        if (timecode != null && messages.none { it.sendingState is TdApi.MessageSendingStateFailed }) {
                            draft.resumeTimecode(timecode)
                        }
                        draft.accepted(sent, text)
                    }
                    accepted += messages.size
                    messages.forEach { remember(it, effectiveMode) }
                    if (active) messages.forEach(show)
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
                selection.deleteCaptures(if (active) selection.sources.take(passed) else selection.sources)
                if (active) {
                    draft.updateBar()
                    val current = mutableComposer.value
                    mutableComposer.value = current.copy(
                        sending = false, accepted = current.accepted + if (accepted > 0) 1 else 0, sendError = error,
                        unsent = selection.sources.size - passed
                    )
                    if (accepted > 0 && mode.schedule == null) showLatest()
                }
            }
        }.also { job -> job.invokeOnCompletion { selection.shareCache?.release() } }
    }

    suspend fun sendViewerReply(target: ViewerVideoReply, seconds: Long?, text: String): Boolean = onSession {
        if (!active || !mutableComposer.value.allowed || target.messageId in deleted || text.isBlank()) {
            return@onSession false
        }
        try {
            val reply = MessageRef(chatId, target.messageId).toInputReply()
            val content = TdApi.InputMessageText(plainText(timecodeText(text, seconds)), null, false)
            val mode = SendMode(silent = chat.defaultSilent)
            val price = payments.approve(1) ?: return@onSession false
            val message = client.send(TdApi.SendMessage(
                chatId, threadTopic ?: target.topic, reply, mode.options(stars = price), null, content
            ))
            remember(message, mode)
            message.sendingState !is TdApi.MessageSendingStateFailed
        } catch (_: TdException) {
            false
        }
    }

    fun cancelUpload(id: Long) = scope.launch {
        if (timeline[id]?.message?.sendingState !is TdApi.MessageSendingStatePending) return@launch
        try {
            client.send(TdApi.DeleteMessages(chatId, longArrayOf(id), true))
        } catch (_: TdException) {
            report(R.string.attachment_cancel_error)
        }
    }

    fun sendVoice(recording: RecordedVoice, mode: SendMode, origin: Rect?) = appScope.launch {
        if (!active || !mutableComposer.value.voiceAllowed) {
            recordedFiles.unsent.keep(recording.file, RecordingTarget(chatId, thread?.key?.id, threadTopic, null, mode), recording)
            return@launch
        }
        // Another message on its way must not cost the user their recording, even if they leave the chat meanwhile.
        while (true) (job?.takeIf { it.isActive } ?: break).join()
        sendContent(mode = mode, entrance = origin?.let { MessageEntranceOrigin(MessageEntranceKind.Voice, it) }, voice = recording) {
            flowOf(OutgoingContent(recording.inputContent(), listOf(recording.file)))
        }
    }

    /** [recorded] is still being written: the file, or null when there is nothing to send. */
    fun sendVideoNote(recorded: Deferred<File?>, mode: SendMode, origin: Rect?) = appScope.launch {
        if (!active || !mutableComposer.value.videoNoteAllowed) {
            recorded.await()?.let {
                recordedFiles.unsent.keep(it, RecordingTarget(chatId, thread?.key?.id, threadTopic, null, mode))
            }
            return@launch
        }
        // Finishing and cropping a recording takes a while. It must hold neither the composer nor the closing of the chat,
        // so the draft it answers is taken now and the clips follow on their own.
        val taken = draft.take()
        updatePreparing(1)
        val raw = try {
            recorded.await()
        } finally {
            updatePreparing(-1)
        }
        if (raw == null) return@launch draft.putBack(taken)
        val paid = mutableComposer.value.messagePrice != 0L
        if (paid && !active) {
            // Nobody is there to agree to the price.
            recordedFiles.unsent.keep(raw, target(taken, mode))
            return@launch
        }
        // A long recording goes out as several messages, and each of them costs.
        val parts = if (paid) videoNoteParts(raw) else 1
        val price = payments.approve(parts, mode, recording = true)
        if (price == null) {
            recordedFiles.discard(listOf(raw))
            return@launch draft.putBack(taken)
        }
        val effectiveMode = mode.copy(silent = mode.silent || chat.defaultSilent)
        val animation = origin?.takeIf { mode.schedule == null }?.let {
            PendingMessageEntrance(nextSendingId.incrementAndGet(), MessageEntranceOrigin(MessageEntranceKind.VideoNote, it))
        }
        sendNotes(raw, target(taken, effectiveMode), taken.inputReply(), taken.timecode, price, parts, animation)
    }

    private fun target(sent: MessageDraft.Snapshot, mode: SendMode) =
        RecordingTarget(chatId, thread?.key?.id, sent.topic, sent.reply?.id, mode)

    /** Sends [raw] in as many messages as it takes. What could not be sent goes to [UnsentRecordings]. */
    private suspend fun sendNotes(
        raw: File, target: RecordingTarget, reply: TdApi.InputMessageReplyTo?, timecode: TimecodeReply?,
        approvedPrice: Long, approvedParts: Int, animation: PendingMessageEntrance?
    ) {
        var price: Long? = approvedPrice
        var paidParts = approvedParts
        var remaining = emptyList<File>()
        var error: String? = null
        var first = true
        // Only the first part answers a message.
        suspend fun keep(file: File) = recordedFiles.unsent.keep(file, if (first) target else target.copy(replyId = null))
        mutableComposer.value = mutableComposer.value.copy(sendError = null)
        updatePreparing(1)
        try {
            notePreparation.withLock {
                prepareVideoNotes(context, raw).collect { recording ->
                    remaining = listOf(recording.file, recording.thumbnail)
                    if (error != null) {
                        // An earlier part was refused. The rest waits with it, so that the order stays.
                        keep(recording.file)
                        remaining = listOf(recording.thumbnail)
                        return@collect recordedFiles.discard(remaining)
                    }
                    // Cuts fall on key frames, so there can be one part more than the question counted.
                    if (paidParts-- <= 0 && price != null && price != 0L) price = payments.approve(1, target.mode, recording = true)
                    val stars = price ?: return@collect recordedFiles.discard(remaining)
                    if (first && active) pendingEntrance = animation
                    val message = try {
                        recordedFiles.send(TdApi.SendMessage(
                            chatId, target.topic, reply.takeIf { first },
                            target.mode.options(if (first) animation?.sendingId ?: 0 else 0, stars), null, recording.inputContent()
                        ), remaining)
                    } catch (failure: TdException) {
                        error = sendError(failure)
                        keep(recording.file)
                        first = false
                        remaining = listOf(recording.thumbnail)
                        return@collect recordedFiles.discard(remaining)
                    }
                    remaining = emptyList()
                    if (first && timecode != null && message.sendingState !is TdApi.MessageSendingStateFailed) {
                        draft.resumeTimecode(timecode)
                    }
                    first = false
                    sent(message, target.mode)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: java.io.IOException) {
            error = preparationError(failure)
            keep(raw)
        } catch (failure: RuntimeException) {
            error = preparationError(failure)
            keep(raw)
        } finally {
            recordedFiles.discard(remaining)
            if (pendingEntrance === animation) pendingEntrance = null
            updatePreparing(-1)
            if (active && error != null) mutableComposer.value = mutableComposer.value.copy(sendError = error)
        }
    }

    private fun preparationError(failure: Exception): String {
        Log.w("MessageOutbox", "Could not prepare a round video", failure)
        return context.getString(R.string.video_record_error)
    }

    private fun belongsHere(item: UnsentRecording) = item.target.chatId == chatId && item.target.threadId == thread?.key?.id

    fun deleteUnsent() = appScope.launch {
        recordedFiles.unsent.items.value.filter(::belongsHere).forEach { recordedFiles.unsent.delete(it) }
        if (active) mutableComposer.value = mutableComposer.value.copy(sendError = null)
    }

    fun resendUnsent() = appScope.launch {
        if (!active || resending) return@launch
        resending = true
        try {
            for (item in recordedFiles.unsent.items.value.filter(::belongsHere)) resend(item)
        } finally {
            resending = false
        }
    }

    private suspend fun resend(item: UnsentRecording) {
        val date = (item.target.mode.schedule as? TdApi.MessageSchedulingStateSendAtDate)?.sendDate
        val missed = date != null && date <= System.currentTimeMillis() / 1000
        val target = if (missed) item.target.copy(mode = item.target.mode.copy(schedule = null)) else item.target
        val parts = if (item.voice != null || mutableComposer.value.messagePrice == 0L) 1 else videoNoteParts(item.file)
        val price = payments.approve(parts, target.mode, recording = true) ?: return
        val file = recordedFiles.unsent.take(item, context.recordingDirectory(client.slot)) ?: return
        val reply = target.replyId?.let { MessageRef(chatId, it).toInputReply() }
        if (item.voice == null) return sendNotes(file, target, reply, null, price, parts, null)
        val voice = item.voice.copy(file = file)
        var error: String? = null
        try {
            val request = TdApi.SendMessage(chatId, target.topic, reply, target.mode.options(stars = price), null, voice.inputContent())
            sent(recordedFiles.send(request, listOf(file)), target.mode)
        } catch (failure: TdException) {
            error = sendError(failure)
            recordedFiles.unsent.keep(file, target, voice)
        }
        if (active) mutableComposer.value = mutableComposer.value.copy(sendError = error)
    }

    private fun updatePreparing(change: Int) {
        mutableComposer.value = mutableComposer.value.let { it.copy(preparingNotes = it.preparingNotes + change) }
    }

    private suspend fun sent(message: TdApi.Message, mode: SendMode) {
        remember(message, mode)
        if (!active) return
        show(message)
        draft.updateBar()
        if (mode.schedule == null) showLatest()
    }

    private fun RecordedVoice.inputContent(): TdApi.InputMessageContent = TdApi.InputMessageVoiceNote(
        TdApi.InputVoiceNote(TdApi.InputFileLocal(file.absolutePath), duration, waveform), null, null
    )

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
        content: TdApi.InputMessageContent, text: String? = null, mode: SendMode,
        entrance: MessageEntranceOrigin? = null, standalone: Boolean = false
    ) = sendContent(text, mode, entrance, standalone) { flowOf(OutgoingContent(content, emptyList())) }

    private fun sendContent(
        text: String? = null, mode: SendMode, entrance: MessageEntranceOrigin? = null, standalone: Boolean = false,
        voice: RecordedVoice? = null, prepare: () -> Flow<OutgoingContent>
    ) {
        val sent = draft.snapshot()
        val effectiveMode = mode.copy(silent = mode.silent || chat.defaultSilent)
        val animation = entrance?.takeIf { mode.schedule == null }?.let {
            PendingMessageEntrance(nextSendingId.incrementAndGet(), it)
        }
        pendingEntrance = animation
        mutableComposer.value = mutableComposer.value.copy(sending = true, sendError = null)
        job = appScope.launch {
            var remaining = emptyList<File>()
            var error: String? = null
            try {
                var first = true
                prepare().collect { item ->
                    remaining = item.recordings
                    val price = payments.approve(1, mode, recording = item.recordings.isNotEmpty()) ?: return@collect
                    // TDLib can keep reading InputFileLocal throughout the upload and any retry.
                    val inputReply = if (first && !standalone) sent.inputReply() else null
                    val options = effectiveMode.options(if (first) animation?.sendingId ?: 0 else 0, price)
                    val request = TdApi.SendMessage(chatId, sent.topic, inputReply, options, null, item.content)
                    val message = when {
                        item.found != null -> client.send(TdApi.SendInlineQueryResultMessage(
                            chatId, sent.topic, inputReply, options, item.found.queryId, item.found.resultId, true
                        ))
                        item.recordings.isEmpty() -> client.send(request)
                        else -> recordedFiles.send(request, item.recordings)
                    }
                    remaining = emptyList()
                    if (first) {
                        if (sent.timecode != null && message.sendingState !is TdApi.MessageSendingStateFailed) draft.resumeTimecode(sent.timecode)
                        draft.accepted(sent, text)
                        first = false
                    }
                    remember(message, effectiveMode)
                    if (active) {
                        show(message)
                        draft.updateBar()
                        mutableComposer.value = mutableComposer.value.copy(accepted = mutableComposer.value.accepted + 1)
                        if (mode.schedule == null) showLatest()
                    }
                }
            } catch (failure: TdException) {
                error = sendError(failure)
                if (voice != null && remaining.isNotEmpty()) {
                    recordedFiles.unsent.keep(voice.file, target(sent, effectiveMode), voice)
                    remaining = emptyList()
                }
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
}
