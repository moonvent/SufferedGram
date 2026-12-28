package dev.tgclient.archive

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.staticCompositionLocalOf
import dev.tgclient.files.FileRepository
import dev.tgclient.messages.sentMediaFile
import dev.tgclient.settings.AccountStoragePreferences
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal val LocalMessageArchive = staticCompositionLocalOf<MessageArchive> { error("Message archive unavailable") }

internal class MessageArchive(
    context: Context,
    private val client: TdClient,
    private val files: FileRepository,
    private val settings: AccountStoragePreferences,
    private val scope: CoroutineScope,
    private val initialDisplay: Deferred<Unit>
) {
    private val slot = client.slot
    private val databaseName = if (client.environment == dev.tgclient.td.TdEnvironment.Demo) {
        java.io.File(slot.demoDirectory(context.filesDir), "archive.db").absolutePath
    } else "${slot.localName("archive")}.db"
    private val database = ArchiveDatabase(context, databaseName, slot)
    val databaseEncryption = database.encryption
    private val marks = SendMarks(database)
    private val dbFile by lazy { context.getDatabasePath(databaseName) }
    private val mediaStore = ArchiveMediaStore(context, database, files, settings, slot)
    private val gallery = PrivateGallery(context, client, database, files, settings, scope, initialDisplay)
    private val preferences by lazy {
        context.getSharedPreferences(slot.localName("message_archive"), Context.MODE_PRIVATE)
    }
    private val recording = MutableStateFlow(true)
    val enabled = recording.asStateFlow()
    private val recordingSettings = Any()
    private var recordingChanged = false

    private sealed interface Work {
        data class Updates(val update: TdApi.Update, val time: Int, val elapsed: Long) : Work
        data class Page(val messages: Array<TdApi.Message>) : Work
        data class ChannelViewport(val content: List<TdApi.MessageContent>) : Work
        data class Completed(val file: TdApi.File) : Work
        data class RecoveredVideoNote(val message: ArchivedMessage, val file: TdApi.File) : Work
        data class PruneChannels(val clear: CompletableDeferred<Unit>? = null) : Work
        data class SetEnabled(val keep: Boolean, val deleteMedia: Boolean) : Work
        data class SeenDeletion(val message: TdApi.Message, val content: TdApi.MessageContent, val editDate: Int) : Work
        data class Chat(val chat: TdApi.Chat) : Work
        data class Mark(val chatId: Long, val id: Long, val flags: Int) : Work
        data class Scheduled(val messages: Array<TdApi.Message>) : Work
        data class Erase(val chatId: Long, val ids: Collection<Long>, val done: CompletableDeferred<Unit>) : Work
        data class Flush(val done: CompletableDeferred<Unit>) : Work
    }

    private val scheduledFetches = mutableSetOf<Long>()
    private val pending = Channel<Work>(Channel.UNLIMITED)
    private val prefetches = Channel<Int>(Channel.UNLIMITED)
    private val videoNotes = Channel<Int>(Channel.UNLIMITED)
    private val recovery = Channel<ArchivedMessage>(Channel.UNLIMITED)
    private val queuedPrefetches = ConcurrentHashMap.newKeySet<Int>()
    private val deletions = MutableSharedFlow<List<ArchivedMessage>>()
    val deletedMessages = deletions.asSharedFlow()
    private val erasures = MutableSharedFlow<Pair<Long, Collection<Long>>>()
    val erasedMessages = erasures.asSharedFlow()
    private val markUpdates = MutableSharedFlow<Pair<Long, Map<Long, Int>>>(extraBufferCapacity = 32)
    val sendMarkUpdates = markUpdates.asSharedFlow()
    private val activityRevision = MutableStateFlow(0L)
    private val mutableStorageRevision = MutableStateFlow(0L)
    val storageRevision = mutableStorageRevision.asStateFlow()

    // Accessed by the writer only.
    private val chatTypes = HashMap<Long, TdApi.ChatType>()
    private val privateChats = HashMap<Long, Long>()
    private val outbox = HashMap<Long, Long>()
    private var readySince: Long? = null
    fun start() {
        val keepOnStartup = scope.async(Dispatchers.IO) {
            preferences.getBoolean("keep_messages", true).also { keep ->
                synchronized(recordingSettings) {
                    if (!recordingChanged) recording.value = keep
                }
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateNewChat -> if (update.chat.hasScheduledMessages) fetchSchedules(update.chat.id)
                    is TdApi.UpdateChatHasScheduledMessages -> if (update.hasScheduledMessages) fetchSchedules(update.chatId)
                }
                when (update) {
                    is TdApi.UpdateNewMessage, is TdApi.UpdateNewChat, is TdApi.UpdateConnectionState,
                    is TdApi.UpdateUserStatus, is TdApi.UpdateChatAction, is TdApi.UpdateChatReadOutbox,
                    is TdApi.UpdateMessageContent, is TdApi.UpdateMessageSendSucceeded,
                    is TdApi.UpdateMessageSendFailed, is TdApi.UpdateDeleteMessages,
                    is TdApi.UpdateMessageEdited, is TdApi.UpdateMessageInteractionInfo ->
                        pending.trySend(Work.Updates(update, now(), SystemClock.elapsedRealtime()))
                    is TdApi.UpdateVideoPublished -> scope.launch {
                        try {
                            val message = client.send(TdApi.GetMessage(update.chatId, update.messageId))
                            if (message.isOutgoing) recordSendMarks(message.chatId, message.id, SCHEDULED_MARK)
                        } catch (_: TdException) {
                            // The published message may already have been deleted.
                        }
                    }
                }
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            files.completed.collect { pending.trySend(Work.Completed(it)) }
        }
        scope.launch(Dispatchers.IO) {
            for (id in videoNotes) if (enabled.value) files.prefetchVideoNote(id)
        }
        scope.launch(Dispatchers.IO) {
            val attempts = LinkedHashMap<Pair<Long, Long>, Long>()
            for (message in recovery) {
                val remoteId = message.content.media?.remoteId ?: continue
                val key = message.chatId to message.id
                val now = SystemClock.elapsedRealtime()
                if (!enabled.value || now - (attempts[key] ?: -30_000L) < 30_000L) continue
                attempts[key] = now
                if (attempts.size > 1024) attempts.remove(attempts.keys.first())
                try {
                    val file = client.send(TdApi.GetRemoteFile(remoteId, TdApi.FileTypeVideoNote()))
                    pending.trySend(Work.RecoveredVideoNote(message, file))
                } catch (_: TdException) {
                    // TDLib can only recover files still available to the account.
                }
            }
        }
        repeat(2) {
            scope.launch(Dispatchers.IO) {
                for (id in prefetches) {
                    try {
                        if (enabled.value) files.prefetchMedia(id)
                    } finally {
                        queuedPrefetches.remove(id)
                    }
                }
            }
        }
        scope.launch {
            settings.channelCache.filterNotNull().collect { pending.trySend(Work.PruneChannels()) }
        }
        scope.launch(Dispatchers.IO) {
            initialDisplay.await()
            database.available()
            writeBatches(keepOnStartup.await())
        }
    }

    fun setEnabled(keep: Boolean, deleteMedia: Boolean = false) {
        synchronized(recordingSettings) {
            recordingChanged = true
            recording.value = keep
            pending.trySend(Work.SetEnabled(keep, deleteMedia))
        }
    }

    fun seen(messages: Array<TdApi.Message>) {
        if (messages.isNotEmpty()) pending.trySend(Work.Page(messages))
    }

    fun prefetchChannelViewport(content: List<TdApi.MessageContent>) {
        if (enabled.value && content.isNotEmpty()) pending.trySend(Work.ChannelViewport(content))
    }

    fun seenDeletion(message: TdApi.Message, content: TdApi.MessageContent, editDate: Int) {
        if (message.sendingState == null) pending.trySend(Work.SeenDeletion(message, content, editDate))
    }

    private fun fetchSchedules(chatId: Long) {
        if (!scheduledFetches.add(chatId)) return
        scope.launch {
            try {
                initialDisplay.await()
                observeScheduled(client.send(TdApi.GetChatScheduledMessages(chatId)).messages)
            } catch (_: TdException) {
                // A later update or opening the chat can retry the scheduled list.
            } finally {
                scheduledFetches.remove(chatId)
            }
        }
    }

    fun recordSendMarks(chatId: Long, id: Long, flags: Int) {
        if (flags != 0) pending.trySend(Work.Mark(chatId, id, flags))
    }

    fun observeScheduled(messages: Array<TdApi.Message>) {
        if (messages.isNotEmpty()) pending.trySend(Work.Scheduled(messages))
    }

    suspend fun sendMarks(chatId: Long, ids: Collection<Long>): Map<Long, Int> =
        readArchive(emptyMap()) { database.sendMarks(chatId, ids) }

    fun observeChat(chat: TdApi.Chat) {
        pending.trySend(Work.Chat(chat))
    }

    suspend fun deleted(
        chatId: Long, first: Long, last: Long, threadId: Long? = null, rootIds: Set<Long> = emptySet()
    ): List<ArchivedMessage> = readArchive(emptyList()) {
        database.messages(chatId, first, last, threadId, rootIds).map { message ->
            if (enabled.value && mediaStore.needsVideoNoteRecovery(message)) recovery.trySend(message)
            mediaStore.resolve(message)
        }
    }

    suspend fun versions(chatId: Long, id: Long): List<ArchivedMessage> =
        readArchive(emptyList()) { database.versions(chatId, id).map(mediaStore::resolve) }

    suspend fun awaitPendingWrites() {
        val done = CompletableDeferred<Unit>()
        pending.trySend(Work.Flush(done)).getOrThrow()
        done.await()
    }

    /** Forgets messages completely, their versions and files too. */
    suspend fun erase(chatId: Long, ids: Collection<Long>) {
        val done = CompletableDeferred<Unit>()
        pending.trySend(Work.Erase(chatId, ids, done)).getOrThrow()
        done.await()
    }

    suspend fun deletedForExport(chatId: Long, start: Long, end: Long, fromDate: Int, fromId: Long) =
        withContext(Dispatchers.IO) {
            database.deletedForExport(chatId, start, end, fromDate, fromId).map(mediaStore::resolve)
        }

    suspend fun olderVersions(chatId: Long, ids: Collection<Long>): Map<Long, List<ArchivedMessage>> =
        withContext(Dispatchers.IO) { database.olderVersions(chatId, ids).mapValues { (_, rows) -> rows.map(mediaStore::resolve) } }

    suspend fun exportMetadata(chatId: Long, ids: Collection<Long>) =
        withContext(Dispatchers.IO) { database.exportMetadata(chatId, ids) }

    fun activity(userId: Long) = activityRevision.map {
        readArchive(emptyList()) { database.activity(userId) }
    }.distinctUntilChanged()

    private suspend fun <T> readArchive(default: T, read: () -> T): T = withContext(Dispatchers.IO) {
        if (database.available()) read() else default
    }

    suspend fun clearChannelMedia() {
        val done = CompletableDeferred<Unit>()
        pending.trySend(Work.PruneChannels(done)).getOrThrow()
        done.await()
    }

    data class StorageSize(val total: Long, val media: Long)

    suspend fun sizeOnDisk(): StorageSize = withContext(Dispatchers.IO) {
        val media = mediaStore.sizeOnDisk()
        StorageSize(dbFile.length() + File(dbFile.path + "-wal").length() + media, media)
    }

    fun close() {
        pending.cancel()
        prefetches.cancel()
        videoNotes.cancel()
        recovery.cancel()
        database.close()
    }

    private suspend fun writeBatches(keepOnStartup: Boolean) {
        var keepRecording = keepOnStartup
        var expiryJob: Job? = null
        var nextExpiry: Long? = null
        for (first in pending) {
            if (first !is Work.Completed && first !is Work.SetEnabled) delay(30)
            val batch = buildList {
                add(first)
                while (size < 512) add(pending.tryReceive().getOrNull() ?: break)
            }
            val media = ArchiveMediaStore.Batch()
            var activityChanged = false
            var storageChanged = false
            var pruned = false
            var nextFromPrune: Long? = null
            var committed = false
            try {
                resolveMediaChats(batch)
                // A read receipt for a chat already known to TDLib can precede its NewChat update.
                val resolved = resolvePrivateChats(batch)
                for (work in batch) {
                    val file = when (work) {
                        is Work.Completed -> work.file
                        is Work.Updates -> (work.update as? TdApi.UpdateMessageSendSucceeded)
                            ?.message?.content?.sentMediaFile()
                        else -> null
                    }
                    val uniqueId = file?.remote?.uniqueId
                    if (!uniqueId.isNullOrBlank()) files.awaitSentMedia(uniqueId)
                }
                val db = database.writableDatabase
                db.beginTransactionNonExclusive()
                try {
                    for (work in batch) when (work) {
                        is Work.Page -> work.messages.forEach { saveSeen(it, keepRecording, media) }
                        is Work.ChannelViewport -> if (keepRecording) {
                            work.content.forEach { mediaStore.prefetch(it, media) }
                        }
                        is Work.SeenDeletion -> if (keepRecording && !disappears(work.message)) {
                            val message = work.message
                            trackArchiveMedia(message.chatId, message.id, work.content, media)
                            val previous = database.current(message.chatId, message.id)
                            if (previous == null || previous.deletedAt == 0) {
                                val snapshot = message.archivedMessage().copy(
                                    content = work.content.archiveContent(), editDate = work.editDate
                                )
                                val latest = if (previous == null) {
                                    database.saveExportMetadata(message.chatId, message.id, message.exportMetadata())
                                    snapshot
                                } else if (snapshot.editDate >= previous.editDate && !previous.content.sameAs(snapshot.content)) {
                                    database.saveVersion(message.chatId, message.id)
                                    snapshot.copy(contentAt = maxOf(snapshot.editDate, previous.contentAt))
                                } else previous.copy(threadId = previous.threadId ?: snapshot.threadId)
                                markDeleted(latest, now(), media)
                            }
                        }
                        is Work.Flush -> Unit
                        is Work.Erase -> work.ids.forEach { mediaStore.erase(work.chatId, it, media) }
                        is Work.Chat -> rememberChat(work.chat)
                        is Work.Mark -> marks.record(work.chatId, work.id, work.flags)
                        is Work.Scheduled -> work.messages.forEach(marks::scheduled)
                        is Work.Completed -> if (keepRecording) mediaStore.completed(work.file, media)
                        is Work.RecoveredVideoNote -> if (keepRecording) mediaStore.recoverVideoNote(work.message, work.file, media)
                        is Work.PruneChannels -> {
                            pruned = true
                            nextFromPrune = mediaStore.pruneChannels(work.clear != null, media)
                        }
                        is Work.SetEnabled -> {
                            keepRecording = work.keep
                            if (work.deleteMedia) mediaStore.clear()
                            preferences.edit().putBoolean("keep_messages", work.keep).apply()
                            storageChanged = true
                        }
                        is Work.Updates -> {
                            marks.update(work.update, work.time)
                            if (applyUpdate(work, keepRecording, resolved, media)) activityChanged = true
                        }
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                committed = true
                media.replaced.forEach(File::delete)
                if (keepRecording) media.videoNotes.forEach { videoNotes.trySend(it) }
                if (keepRecording) for (id in media.downloads) {
                    if (queuedPrefetches.add(id)) prefetches.trySend(id)
                }
                val previousExpiry = nextExpiry
                nextExpiry = if (pruned) nextFromPrune else previousExpiry
                media.nextExpiry?.let { nextExpiry = minOf(nextExpiry ?: it, it) }
                if (previousExpiry != nextExpiry || pruned) {
                    expiryJob?.cancel()
                    expiryJob = nextExpiry?.let { time ->
                        scope.launch {
                            delay((time - System.currentTimeMillis()).coerceAtLeast(1L))
                            pending.trySend(Work.PruneChannels())
                        }
                    }
                }
                for (work in batch) when (work) {
                    is Work.Flush -> work.done.complete(Unit)
                    is Work.Erase -> work.done.complete(Unit)
                    is Work.PruneChannels -> work.clear?.complete(Unit)
                    else -> Unit
                }
                for ((chat, flags) in marks.takeChanges()) markUpdates.emit(chat to flags)
                val removed = media.changed.mapNotNull { (chatId, id) ->
                    database.current(chatId, id)?.takeIf { it.deletedAt > 0 }?.let(mediaStore::resolve)
                }
                if (removed.isNotEmpty()) deletions.emit(removed)
                for (work in batch) if (work is Work.Erase) erasures.emit(work.chatId to work.ids)
            } catch (failure: android.database.sqlite.SQLiteException) {
                if (!committed) {
                    marks.takeChanges()
                    media.copies.forEach(File::delete)
                }
                for (work in batch) when (work) {
                    is Work.Flush -> work.done.completeExceptionally(failure)
                    is Work.Erase -> work.done.completeExceptionally(failure)
                    is Work.PruneChannels -> work.clear?.completeExceptionally(failure)
                    else -> Unit
                }
                if (failure !is ArchiveUnavailable) Log.e("MessageArchive", "Archive transaction failed", failure)
                continue
            }
            if (activityChanged) activityRevision.value++
            if (storageChanged || media.storageChanged) mutableStorageRevision.value++
        }
    }

    private suspend fun resolveMediaChats(batch: List<Work>) {
        val missing = LinkedHashSet<Long>()
        fun requireType(chatId: Long, content: TdApi.MessageContent) {
            if (chatId !in chatTypes && content.retainedFiles().isNotEmpty()) missing.add(chatId)
        }
        for (work in batch) when (work) {
            is Work.Chat -> { chatTypes[work.chat.id] = work.chat.type }
            is Work.Page -> work.messages.forEach { requireType(it.chatId, it.content) }
            is Work.SeenDeletion -> requireType(work.message.chatId, work.content)
            is Work.Updates -> when (val update = work.update) {
                is TdApi.UpdateNewChat -> { chatTypes[update.chat.id] = update.chat.type }
                is TdApi.UpdateNewMessage -> requireType(update.message.chatId, update.message.content)
                is TdApi.UpdateMessageSendSucceeded -> requireType(update.message.chatId, update.message.content)
                is TdApi.UpdateMessageContent -> requireType(update.chatId, update.newContent)
            }
            else -> Unit
        }
        for (id in missing) if (id !in chatTypes) {
            try {
                chatTypes[id] = client.send(TdApi.GetChat(id)).type
            } catch (_: TdException) {
                // The next chat update or history page can supply the type.
            }
        }
    }

    private suspend fun resolvePrivateChats(batch: List<Work>): Map<Long, Long?> {
        var ready = readySince
        val knownChats = HashSet<Long>()
        val resolved = HashMap<Long, Long?>()
        for (work in batch) when (work) {
            is Work.Chat -> knownChats.add(work.chat.id)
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
            else -> Unit
        }
        return resolved
    }

    private fun rememberChat(chat: TdApi.Chat) {
        chatTypes[chat.id] = chat.type
        val private = chat.type as? TdApi.ChatTypePrivate ?: return
        privateChats[chat.id] = private.userId
        outbox[chat.id] = maxOf(outbox[chat.id] ?: 0L, chat.lastReadOutboxMessageId)
    }

    private fun applyUpdate(
        work: Work.Updates,
        keep: Boolean,
        resolved: Map<Long, Long?>,
        media: ArchiveMediaStore.Batch
    ): Boolean {
        var event: Pair<Long, ObservedEvent>? = null
        var actionEnded = false
        fun observe(userId: Long, kind: ActivityKind, time: Int = work.time) {
            if (userId > 0 && time > 0) event = userId to ObservedEvent(time, kind)
        }
        when (val update = work.update) {
            is TdApi.UpdateNewMessage -> {
                saveSeen(update.message, keep, media)
                val user = update.message.senderId as? TdApi.MessageSenderUser
                if (user != null && !update.message.isOutgoing && update.message.schedulingState == null) {
                    observe(user.userId, ActivityKind.Message, update.message.date)
                }
            }
            is TdApi.UpdateMessageSendSucceeded -> {
                if (keep) database.replaceId(update.message.chatId, update.oldMessageId, update.message.id)
                saveSeen(update.message, keep, media)
            }
            is TdApi.UpdateMessageContent -> {
                if (chatTypes[update.chatId] is TdApi.ChatTypePrivate && update.newContent.photoOrVideoFiles().isNotEmpty()) {
                    gallery.observeEdit(update.chatId, update.messageId)
                }
                val previous = if (keep) database.current(update.chatId, update.messageId) else null
                if (previous != null && previous.deletedAt == 0) {
                    trackArchiveMedia(update.chatId, update.messageId, update.newContent, media)
                    val content = update.newContent.archiveContent()
                    if (update.newContent is TdApi.MessagePoll && previous.content.kind == content.kind) {
                        val snapshot = content.withKnownPollCounts(previous.content)
                        if (!previous.content.sameAs(snapshot)) database.save(previous.copy(content = snapshot))
                    } else if (!previous.content.sameAs(content)) {
                        database.saveVersion(update.chatId, update.messageId)
                        database.save(previous.copy(contentAt = work.time, content = content))
                    } else if (content.media?.sourcePath != null) {
                        database.save(previous.copy(content = content))
                    }
                }
            }
            is TdApi.UpdateMessageInteractionInfo -> if (keep) {
                database.setArchiveReactions(update.chatId, update.messageId, update.interactionInfo?.reactions.archiveReactions())
            }
            is TdApi.UpdateMessageEdited -> if (keep) database.setEditDate(update.chatId, update.messageId, update.editDate)
            is TdApi.UpdateDeleteMessages -> if (
                keep && shouldArchiveDeletion(update.isPermanent, update.fromCache)
            ) for (id in update.messageIds) {
                val old = database.current(update.chatId, id) ?: continue
                if (old.deletedAt == 0) markDeleted(old, work.time, media)
            }
            is TdApi.UpdateNewChat -> rememberChat(update.chat)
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
                else if (user != null && update.action is TdApi.ChatActionCancel) {
                    actionEnded = database.endAction(user.userId, work.time)
                }
            }
        }
        return event?.let { (user, value) -> database.addActivity(user, value) } ?: actionEnded
    }

    /**
     * Telegram's API terms (1.4) forbid keeping self-destructing content from disappearing, so such
     * messages never enter the archive: view-once media, auto-delete timers and secret chats.
     */
    private fun disappears(message: TdApi.Message): Boolean =
        message.disappears(chatTypes[message.chatId] is TdApi.ChatTypeSecret)

    private fun saveSeen(message: TdApi.Message, keep: Boolean, batch: ArchiveMediaStore.Batch) {
        if (message.schedulingState != null || message.sendingState is TdApi.MessageSendingStateFailed) return
        if (disappears(message)) return
        if (message.sendingState == null) {
            if (chatTypes[message.chatId] is TdApi.ChatTypePrivate && message.canBeSaved) gallery.observe(message.content)
            if (keep) trackArchiveMedia(message.chatId, message.id, message.content, batch)
        }
        if (!keep) return
        val old = database.current(message.chatId, message.id)
        if (old != null && (old.deletedAt > 0 || old.editDate > message.editDate)) return
        val snapshot = message.archivedMessage()
        database.saveExportMetadata(message.chatId, message.id, message.exportMetadata())
        if (old == null) {
            database.save(snapshot)
        } else if (old.content.kind == TdApi.MessagePoll.CONSTRUCTOR && message.content is TdApi.MessagePoll &&
            snapshot.editDate == old.editDate
        ) {
            val content = snapshot.content.withKnownPollCounts(old.content)
            if (!old.content.sameAs(content) || snapshot.threadId != old.threadId) {
                database.save(old.copy(content = content, threadId = snapshot.threadId))
            }
        } else if (old.content.sameAs(snapshot.content)) {
            val media = snapshot.content.media
            val previousMedia = old.content.media
            if (snapshot.editDate > old.editDate || snapshot.threadId != old.threadId ||
                (media?.sourcePath != null && media.sourcePath != previousMedia?.sourcePath) ||
                (media?.waveform != null && previousMedia?.waveform == null)
            ) database.save(snapshot.copy(contentAt = old.contentAt))
        } else if (snapshot.editDate > old.editDate) {
            database.saveVersion(old.chatId, old.id)
            database.save(snapshot)
        }
    }

    private fun markDeleted(old: ArchivedMessage, deletedAt: Int, batch: ArchiveMediaStore.Batch) {
        database.save(old.copy(deletedAt = deletedAt))
        batch.changed += old.chatId to old.id
    }

    private fun trackArchiveMedia(chatId: Long, id: Long, content: TdApi.MessageContent, batch: ArchiveMediaStore.Batch) {
        val type = chatTypes[chatId]
        if (type is TdApi.ChatTypePrivate || type is TdApi.ChatTypeBasicGroup ||
            type is TdApi.ChatTypeSupergroup
        ) mediaStore.track(chatId, id, content, type is TdApi.ChatTypeSupergroup && type.isChannel, batch)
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
