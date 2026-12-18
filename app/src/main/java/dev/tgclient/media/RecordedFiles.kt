package dev.tgclient.media

import android.content.Context
import android.content.SharedPreferences
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdException
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import org.drinkless.tdlib.TdApi

internal fun Context.recordingDirectory(environment: TdEnvironment) = File(cacheDir, environment.localName("recordings"))

internal fun File.newRecordingFile(prefix: String, extension: String): File =
    File.createTempFile(prefix, extension, apply { mkdirs() })

// Called on the TDLib dispatcher. Uploads and their source files can outlive a chat screen.
internal class RecordedFiles(private val context: Context, private val client: TdClient, private val scope: CoroutineScope) {
    private data class MessageKey(val chatId: Long, val id: Long) {
        override fun toString() = "$chatId/$id"
    }

    private class Storage(
        val directory: File,
        val preferences: SharedPreferences,
        val pending: MutableMap<MessageKey, List<File>>
    )

    private val storage = scope.async(Dispatchers.IO) {
        val directory = context.recordingDirectory(client.environment)
        val preferences = context.getSharedPreferences(client.environment.localName("recorded_files"), Context.MODE_PRIVATE)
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
                    if (registered.none { it == file || it.parentFile == file } && file.lastModified() < cutoff) {
                        file.deleteRecursively()
                    }
                }
            }
        }
    }

    fun newAttachmentFile(name: String): File {
        val directory = File(context.recordingDirectory(client.environment), java.util.UUID.randomUUID().toString())
        check(directory.mkdirs())
        return File(directory, name)
    }

    suspend fun send(request: TdApi.SendMessage, files: List<File>): TdApi.Message =
        submit(listOf(files)) { listOf(client.send(request)) }.single()

    suspend fun sendAlbum(request: TdApi.SendMessageAlbum, files: List<List<File>>): List<TdApi.Message> =
        submit(files) { client.send(request).messages.asList() }

    private suspend fun submit(
        sourceFiles: List<List<File>>, send: suspend () -> List<TdApi.Message>
    ): List<TdApi.Message> = withContext(NonCancellable) {
        submitting++
        try {
            val stored = storage.await()
            val messages = send()
            val editor = stored.preferences.edit()
            messages.forEachIndexed { index, message ->
                val files = sourceFiles[index]
                var key: MessageKey? = MessageKey(message.chatId, message.id).takeIf { message.sendingState != null }
                while (key != null && earlyUpdates.containsKey(key)) key = earlyUpdates[key]
                if (key == null) discard(files) else {
                    stored.pending[key] = files
                    editor.putStringSet(key.toString(), files.map { it.relativeTo(stored.directory).path }.toSet())
                }
            }
            editor.apply()
            messages
        } catch (failure: TdException) {
            discard(sourceFiles.flatten())
            throw failure
        } finally {
            if (--submitting == 0) earlyUpdates.clear()
        }
    }

    fun discard(files: List<File>) {
        scope.launch(Dispatchers.IO) {
            val directory = context.recordingDirectory(client.environment)
            files.forEach { file ->
                file.delete()
                file.parentFile?.takeIf { it.parentFile == directory }?.delete()
            }
        }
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
                putStringSet(replacement.toString(), files.map { it.relativeTo(stored.directory).path }.toSet())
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
