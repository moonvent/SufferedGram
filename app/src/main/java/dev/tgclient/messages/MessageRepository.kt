package dev.tgclient.messages

import android.content.Context
import dev.tgclient.archive.MessageArchive
import dev.tgclient.bots.BotKeyboardHistory
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.RecordedFiles
import dev.tgclient.stickers.GifLibrary
import dev.tgclient.stickers.StickerLibrary
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

class MessageRepository internal constructor(
    private val context: Context,
    private val client: TdClient,
    private val files: FileRepository,
    private val archive: MessageArchive,
    private val scope: CoroutineScope,
    private val playback: MediaPlaybackController,
    private val recordedFiles: RecordedFiles
) {
    private val active = mutableMapOf<Long, MessageSession>()
    private val closing = mutableMapOf<Long, Job>()

    private val botKeyboards = BotKeyboardHistory()
    private val commenterAvatars = CommenterAvatars(context, files)
    private val stickers = StickerLibrary(client)
    private val gifs = GifLibrary(client)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect {
                commenterAvatars.handle(it)
                stickers.handle(it)
            }
        }
    }

    internal fun session(id: Long, title: String, anchor: Long, fromNotification: Boolean, thread: MessageThread? = null) =
        MessageSession(
            context, client, files, archive, recordedFiles, scope, id, title, anchor, fromNotification,
            thread, commenterAvatars, playback, botKeyboards, stickers, gifs
        )

    internal suspend fun thread(chatId: Long, messageId: Long, title: String, fromReplies: Boolean = false): MessageThread? =
        withContext(scope.coroutineContext.minusKey(Job)) {
            try {
                val root = if (fromReplies) {
                    val message = client.send(TdApi.GetMessage(chatId, messageId))
                    (message.topicId as? TdApi.MessageTopicThread)?.messageThreadId ?: messageId
                } else messageId
                if (!client.send(TdApi.GetMessageProperties(chatId, root)).canGetMessageThread) return@withContext null
                val info = client.send(TdApi.GetMessageThread(chatId, root))
                if (info.messageThreadId == 0L || info.messages.none { it.chatId == info.chatId }) return@withContext null
                MessageThread(info, threadSubtitle(info, chatId, title))
            } catch (_: TdException) {
                null
            }
        }

    private fun threadSubtitle(info: TdApi.MessageThreadInfo, sourceChatId: Long, title: String): String {
        if (info.chatId == sourceChatId) {
            val forward = info.messages.lastOrNull()?.forwardInfo
            val channel = forward?.origin as? TdApi.MessageOriginChannel
            if (channel != null && forward.source?.chatId == channel.chatId) {
                commenterAvatars.chatTitle(channel.chatId)?.takeIf(String::isNotBlank)?.let { return it }
            }
        }
        return title
    }

    internal fun open(session: MessageSession) {
        scope.launch {
            if (active[session.chatId] === session) return@launch
            active[session.chatId]?.let(::beginClose)
            active[session.chatId] = session
            session.startAfter(closing[session.chatId])
        }
    }

    internal fun close(session: MessageSession) {
        scope.launch {
            if (active[session.chatId] === session) beginClose(session)
        }
    }

    private fun beginClose(session: MessageSession) {
        val id = session.chatId
        active.remove(id)
        val previous = closing[id]
        session.stop()
        val close = scope.launch {
            previous?.join()
            session.finish()
        }
        closing[id] = close
        close.invokeOnCompletion {
            scope.launch { if (closing[id] === close) closing.remove(id) }
        }
    }

    internal fun onClockChanged() {
        scope.launch { active.values.forEach(MessageSession::refreshClock) }
    }
}
