package dev.tgclient.messages

import android.content.Context
import dev.tgclient.archive.MessageArchive
import dev.tgclient.files.FileRepository
import dev.tgclient.media.RecordedFiles
import dev.tgclient.td.TdClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MessageRepository internal constructor(
    private val context: Context,
    private val client: TdClient,
    private val files: FileRepository,
    private val archive: MessageArchive,
    private val scope: CoroutineScope
) {
    private val recordedFiles = RecordedFiles(context, client, scope)
    private val active = mutableMapOf<Long, MessageSession>()
    private val closing = mutableMapOf<Long, Job>()

    internal fun session(id: Long, title: String, anchor: Long, fromNotification: Boolean) =
        MessageSession(context, client, files, archive, recordedFiles, scope, id, title, anchor, fromNotification)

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
