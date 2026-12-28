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
 * feed, or keeps them there as deleted ones. Deleting such a kept message again erases it for good, and [discard] takes
 * it out of the feed.
 */
internal class MessageDeletions(
    chat: OpenChat,
    private val forget: (LongArray) -> Unit,
    private val discard: (Collection<Long>) -> Unit,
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

    /** Kept messages that the feed must not show any more. */
    fun erasedIds(): Set<Long> =
        if (waiting.isEmpty() && committing.isEmpty()) emptySet()
        else (waiting.keys + committing).flatMapTo(HashSet()) { it.erased }

    /** Deleted, or about to be: the user sees it as deleted already. */
    private fun isDeleted(id: Long) =
        timeline[id]?.isDeleted == true || waiting.keys.any { id in it.ids } || isCommitting(id)

    fun isCommitting(id: Long): Boolean = committing.any { id in it.ids }

    /** Waits for the requests that were sent. */
    suspend fun await() = jobs.toList().joinAll()

    suspend fun options(ids: List<Long>): MessageDeletionOptions? = onSession {
        val remaining = ids.filterNot(::isDeleted)
        if (ids.isEmpty() || remaining.any { it in deleted }) return@onSession null
        if (remaining.isEmpty()) return@onSession MessageDeletionOptions.Erase
        var self = true
        var everyone = true
        for (id in remaining) {
            val properties = client.send(TdApi.GetMessageProperties(chatId, id))
            self = self && properties.canBeDeletedOnlyForSelf
            everyone = everyone && properties.canBeDeletedForAllUsers
            if (!self && !everyone) break
        }
        MessageDeletionOptions.forChat(self, everyone, chat.savedMessages)
    }

    fun queue(ids: List<Long>, revoke: Boolean) = scope.launch {
        val gone = erasedIds()
        val (again, first) = ids.filter { it !in gone }.partition(::isDeleted)
        val targets = first.filterTo(LinkedHashSet()) { it !in deleted }
        if (targets.isEmpty() && again.isEmpty()) return@launch
        // Their first deletion can still be waiting for an undo.
        waiting.keys.filter { earlier -> again.any { it in earlier.ids } }.forEach(::commit)
        val pending = PendingMessageDeletion(targets, revoke, again.toSet())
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
        val earlier = jobs.toList()
        val job = appScope.launch {
            try {
                delete(pending)
                if (pending.erased.isNotEmpty()) {
                    earlier.joinAll()
                    erase(pending.erased)
                }
            } finally {
                committing -= pending
                jobs.remove(coroutineContext[Job])
                publish()
            }
        }
        jobs += job
    }

    private suspend fun delete(pending: PendingMessageDeletion) {
        val ids = pending.ids.filter { it !in deleted }.toLongArray()
        if (ids.isEmpty()) return
        try {
            client.send(TdApi.DeleteMessages(chatId, ids, pending.revoke))
        } catch (_: TdException) {
            if (active) report(R.string.message_delete_error)
            return
        }
        forget(ids)
        if (active) unpin(ids)
        if (ids.any { timeline[it]?.isDeleted == true }) {
            try {
                archive.awaitPendingWrites()
            } catch (failure: SQLiteException) {
                Log.w("MessageSession", "Could not persist deleted messages", failure)
            }
        }
    }

    private suspend fun erase(ids: Set<Long>) {
        // Without those whose first deletion failed: they are still in the chat.
        val kept = ids.filter { it in deleted }
        if (kept.isEmpty()) return
        try {
            archive.erase(chatId, kept)
            discard(kept)
        } catch (failure: SQLiteException) {
            Log.w("MessageSession", "Could not erase deleted messages", failure)
            if (active) report(R.string.message_delete_error)
        }
    }
}
