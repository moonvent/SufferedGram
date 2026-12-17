package dev.tgclient.archive

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.tgclient.TgApplication
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal fun Context.messageArchive(): MessageArchive = (applicationContext as TgApplication).graph.archive

internal class MessageArchive(
    context: Context,
    private val client: TdClient,
    private val files: FileRepository,
    private val scope: CoroutineScope
) {
    private val database = ArchiveDatabase(context)
    private val dbFile = context.getDatabasePath("archive.db")
    private val directory = File(context.filesDir, "archive")
    private val preferences = context.getSharedPreferences("message_archive", Context.MODE_PRIVATE)
    private val recording = MutableStateFlow(preferences.getBoolean("keep_messages", true))
    val enabled = recording.asStateFlow()

    private sealed interface Work {
        data class Updates(val update: TdApi.Update, val time: Int, val elapsed: Long, val keep: Boolean) : Work
        data class Page(val messages: Array<TdApi.Message>) : Work
        data class SeenDeletion(val message: TdApi.Message, val content: TdApi.MessageContent, val editDate: Int) : Work
        data class PrivateChat(val chatId: Long, val userId: Long, val outbox: Long) : Work
    }

    private val pending = Channel<Work>(Channel.UNLIMITED)
    private val deletions = MutableSharedFlow<List<ArchivedMessage>>()
    val deletedMessages = deletions.asSharedFlow()
    private val activityRevision = MutableStateFlow(0L)

    // Accessed by the writer only.
    private val privateChats = HashMap<Long, Long>()
    private val outbox = HashMap<Long, Long>()
    private var readySince: Long? = null
    fun start() {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                val keep = enabled.value
                when (update) {
                    is TdApi.UpdateNewMessage, is TdApi.UpdateNewChat, is TdApi.UpdateConnectionState,
                    is TdApi.UpdateUserStatus, is TdApi.UpdateChatAction, is TdApi.UpdateChatReadOutbox ->
                        pending.trySend(Work.Updates(update, now(), SystemClock.elapsedRealtime(), keep))
                    is TdApi.UpdateMessageContent, is TdApi.UpdateMessageEdited, is TdApi.UpdateMessageSendSucceeded,
                    is TdApi.UpdateDeleteMessages, is TdApi.UpdateFile -> if (keep && (
                        update !is TdApi.UpdateDeleteMessages || shouldArchiveDeletion(update.isPermanent, update.fromCache)
                    ) && (update !is TdApi.UpdateFile || update.file.local?.isDownloadingCompleted == true)) {
                        pending.trySend(Work.Updates(update, now(), SystemClock.elapsedRealtime(), true))
                    }
                }
            }
        }
        scope.launch(Dispatchers.IO) { writeBatches() }
    }

    fun setEnabled(keep: Boolean) {
        recording.value = keep
        preferences.edit().putBoolean("keep_messages", keep).apply()
    }

    fun seen(messages: Array<TdApi.Message>) {
        if (enabled.value && messages.isNotEmpty()) pending.trySend(Work.Page(messages))
    }

    fun seenDeletion(message: TdApi.Message, content: TdApi.MessageContent, editDate: Int) {
        if (enabled.value && message.sendingState == null) pending.trySend(Work.SeenDeletion(message, content, editDate))
    }

    fun privateChat(chat: TdApi.Chat) {
        val private = chat.type as? TdApi.ChatTypePrivate ?: return
        pending.trySend(Work.PrivateChat(chat.id, private.userId, chat.lastReadOutboxMessageId))
    }

    suspend fun deleted(chatId: Long, first: Long, last: Long): List<ArchivedMessage> =
        withContext(Dispatchers.IO) { database.messages(chatId, first, last) }

    suspend fun versions(chatId: Long, id: Long): List<ArchivedMessage> =
        withContext(Dispatchers.IO) { database.versions(chatId, id) }

    fun activity(userId: Long) = activityRevision.map {
        withContext(Dispatchers.IO) { database.activity(userId) }
    }.distinctUntilChanged()

    suspend fun sizeOnDisk(): Long = withContext(Dispatchers.IO) {
        dbFile.length() + File(dbFile.path + "-wal").length() +
            (directory.listFiles()?.sumOf { it.length() } ?: 0L)
    }

    private suspend fun writeBatches() {
        for (first in pending) {
            delay(300)
            val batch = buildList {
                add(first)
                while (size < 512) add(pending.tryReceive().getOrNull() ?: break)
            }
            val removed = ArrayList<ArchivedMessage>()
            val copies = ArrayList<File>()
            var activityChanged = false
            try {
                // A read receipt for a chat already known to TDLib can precede its NewChat update.
                val resolved = resolvePrivateChats(batch)
                val db = database.writableDatabase
                db.beginTransactionNonExclusive()
                try {
                    for (work in batch) when (work) {
                        is Work.Page -> work.messages.forEach(::saveSeen)
                        is Work.SeenDeletion -> {
                            val message = work.message
                            val old = database.current(message.chatId, message.id)
                            if (old == null) {
                                val snapshot = message.archivedMessage().copy(
                                    content = work.content.archiveContent(), editDate = work.editDate
                                )
                                removed += markDeleted(snapshot, now(), copies)
                            }
                        }
                        is Work.PrivateChat -> rememberChat(work)
                        is Work.Updates ->
                            if (applyUpdate(work, resolved, removed, copies)) activityChanged = true
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            } catch (failure: android.database.sqlite.SQLiteException) {
                copies.forEach(File::delete)
                Log.e("MessageArchive", "Archive transaction failed", failure)
                continue
            }
            if (activityChanged) activityRevision.value++
            if (removed.isNotEmpty()) deletions.emit(removed)
        }
    }

    private suspend fun resolvePrivateChats(batch: List<Work>): Map<Long, Long?> {
        var ready = readySince
        val knownChats = HashSet<Long>()
        val resolved = HashMap<Long, Long?>()
        for (work in batch) when (work) {
            is Work.PrivateChat -> knownChats.add(work.chatId)
            is Work.Updates -> when (val update = work.update) {
                is TdApi.UpdateConnectionState ->
                    ready = if (update.state is TdApi.ConnectionStateReady) ready ?: work.elapsed else null
                is TdApi.UpdateNewChat -> knownChats.add(update.chat.id)
                is TdApi.UpdateChatReadOutbox -> if (ready?.let { work.elapsed - it > 10_000 } == true &&
                    update.chatId !in knownChats && update.chatId !in privateChats && update.chatId !in resolved &&
                    update.chatId > 0
                ) {
                    resolved[update.chatId] = try {
                        (client.send(TdApi.GetChat(update.chatId)).type as? TdApi.ChatTypePrivate)?.userId
                    } catch (_: TdException) {
                        null
                    }
                }
            }
            is Work.Page, is Work.SeenDeletion -> Unit
        }
        return resolved
    }

    private fun rememberChat(chat: Work.PrivateChat) {
        privateChats[chat.chatId] = chat.userId
        outbox[chat.chatId] = maxOf(outbox[chat.chatId] ?: 0L, chat.outbox)
    }

    private fun applyUpdate(
        work: Work.Updates,
        resolved: Map<Long, Long?>,
        removed: MutableList<ArchivedMessage>,
        copies: MutableList<File>
    ): Boolean {
        var event: Pair<Long, ObservedEvent>? = null
        fun observe(userId: Long, kind: ActivityKind, time: Int = work.time) {
            if (userId > 0 && time > 0) event = userId to ObservedEvent(time, kind)
        }
        when (val update = work.update) {
            is TdApi.UpdateNewMessage -> {
                if (work.keep) saveSeen(update.message)
                val user = update.message.senderId as? TdApi.MessageSenderUser
                if (user != null && !update.message.isOutgoing && update.message.schedulingState == null) {
                    observe(user.userId, ActivityKind.Message, update.message.date)
                }
            }
            is TdApi.UpdateMessageSendSucceeded -> {
                database.replaceId(update.message.chatId, update.oldMessageId, update.message.id)
                saveSeen(update.message)
            }
            is TdApi.UpdateMessageContent -> {
                val previous = database.current(update.chatId, update.messageId)
                if (previous != null && previous.deletedAt == 0) {
                    val content = update.newContent.archiveContent()
                    if (!previous.content.sameAs(content)) {
                        database.saveVersion(update.chatId, update.messageId)
                        database.save(previous.copy(contentAt = work.time, content = content))
                    } else if (content.media?.sourcePath != null) {
                        database.save(previous.copy(content = content))
                    }
                }
            }
            is TdApi.UpdateMessageEdited -> database.setEditDate(update.chatId, update.messageId, update.editDate)
            is TdApi.UpdateDeleteMessages -> for (id in update.messageIds) {
                val old = database.current(update.chatId, id) ?: continue
                if (old.deletedAt == 0) {
                    removed += markDeleted(old, work.time, copies)
                }
            }
            is TdApi.UpdateFile -> {
                val file = update.file
                val remote = file.remote?.id.orEmpty()
                if (remote.isNotBlank() && file.local.path.isNotBlank()) database.rememberDownload(remote, file.local.path)
            }
            is TdApi.UpdateNewChat -> {
                val chat = update.chat
                (chat.type as? TdApi.ChatTypePrivate)?.let {
                    rememberChat(Work.PrivateChat(chat.id, it.userId, chat.lastReadOutboxMessageId))
                }
            }
            is TdApi.UpdateConnectionState -> {
                readySince = if (update.state is TdApi.ConnectionStateReady) readySince ?: work.elapsed else null
            }
            is TdApi.UpdateChatReadOutbox -> {
                val user = privateChats[update.chatId] ?: resolved[update.chatId]
                if (user != null) {
                    privateChats[update.chatId] = user
                    val previous = outbox[update.chatId] ?: 0L
                    if (update.lastReadOutboxMessageId > previous) {
                        outbox[update.chatId] = update.lastReadOutboxMessageId
                        if (readySince?.let { work.elapsed - it > 10_000 } == true) observe(user, ActivityKind.Read)
                    }
                }
            }
            is TdApi.UpdateUserStatus -> when (val status = update.status) {
                is TdApi.UserStatusOnline -> observe(update.userId, ActivityKind.Online)
                is TdApi.UserStatusOffline -> observe(update.userId, ActivityKind.Offline, status.wasOnline)
            }
            is TdApi.UpdateChatAction -> {
                val user = update.senderId as? TdApi.MessageSenderUser
                val kind = update.action.observedKind()
                if (user != null && kind != null) observe(user.userId, kind)
            }
        }
        return event?.let { (user, value) -> database.addActivity(user, value) } ?: false
    }

    private fun saveSeen(message: TdApi.Message) {
        if (message.schedulingState != null || message.sendingState is TdApi.MessageSendingStateFailed) return
        val old = database.current(message.chatId, message.id)
        if (old != null && (old.deletedAt > 0 || old.editDate > message.editDate)) return
        val snapshot = message.archivedMessage()
        if (old == null) {
            database.save(snapshot)
        } else if (old.content.sameAs(snapshot.content)) {
            if (snapshot.editDate > old.editDate ||
                (snapshot.content.media?.sourcePath != null && snapshot.content.media.sourcePath != old.content.media?.sourcePath)
            ) database.save(snapshot.copy(contentAt = old.contentAt))
        } else if (snapshot.editDate > old.editDate) {
            database.saveVersion(old.chatId, old.id)
            database.save(snapshot)
        }
    }

    private fun markDeleted(old: ArchivedMessage, deletedAt: Int, copies: MutableList<File>): ArchivedMessage {
        val retained = HashMap<String, String>()
        val deleted = old.copy(content = preserveMedia(old.content, copies, retained), deletedAt = deletedAt)
        database.save(deleted)
        for ((sequence, version) in database.versionMedia(old.chatId, old.id)) {
            val preserved = preserveMedia(version, copies, retained)
            if (preserved !== version) database.updateVersionMedia(sequence, preserved)
        }
        return deleted
    }

    private fun preserveMedia(
        content: ArchiveContent, copies: MutableList<File>, retained: MutableMap<String, String>
    ): ArchiveContent {
        val media = content.media ?: return content
        val note = content.kind == TdApi.MessageVoiceNote.CONSTRUCTOR || content.kind == TdApi.MessageVideoNote.CONSTRUCTOR
        val tracked = if (media.remoteId.isBlank()) files.localPath(media.fileId).value else database.downloadedPath(media.remoteId)
        val paths = sequence {
            yield(tracked)
            yield(media.sourcePath)
            for (file in media.alternates) {
                yield(database.downloadedPath(file.remoteId))
                yield(file.sourcePath)
            }
        }
        val source = paths.filterNotNull().map(::File).firstOrNull {
            it.isFile && (note || it.length() <= 50L * 1024 * 1024)
        } ?: return content
        retained[source.path]?.let { return content.copy(media = media.copy(localPath = it)) }
        val extension = source.extension.takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) }
        val name = UUID.randomUUID().toString() + (extension?.let { ".$it" } ?: "")
        val destination = File(directory, name)
        return try {
            directory.mkdirs()
            Files.copy(source.toPath(), destination.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
            copies += destination
            retained[source.path] = destination.absolutePath
            content.copy(media = media.copy(localPath = destination.absolutePath))
        } catch (_: IOException) {
            destination.delete()
            content
        }
    }

    private fun now(): Int = Instant.now().epochSecond.toInt()
}

private fun TdApi.ChatAction.observedKind(): ActivityKind? = when (this) {
    is TdApi.ChatActionTyping -> ActivityKind.Typing
    is TdApi.ChatActionRecordingVoiceNote -> ActivityKind.RecordingVoice
    is TdApi.ChatActionRecordingVideo, is TdApi.ChatActionRecordingVideoNote -> ActivityKind.RecordingVideo
    is TdApi.ChatActionUploadingVoiceNote -> ActivityKind.SendingVoice
    is TdApi.ChatActionUploadingVideo, is TdApi.ChatActionUploadingVideoNote -> ActivityKind.SendingVideo
    is TdApi.ChatActionUploadingPhoto -> ActivityKind.SendingPhoto
    is TdApi.ChatActionUploadingDocument -> ActivityKind.SendingFile
    is TdApi.ChatActionChoosingSticker -> ActivityKind.ChoosingSticker
    is TdApi.ChatActionChoosingLocation -> ActivityKind.ChoosingLocation
    is TdApi.ChatActionChoosingContact -> ActivityKind.ChoosingContact
    is TdApi.ChatActionStartPlayingGame -> ActivityKind.PlayingGame
    is TdApi.ChatActionWatchingAnimations -> ActivityKind.WatchingAnimations
    else -> null
}
