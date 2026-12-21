package dev.tgclient.archive

import android.content.Context
import android.os.Bundle
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import dev.tgclient.files.FileRepository
import dev.tgclient.files.downloadedPath
import dev.tgclient.messages.createGalleryEntry
import dev.tgclient.messages.publishGalleryEntry
import dev.tgclient.settings.AccountStoragePreferences
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import dev.tgclient.td.TdEnvironment
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal class PrivateGallery(
    private val context: Context,
    private val client: TdClient,
    private val database: ArchiveDatabase,
    private val files: FileRepository,
    private val settings: AccountStoragePreferences,
    scope: CoroutineScope,
    initialDisplay: Deferred<Unit>
) {
    private sealed interface Work {
        data class Observe(val files: List<TdApi.File>, val mime: String) : Work
        data class Edit(val chatId: Long, val messageId: Long) : Work
        data class Completed(val file: TdApi.File) : Work
    }

    private val pending = Channel<Work>(Channel.UNLIMITED)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            files.completed.collect { pending.trySend(Work.Completed(it)) }
        }
        scope.launch(Dispatchers.IO) {
            initialDisplay.await()
            // Wait for the saved preference before processing any startup downloads.
            settings.savePrivateMedia.filterNotNull().first()
            for (work in pending) {
                if (settings.savePrivateMedia.value != true || !database.available()) continue
                try {
                    when (work) {
                        is Work.Observe -> remember(work)
                        is Work.Completed -> save(work.file)
                        is Work.Edit -> try {
                            val message = client.send(TdApi.GetMessage(work.chatId, work.messageId))
                            if (message.canBeSaved && message.selfDestructType == null) observe(message.content)
                        } catch (_: TdException) {
                            // The edited message may have been deleted.
                        }
                    }
                } catch (failure: Exception) {
                    when (failure) {
                        is IOException, is SecurityException, is IllegalArgumentException,
                        is android.database.sqlite.SQLiteException ->
                            Log.w("PrivateGallery", "Could not save private media to the gallery", failure)
                        else -> throw failure
                    }
                }
            }
        }
    }

    fun observeEdit(chatId: Long, messageId: Long) {
        pending.trySend(Work.Edit(chatId, messageId))
    }

    fun observe(content: TdApi.MessageContent) {
        if (settings.savePrivateMedia.value == false) return
        val media = content.photoOrVideoFiles()
        if (media.isEmpty()) return
        val mime = when (content) {
            is TdApi.MessageVideoNote -> "video/mp4"
            is TdApi.MessageVideo -> content.video.mimeType.takeIf { it.startsWith("video/") } ?: "video/mp4"
            else -> "image/jpeg"
        }
        pending.trySend(Work.Observe(media, mime))
    }

    private suspend fun remember(work: Work.Observe) {
        // Use the largest photo size as the identity of the photo, even when the feed downloads a smaller size.
        val mediaId = work.files.first().remote?.uniqueId.orEmpty()
        if (mediaId.isBlank() || database.galleryEntry(mediaId)?.second == true) return
        files.awaitSentMedia(mediaId)
        if (files.hasOriginal(mediaId)) return
        for (file in work.files) {
            val fileId = file.remote?.uniqueId.orEmpty()
            if (fileId.isNotBlank()) database.registerGalleryFile(fileId, mediaId, work.mime)
        }
        for (file in work.files) {
            if (save(files.completedFile(file.id) ?: file)) break
        }
    }

    private suspend fun save(file: TdApi.File): Boolean {
        val download = file.downloadedPath() ?: return false
        val fileId = file.remote?.uniqueId.orEmpty()
        if (fileId.isBlank()) return false
        val path = download.takeIf { File(it).isFile }
            ?: database.mediaPath(file.archiveFileKey())?.takeIf { File(it).isFile }
            ?: return false
        val (mediaId, mime) = database.galleryCandidate(fileId) ?: return false
        files.awaitSentMedia(mediaId)
        if (files.hasOriginal(mediaId)) return true
        val entry = database.galleryEntry(mediaId)
        if (entry?.second == true) return true
        val previous = entry?.first?.let(Uri::parse)
        val isPending = previous?.let(::isPending)
        if (isPending == false) {
            database.finishGalleryEntry(mediaId, previous.toString())
            return true
        }
        val uri = if (isPending == true) checkNotNull(previous) else {
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            val base = File(path).nameWithoutExtension
            val name = if (extension == null) File(path).name else "$base.$extension"
            createGalleryEntry(context, name, mime, testServer = client.environment == TdEnvironment.Test).also {
                database.rememberGalleryEntry(mediaId, it.toString(), published = false)
            }
        }
        publishGalleryEntry(context, uri, path)
        database.finishGalleryEntry(mediaId, uri.toString())
        return true
    }

    private fun isPending(uri: Uri): Boolean? = context.contentResolver.query(
        uri, arrayOf(MediaStore.MediaColumns.IS_PENDING),
        Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }, null
    )?.use { if (it.moveToFirst()) it.getInt(0) != 0 else null }
}
