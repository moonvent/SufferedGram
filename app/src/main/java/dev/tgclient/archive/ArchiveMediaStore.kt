package dev.tgclient.archive

import android.content.Context
import dev.tgclient.files.FileRepository
import dev.tgclient.files.downloadedPath
import dev.tgclient.settings.ChannelCache
import dev.tgclient.settings.AccountStoragePreferences
import dev.tgclient.td.AccountSlot
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import org.drinkless.tdlib.TdApi

internal class ArchiveMediaStore(
    context: Context,
    private val database: ArchiveDatabase,
    private val files: FileRepository,
    private val settings: AccountStoragePreferences,
    slot: AccountSlot
) {
    private val directory by lazy { slot.mediaDirectory(context.filesDir, "archive_media") }
    private val channelDirectory by lazy { File(directory, "channels") }
    // Existing archives used this directory for copies made at deletion time.
    private val legacyDirectory by lazy { slot.mediaDirectory(context.filesDir, "archive") }

    fun sizeOnDisk(): Long = listOf(directory, channelDirectory, legacyDirectory).sumOf { root ->
        root.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    fun clear() {
        directory.deleteRecursively()
        legacyDirectory.deleteRecursively()
        database.clearMedia()
    }

    fun track(chatId: Long, id: Long, content: TdApi.MessageContent, channel: Boolean, batch: Batch) {
        val retained = content.retainedFiles()
        val videoNote = content is TdApi.MessageVideoNote
        val prefetch = if (!channel || videoNote) content.archivePrefetchFile(retained) else null
        for (file in retained) {
            val current = files.completedFile(file.id)
            val remoteId = file.archiveFileId()
            if (remoteId.isBlank()) continue
            val expiring = channel && !videoNote
            val fileKey = if (videoNote) file.archiveFileKey().forVideoNote() else file.archiveFileKey().forChannel(expiring)
            database.registerMedia(remoteId, chatId, id, fileKey)
            if (!videoNote && files.hasOriginal(file.remote?.uniqueId.orEmpty())) continue
            if (database.mediaPath(fileKey)?.let { usable(it, expiring) } == true) continue
            val source = current?.downloadedPath() ?: file.downloadedPath() ?: if (videoNote) {
                database.mediaPath(file.archiveFileKey().forChannel(channel))?.takeIf { usable(it, channel) }
            } else null
            if (source != null) preserve(fileKey, source, expiring, batch)
            else if (file === prefetch) {
                if (videoNote) batch.videoNotes += file.id else batch.downloads += file.id
            }
        }
    }

    // Channel viewport prefetch covers files that are prioritized when the user opens a feed.
    fun prefetch(content: TdApi.MessageContent, batch: Batch) {
        val file = content.archivePrefetchFile(content.retainedFiles()) ?: return
        if (files.localPath(file.id).value == null && file.downloadedPath() == null) batch.downloads += file.id
    }

    fun needsVideoNoteRecovery(message: ArchivedMessage): Boolean {
        val media = message.content.media ?: return false
        if (message.deletedAt == 0 || message.content.kind != TdApi.MessageVideoNote.CONSTRUCTOR ||
            media.remoteId.isBlank() || media.remoteId.startsWith("unique:")
        ) return false
        val location = database.mediaPaths(message.chatId, message.id)[media.remoteId]
        return location?.fileKey?.startsWith("video-note:") != true || location.path?.let { usable(it, false) } != true
    }

    fun recoverVideoNote(message: ArchivedMessage, file: TdApi.File, batch: Batch) {
        val originalId = message.content.media?.remoteId ?: return
        val fileKey = file.archiveFileKey().takeIf(String::isNotBlank)?.forVideoNote() ?: return
        if (!needsVideoNoteRecovery(message)) return
        val previous = resolve(message).content.media?.localPath
        val source = files.completedFile(file.id)?.downloadedPath() ?: file.downloadedPath() ?: previous
        database.registerMedia(originalId, message.chatId, message.id, fileKey)
        if (source != null) preserve(fileKey, source, channel = false, batch)
        else if (file.local?.canBeDownloaded == true) batch.videoNotes += file.id
    }

    fun completed(file: TdApi.File, batch: Batch) {
        val fileKey = file.archiveFileKey()
        val path = file.downloadedPath() ?: return
        // Some earlier snapshots were supplied before TDLib knew the unique file ID.
        val remoteId = file.archiveFileId()
        for (key in setOf(fileKey, remoteId)) {
            if (key.isBlank()) continue
            preserve(key.forVideoNote(), path, channel = false, batch)
            if (files.hasOriginal(file.remote?.uniqueId.orEmpty())) continue
            preserve(key, path, channel = false, batch)
            preserve(key.forChannel(true), path, channel = true, batch)
        }
    }

    fun resolve(message: ArchivedMessage): ArchivedMessage {
        val media = message.content.media ?: return message
        val paths = database.mediaPaths(message.chatId, message.id)
        val primary = paths[media.remoteId]
        val path = primary?.path?.takeIf { usable(it, message.channel && !primary.fileKey.startsWith("video-note:")) }
            ?: primary?.fileKey?.removePrefix("channel:")?.takeIf { it.startsWith("unique:") }
                ?.removePrefix("unique:")?.let(files::resolveOriginal)
            ?: sequence {
                for (alternate in media.alternates) yield(paths[alternate.remoteId]?.path)
                if (!message.channel) yield(media.localPath)
            }.filterNotNull().firstOrNull { usable(it, message.channel) }
        return if (path == media.localPath) message else {
            message.copy(content = message.content.copy(media = media.copy(localPath = path)))
        }
    }

    private val channelTtl: Long
        get() = (settings.channelCache.value ?: ChannelCache.OneDay).days * 86_400_000L

    private fun usable(path: String, channel: Boolean): Boolean {
        val file = File(path)
        return (!channel || expiresAt(file) > System.currentTimeMillis()) && file.isFile
    }

    private fun expiresAt(file: File): Long =
        archiveChannelExpiry(file.name, channelTtl)

    fun pruneChannels(clear: Boolean, batch: Batch): Long? {
        var next: Long? = null
        val now = System.currentTimeMillis()
        for ((key, path) in database.channelMediaPaths()) {
            val file = File(path)
            val expires = expiresAt(file)
            if (clear || expires <= now || !file.isFile) {
                file.delete()
                batch.changed += database.mediaMessages(key)
                database.removeMedia(key)
                batch.storageChanged = true
            } else {
                next = minOf(next ?: expires, expires)
            }
        }
        return next
    }

    /** Removes the kept message with all its versions, and its files unless another message has them too. */
    fun erase(chatId: Long, id: Long, batch: Batch) {
        for (version in database.versions(chatId, id)) {
            val copy = version.content.media?.localPath?.let(::File) ?: continue
            if (copy.parentFile == legacyDirectory) batch.replaced += copy
        }
        for (key in database.forgetMedia(chatId, id)) {
            if (database.mediaMessages(key).isNotEmpty()) continue
            database.mediaPath(key)?.let { batch.replaced += File(it) }
            database.removeMedia(key)
        }
        database.erase(chatId, id)
        batch.storageChanged = true
    }

    private fun preserve(fileKey: String, path: String, channel: Boolean, batch: Batch) {
        val existing = database.mediaPath(fileKey)
        if (existing?.let { usable(it, channel) } == true) return
        val messages = database.mediaMessages(fileKey)
        if (messages.isEmpty()) return
        val source = File(path)
        val extension = source.extension.takeIf { it.length in 1..12 && it.all(Char::isLetterOrDigit) }
        val root = if (channel) channelDirectory else directory
        val prefix = if (channel) {
            val now = System.currentTimeMillis()
            val cachedAt = source.lastModified().takeIf { it in 1..now } ?: now
            if (cachedAt + channelTtl <= now) return
            "$cachedAt-"
        } else ""
        val destination = File(root, prefix + UUID.randomUUID() + extension?.let { ".$it" }.orEmpty())
        try {
            root.mkdirs()
            try {
                Files.createLink(destination.toPath(), source.toPath())
            } catch (_: IOException) {
                source.copyTo(destination)
            }
        } catch (_: IOException) {
            destination.delete()
            return
        }
        if (channel && existing != null) batch.replaced += File(existing)
        batch.copies += destination
        batch.storageChanged = true
        if (channel) {
            val expires = expiresAt(destination)
            batch.nextExpiry = minOf(batch.nextExpiry ?: expires, expires)
        }
        database.saveMediaPath(fileKey, destination.absolutePath)
        batch.changed += messages
    }

    class Batch {
        val copies = ArrayList<File>()
        val replaced = ArrayList<File>()
        val downloads = LinkedHashSet<Int>()
        val videoNotes = LinkedHashSet<Int>()
        var nextExpiry: Long? = null
        var storageChanged = false
        val changed = LinkedHashSet<Pair<Long, Long>>()
    }
}

internal fun TdApi.MessageContent.archivePrefetchFile(retained: List<TdApi.File>): TdApi.File? =
    when (this) {
        is TdApi.MessageVideoNote -> retained.firstOrNull { !isSecret && it.local?.canBeDownloaded == true }
        is TdApi.MessagePhoto, is TdApi.MessageVoiceNote ->
            retained.firstOrNull { it.canPrefetchForArchive() }
        else -> null
    }


private fun String.forVideoNote() = "video-note:$this"

private fun String.forChannel(channel: Boolean) = if (channel) "channel:$this" else this

internal fun TdApi.File.canPrefetchForArchive(): Boolean =
    local?.canBeDownloaded == true &&
        (size.takeIf { it > 0 } ?: expectedSize) in 1..8L * 1024 * 1024

internal fun archiveChannelExpiry(fileName: String, ttlMillis: Long): Long =
    fileName.substringBefore('-').toLongOrNull()?.plus(ttlMillis) ?: 0L
