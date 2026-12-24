package dev.tgclient.messages

import android.content.Context
import dev.tgclient.archive.ArchivedMessage
import dev.tgclient.archive.MessageArchive
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

/**
 * What the parts of an open chat share. The screen reads the flows. Everything else belongs to the session's dispatcher,
 * which runs one coroutine at a time.
 */
internal class OpenChat(
    val context: Context,
    val client: TdClient,
    val files: FileRepository,
    val archive: MessageArchive,
    val appScope: CoroutineScope,
    val chatId: Long,
    var title: String,
    val thread: MessageThread?,
    timeline: () -> MessageTimeline,
    people: () -> MessagePeople,
    val publish: () -> Unit
) {
    val scope = CoroutineScope(appScope.coroutineContext + SupervisorJob(appScope.coroutineContext[Job]))
    val threadTopic = thread?.topic
    val formatting by lazy(LazyThreadSafetyMode.NONE) {
        MessageFormatting(context, files) { action -> scope.launch { action() } }
    }
    val timeline by lazy(LazyThreadSafetyMode.NONE, timeline)
    val people by lazy(LazyThreadSafetyMode.NONE, people)
    val composer = MutableStateFlow(ComposerState())
    val errors = MutableSharedFlow<Int>(extraBufferCapacity = 1)

    /** False once the chat has been left. Work that outlives it must not touch the screen's state any more. */
    var active = true
    var kind = ChatKind.Private
    var savedMessages = false
    var defaultSilent = false
    val deleted = HashSet<Long>()

    /** Ids that a message had before the server accepted it, with the final ones. */
    val replacements = HashMap<Long, Long>()

    fun current(id: Long): Long = replacements[id] ?: id

    suspend fun <T> onSession(block: suspend () -> T): T =
        withContext(scope.coroutineContext.minusKey(Job)) { block() }

    suspend fun archivedMessages(first: Long, last: Long): List<ArchivedMessage> =
        archive.deleted(chatId, first, last, thread?.key?.id, thread?.rootIds.orEmpty())
}

/** A part of an open chat with its own state: polls, reactions, sending and so on. */
internal abstract class OpenChatPart(protected val chat: OpenChat) {
    protected val context get() = chat.context
    protected val client get() = chat.client
    protected val files get() = chat.files
    protected val archive get() = chat.archive
    protected val appScope get() = chat.appScope
    protected val scope get() = chat.scope
    protected val chatId get() = chat.chatId
    protected val thread = chat.thread
    protected val threadTopic get() = chat.threadTopic
    protected val timeline get() = chat.timeline
    protected val people get() = chat.people
    protected val deleted: Set<Long> get() = chat.deleted
    protected val active get() = chat.active
    protected val mutableComposer get() = chat.composer

    protected fun report(error: Int) {
        chat.errors.tryEmit(error)
    }

    protected fun publish() = chat.publish()

    protected suspend fun <T> onSession(block: suspend () -> T): T = chat.onSession(block)
}

internal fun plainText(text: String) = TdApi.FormattedText(text, emptyArray())

internal fun MessageRef.toInputReply(quote: TdApi.InputTextQuote? = null) = TdApi.InputMessageReplyToMessage(id, quote, 0, "")
