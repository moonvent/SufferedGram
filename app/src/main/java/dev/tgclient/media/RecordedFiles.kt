package dev.tgclient.media

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import dev.tgclient.files.SentOriginals
import dev.tgclient.files.downloadedPath
import dev.tgclient.messages.sentMediaFile
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdClient
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import org.drinkless.tdlib.TdApi

internal fun Context.recordingDirectory(slot: AccountSlot) = File(cacheDir, slot.localName("recordings"))

internal const val UNSENT_RECORDINGS = "unsent_recordings"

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

    private data class Change(
        val replacement: MessageKey?,
        val sent: TdApi.File? = null,
        val finished: CompletableDeferred<Unit>? = null
    )

    val unsent = UnsentRecordings(client.slot.mediaDirectory(context.filesDir, UNSENT_RECORDINGS))
    private val originals = SentOriginals(context, client.slot)
    private val finalizations = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val mediaRoot by lazy { client.slot.mediaDirectory(context.filesDir, "td_files") }

    private val storage = scope.async(Dispatchers.IO) {
        val directory = context.recordingDirectory(client.slot)
        val preferences = context.getSharedPreferences(client.slot.localName("recorded_files"), Context.MODE_PRIVATE)
        val pending = preferences.all.mapNotNull { (key, value) ->
            val chatId = key.substringBefore('/').toLongOrNull() ?: return@mapNotNull null
            val id = key.substringAfter('/').toLongOrNull() ?: return@mapNotNull null
            val names = (value as? Set<*>)?.filterIsInstance<String>() ?: return@mapNotNull null
            MessageKey(chatId, id) to names.map { File(directory, it).normalize() }
        }.toMap().toMutableMap()
        val attachmentTokens = pending.values.flatten().mapNotNull { attachmentToken(directory, it) }.toSet()
        originals.prunePending(attachmentTokens)
        Storage(directory, preferences, pending)
    }
    private val changes = Channel<Pair<MessageKey, Change>>(Channel.UNLIMITED)
    private var submitting = 0

    // A send can finish before the SendMessage response resumes its coroutine.
    private val earlyUpdates = mutableMapOf<MessageKey, Change>()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateMessageSendSucceeded -> {
                        val sent = update.message.content.sentMediaFile()
                        val id = sent?.remote?.uniqueId.orEmpty()
                        val finished = id.takeIf(String::isNotBlank)?.let {
                            CompletableDeferred<Unit>(scope.coroutineContext[Job]).also { done ->
                                finalizations[it] = done
                            }
                        }
                        enqueue(MessageKey(update.message.chatId, update.oldMessageId), Change(null, sent, finished))
                    }
                    is TdApi.UpdateMessageSendFailed -> {
                        val current = MessageKey(update.message.chatId, update.message.id)
                        val old = current.copy(id = update.oldMessageId)
                        if (current != old) enqueue(old, Change(current))
                    }
                    is TdApi.UpdateDeleteMessages -> if (update.isPermanent) {
                        update.messageIds.forEach { enqueue(MessageKey(update.chatId, it), Change(null)) }
                    }
                    is TdApi.UpdateAuthorizationState -> if (update.authorizationState is TdApi.AuthorizationStateReady) {
                        scope.launch { reconcile() }
                    }
                }
            }
        }
        scope.launch { unsent.load() }
        scope.launch {
            val stored = storage.await()
            for ((old, change) in changes) update(stored, old, change)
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

    suspend fun rememberOriginal(file: File, uri: Uri, copiedSize: Long?) {
        val stored = storage.await()
        attachmentToken(stored.directory, file)?.let { originals.stage(it, uri, copiedSize) }
    }

    suspend fun awaitFinalization(uniqueId: String) {
        finalizations[uniqueId]?.await()
    }

    private suspend fun cacheRecording(source: File, video: Boolean): File = withContext(Dispatchers.IO) {
        if (client.environment == TdEnvironment.Demo) return@withContext source
        // Match the directories used by TDLib's FileLoaderUtils and storage scanner.
        val directory = File(mediaRoot, if (video) "video_notes" else "voice")
        Files.createDirectories(directory.toPath())
        val destination = File(directory, "${java.util.UUID.randomUUID()}.${source.extension}")
        Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        destination
    }

    fun newAttachmentFile(name: String): File {
        val directory = File(context.recordingDirectory(client.slot), java.util.UUID.randomUUID().toString())
        check(directory.mkdirs())
        return File(directory, name)
    }

    /** After a [TdException] the files are where they were, and still the caller's. */
    suspend fun send(request: TdApi.SendMessage, files: List<File>): TdApi.Message = withContext(NonCancellable) {
        val content = request.inputMessageContent
        val recording = when (content) {
            is TdApi.InputMessageVoiceNote -> content.voiceNote.voiceNote as? TdApi.InputFileLocal
            is TdApi.InputMessageVideoNote -> content.videoNote.videoNote as? TdApi.InputFileLocal
            else -> null
        }
        val sources = if (recording != null && files.firstOrNull()?.path == recording.path) {
            val source = files.first()
            val cached = try {
                cacheRecording(source, content is TdApi.InputMessageVideoNote)
            } catch (_: IOException) {
                source
            }
            recording.path = cached.path
            listOf(cached) + files.drop(1)
        } else files
        try {
            submit(listOf(sources)) { listOf(client.send(request)) }.single()
        } catch (failure: TdException) {
            if (sources != files) withContext(Dispatchers.IO) {
                try {
                    Files.move(sources.first().toPath(), files.first().toPath(), StandardCopyOption.REPLACE_EXISTING)
                } catch (moving: IOException) {
                    Log.w("RecordedFiles", "Could not move a recording back", moving)
                }
            }
            throw failure
        }
    }

    /** After a [TdException] the files are still the caller's. */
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
                var final = Change(null, message.content.sentMediaFile().takeIf { key == null })
                while (key != null) {
                    final = earlyUpdates.remove(key) ?: break
                    key = final.replacement
                }
                if (key == null) finish(stored, files, final) else {
                    stored.pending[key] = files
                    editor.putStringSet(key.toString(), files.map { it.relativeTo(stored.directory).path }.toSet())
                }
            }
            editor.apply()
            messages
        } finally {
            if (--submitting == 0) {
                earlyUpdates.values.forEach(::complete)
                earlyUpdates.clear()
            }
        }
    }

    fun discard(files: List<File>) {
        if (files.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            deleteCopies(context.recordingDirectory(client.slot), files)
        }
    }

    private fun deleteCopies(directory: File, files: List<File>) {
        files.forEach { file ->
            attachmentToken(directory, file)?.let { originals.finish(it, null) }
            file.delete()
            file.parentFile?.takeIf { it.parentFile == directory }?.delete()
        }
    }

    private fun attachmentToken(directory: File, file: File): String? =
        file.parentFile?.takeIf { it.parentFile == directory }?.name

    private fun enqueue(old: MessageKey, change: Change) {
        changes.trySend(old to change).getOrThrow()
    }

    private suspend fun update(stored: Storage, old: MessageKey, change: Change) {
        val files = stored.pending.remove(old)
        if (files == null) {
            if (submitting > 0) earlyUpdates.put(old, change)?.let(::complete) else complete(change)
            return
        }
        val replacement = change.replacement
        if (replacement == null) finish(stored, files, change)
        stored.preferences.edit().remove(old.toString()).apply {
            if (replacement != null) {
                stored.pending[replacement] = files
                putStringSet(replacement.toString(), files.map { it.relativeTo(stored.directory).path }.toSet())
            }
        }.apply()
    }

    private suspend fun finish(stored: Storage, files: List<File>, change: Change) {
        try {
            withContext(Dispatchers.IO) {
                val uniqueId = change.sent?.remote?.uniqueId
                val local = change.sent?.downloadedPath()
                val remaining = files.filter { file ->
                    attachmentToken(stored.directory, file)?.let { originals.finish(it, uniqueId) }
                    val recording = file.parentFile?.parentFile == mediaRoot
                    val keep = recording && change.sent != null && !hasOtherLocalCopy(file, local)
                    !keep
                }
                deleteCopies(stored.directory, remaining)
            }
        } finally {
            complete(change)
        }
    }

    private fun hasOtherLocalCopy(file: File, path: String?): Boolean {
        if (path == null || path == file.path) return false
        val local = File(path)
        // TDLib resolves symlinks before returning the registered path.
        return try {
            local.isFile && local.canonicalFile != file.canonicalFile
        } catch (_: IOException) {
            false
        }
    }

    private fun complete(change: Change) {
        val finished = change.finished ?: return
        finished.complete(Unit)
        change.sent?.remote?.uniqueId?.let { finalizations.remove(it, finished) }
    }

    private suspend fun reconcile() {
        val stored = storage.await()
        for (key in stored.pending.keys.toList()) {
            try {
                val message = client.send(TdApi.GetMessage(key.chatId, key.id))
                if (message.sendingState == null) update(stored, key, Change(null, message.content.sentMediaFile()))
            } catch (failure: TdException) {
                if (failure.code == 404 || failure.code == 400 && failure.message == "Message not found") update(stored, key, Change(null))
            }
        }
    }
}
