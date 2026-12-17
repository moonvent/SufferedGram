package dev.tgclient.archive

import android.content.Context
import dev.tgclient.files.FileRepository
import dev.tgclient.files.downloadedPath
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import org.drinkless.tdlib.TdApi

internal class ArchiveMediaStore(context: Context, private val database: ArchiveDatabase, private val files: FileRepository) {
    private val directory by lazy { File(context.filesDir, "archive_media") }
    // Existing archives used this directory for copies made at deletion time.
    private val legacyDirectory by lazy { File(context.filesDir, "archive") }

    fun sizeOnDisk(): Long = listOf(directory, legacyDirectory).sumOf { root ->
        root.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun clear() {
        directory.deleteRecursively()
        legacyDirectory.deleteRecursively()
        database.clearMedia()
    }

    fun track(chatId: Long, id: Long, content: TdApi.MessageContent, batch: Batch) {
        for (file in content.retainedFiles()) {
            val current = files.completedFile(file.id)
            val remoteId = file.archiveFileId()
            if (remoteId.isBlank()) continue
            val fileKey = file.archiveFileKey()
            database.registerMedia(remoteId, chatId, id, fileKey)
            val source = current?.downloadedPath() ?: file.downloadedPath()
            if (source != null) preserve(fileKey, source, batch)
        }
    }

    fun completed(file: TdApi.File, batch: Batch) {
        val fileKey = file.archiveFileKey()
        val path = file.downloadedPath() ?: return
        if (fileKey.isNotBlank()) preserve(fileKey, path, batch)
        // Some earlier snapshots were supplied before TDLib knew the unique file ID.
        val remoteId = file.archiveFileId()
        if (remoteId.isNotBlank() && remoteId != fileKey) preserve(remoteId, path, batch)
    }

    fun resolve(message: ArchivedMessage): ArchivedMessage {
        val media = message.content.media ?: return message
        val paths = database.mediaPaths(message.chatId, message.id)
        val path = sequence {
            yield(paths[media.remoteId])
            for (alternate in media.alternates) yield(paths[alternate.remoteId])
            if (!message.channel) yield(media.localPath)
        }.filterNotNull().firstOrNull { File(it).isFile }
        return if (path == media.localPath) message else {
            message.copy(content = message.content.copy(media = media.copy(localPath = path)))
        }
    }

    private fun preserve(fileKey: String, path: String, batch: Batch) {
        if (database.mediaPath(fileKey)?.let { File(it).isFile } == true) return
        val messages = database.mediaMessages(fileKey)
        if (messages.isEmpty()) return
        val source = File(path)
        val extension = source.extension.takeIf { it.length in 1..12 && it.all(Char::isLetterOrDigit) }
        val destination = File(directory, UUID.randomUUID().toString() + extension?.let { ".$it" }.orEmpty())
        try {
            directory.mkdirs()
            try {
                Files.createLink(destination.toPath(), source.toPath())
            } catch (_: IOException) {
                source.copyTo(destination)
            }
        } catch (_: IOException) {
            destination.delete()
            return
        }
        batch.copies += destination
        database.saveMediaPath(fileKey, destination.absolutePath)
        batch.changed += messages
    }

    class Batch {
        val copies = ArrayList<File>()
        val changed = LinkedHashSet<Pair<Long, Long>>()
    }
}
