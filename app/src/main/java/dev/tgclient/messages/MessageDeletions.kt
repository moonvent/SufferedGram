package dev.tgclient.messages

import android.database.sqlite.SQLiteException
import android.util.Log
import dev.tgclient.R
import dev.tgclient.td.TdException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/**
 * Deletes messages after a few seconds in which the user can take it back. [forget] takes deleted messages out of the
 * feed, or keeps them there as deleted ones.
 */
internal class MessageDeletions(
    chat: OpenChat,
    private val forget: (LongArray) -> Unit,
    private val unpin: (LongArray) -> Unit
) : OpenChatPart(chat) {

    private val mutableLast = MutableStateFlow<PendingMessageDeletion?>(null)
    val last = mutableLast.asStateFlow()
    private val waiting = LinkedHashMap<PendingMessageDeletion, Job>()
    private val committing = HashSet<PendingMessageDeletion>()
    private val jobs = HashSet<Job>()

    /** Messages that the feed must already show as gone. */
    fun ids(): Set<Long> {
        if (waiting.isEmpty() && committing.isEmpty()) return emptySet()
        return HashSet<Long>().apply {
            for (pending in waiting.keys) addAll(pending.ids)
            for (pending in committing) addAll(pending.ids)
        }
    }

    fun isCommitting(id: Long): Boolean = committing.any { id in it.ids }

    /** Waits for the requests that were sent. */
    suspend fun await() = jobs.toList().joinAll()

    suspend fun options(ids: List<Long>): MessageDeletionOptions? = onSession {
        if (ids.isEmpty() || ids.any { it in deleted }) return@onSession null
        var self = true
        var everyone = true
        for (id in ids) {
            val properties = client.send(TdApi.GetMessageProperties(chatId, id))
            self = self && properties.canBeDeletedOnlyForSelf
            everyone = everyone && properties.canBeDeletedForAllUsers
            if (!self && !everyone) break
        }
        MessageDeletionOptions.forChat(self, everyone, chat.savedMessages)
    }

    fun queue(ids: List<Long>, revoke: Boolean) = scope.launch {
        val targets = ids.filterTo(LinkedHashSet()) { id ->
            id !in deleted && waiting.keys.none { id in it.ids } &&
                committing.none { id in it.ids }
        }
        if (targets.isEmpty()) return@launch
        val pending = PendingMessageDeletion(targets, revoke)
        waiting[pending] = scope.launch {
            delay(4_000)
            commit(pending)
        }
        mutableLast.value = pending
        publish()
    }

    fun undo(pending: PendingMessageDeletion) = scope.launch {
        if (take(pending)) publish()
    }

    fun flush() {
        scope.launch { commitAll() }
    }

    fun commitAll() {
        waiting.keys.toList().forEach(::commit)
    }

    private fun take(pending: PendingMessageDeletion): Boolean {
        val timeout = waiting.remove(pending) ?: return false
        timeout.cancel()
        mutableLast.value = waiting.keys.lastOrNull()
        return true
    }

    private fun commit(pending: PendingMessageDeletion) {
        if (!take(pending)) return
        committing += pending
        // The request can outlive the chat screen. Closing the chat waits for it.
        val job = appScope.launch {
            try {
                val targets = pending.ids.filter { it !in deleted }
                if (targets.isEmpty()) return@launch
                val ids = targets.toLongArray()
                client.send(TdApi.DeleteMessages(chatId, ids, pending.revoke))
                forget(ids)
                if (active) unpin(ids)
                if (ids.any { timeline[it]?.isDeleted == true }) {
                    try {
                        archive.awaitPendingWrites()
                    } catch (failure: SQLiteException) {
                        Log.w("MessageSession", "Could not persist deleted messages", failure)
                    }
                }
            } catch (_: TdException) {
                if (active) report(R.string.message_delete_error)
            } finally {
                committing -= pending
                jobs.remove(coroutineContext[Job])
                publish()
            }
        }
        jobs += job
    }
}
