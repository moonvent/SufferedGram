package dev.tgclient.media

import android.content.Context
import android.content.SharedPreferences
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

private fun Context.recordingDirectory() = File(cacheDir, "recordings")

internal fun Context.newRecordingFile(prefix: String, extension: String): File =
    File.createTempFile(prefix, extension, recordingDirectory().apply { mkdirs() })

// Called on the TDLib dispatcher. Uploads and their source files can outlive a chat screen.
internal class RecordedFiles(context: Context, private val client: TdClient, private val scope: CoroutineScope) {
    private data class MessageKey(val chatId: Long, val id: Long) {
        override fun toString() = "$chatId/$id"
    }

    private class Storage(
        val directory: File,
        val preferences: SharedPreferences,
        val pending: MutableMap<MessageKey, List<File>>
    )

    private val storage = scope.async(Dispatchers.IO) {
        val directory = context.recordingDirectory()
        val preferences = context.getSharedPreferences("recorded_files", Context.MODE_PRIVATE)
        val pending = preferences.all.mapNotNull { (key, value) ->
            val chatId = key.substringBefore('/').toLongOrNull() ?: return@mapNotNull null
            val id = key.substringAfter('/').toLongOrNull() ?: return@mapNotNull null
            val names = (value as? Set<*>)?.filterIsInstance<String>() ?: return@mapNotNull null
            MessageKey(chatId, id) to names.map { File(directory, it) }
        }.toMap().toMutableMap()
        Storage(directory, preferences, pending)
    }
    private val changes = Channel<Pair<MessageKey, MessageKey?>>(Channel.UNLIMITED)
    private var submitting = 0

    // A send can finish before the SendMessage response resumes its coroutine.
    private val earlyUpdates = mutableMapOf<MessageKey, MessageKey?>()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateMessageSendSucceeded -> enqueue(MessageKey(update.message.chatId, update.oldMessageId), null)
                    is TdApi.UpdateMessageSendFailed -> {
                        val current = MessageKey(update.message.chatId, update.message.id)
                        val old = current.copy(id = update.oldMessageId)
                        if (current != old) enqueue(old, current)
                    }
                    is TdApi.UpdateDeleteMessages -> if (update.isPermanent) {
                        update.messageIds.forEach { enqueue(MessageKey(update.chatId, it), null) }
                    }
                    is TdApi.UpdateAuthorizationState -> if (update.authorizationState is TdApi.AuthorizationStateReady) {
                        scope.launch { reconcile() }
                    }
                }
            }
        }
        scope.launch {
            val stored = storage.await()
            for ((old, replacement) in changes) update(stored, old, replacement)
        }
        scope.launch {
            val stored = storage.await()
            val registered = stored.pending.values.flatten().toSet()
            val cache = stored.directory
            withContext(Dispatchers.IO) {
                val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                cache.listFiles()?.forEach { file ->
                    if (file !in registered && file.lastModified() < cutoff) file.delete()
                }
            }
        }
    }

    suspend fun send(request: TdApi.SendMessage, files: List<File>): TdApi.Message {
        val stored = storage.await()
        submitting++
        try {
            val message = client.send(request)
            var key: MessageKey? = MessageKey(message.chatId, message.id).takeIf { message.sendingState != null }
            while (key != null && earlyUpdates.containsKey(key)) key = earlyUpdates[key]
            if (key == null) discard(files) else {
                stored.pending[key] = files
                stored.preferences.edit().putStringSet(key.toString(), files.map(File::getName).toSet()).apply()
            }
            return message
        } catch (failure: TdException) {
            discard(files)
            throw failure
        } finally {
            if (--submitting == 0) earlyUpdates.clear()
        }
    }

    fun discard(files: List<File>) {
        scope.launch(Dispatchers.IO) { files.forEach(File::delete) }
    }

    private fun enqueue(old: MessageKey, replacement: MessageKey?) {
        changes.trySend(old to replacement).getOrThrow()
    }

    private fun update(stored: Storage, old: MessageKey, replacement: MessageKey?) {
        val files = stored.pending.remove(old)
        if (files == null) {
            if (submitting > 0) earlyUpdates[old] = replacement
            return
        }
        stored.preferences.edit().remove(old.toString()).apply {
            if (replacement != null) {
                stored.pending[replacement] = files
                putStringSet(replacement.toString(), files.map(File::getName).toSet())
            }
        }.apply()
        if (replacement == null) discard(files)
    }

    private suspend fun reconcile() {
        val stored = storage.await()
        for (key in stored.pending.keys.toList()) {
            try {
                if (client.send(TdApi.GetMessage(key.chatId, key.id)).sendingState == null) update(stored, key, null)
            } catch (failure: TdException) {
                if (failure.code == 404 || failure.code == 400 && failure.message == "Message not found") update(stored, key, null)
            }
        }
    }
}
