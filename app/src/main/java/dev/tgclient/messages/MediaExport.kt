package dev.tgclient.messages

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import dev.tgclient.files.openMediaSource
import dev.tgclient.files.originalUri
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private fun ViewerMedia.exportName(): String {
    safeFileName(fileName)?.let { return it }
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    return if (extension == null) "media-$id" else "media-$id.$extension"
}

internal suspend fun ViewerMedia.saveToGallery(context: Context, path: String) =
    withContext(Dispatchers.IO) { saveMediaFile(context, path, exportName(), mime, gallery = true) }

internal suspend fun saveMediaFile(context: Context, path: String, name: String, mime: String, gallery: Boolean) =
    withContext(Dispatchers.IO) {
        val original = path.originalUri()
        if (gallery && original?.isGalleryItem() == true) return@withContext true
        val sourceMime = context.mediaSourceMime(path, mime)
        val sourceName = original?.let { context.contentResolver.attachmentName(it, sourceMime) } ?: name
        val uri = if (gallery) createGalleryEntry(context, sourceName, sourceMime) else {
            createMediaEntry(
                context, MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                "${Environment.DIRECTORY_DOWNLOADS}/SufferedGram/", sourceName, sourceMime
            )
        }
        var saved = false
        try {
            publishGalleryEntry(context, uri, path) { ensureActive() }
            saved = true
        } finally {
            if (!saved) context.contentResolver.delete(uri, null, null)
        }
        false
    }

private fun Uri.isGalleryItem(): Boolean {
    val segments = pathSegments
    return authority == MediaStore.AUTHORITY && segments.size == 4 &&
        (segments[1] == "images" || segments[1] == "video") && segments[2] == "media" &&
        segments[3].toLongOrNull() != null
}

internal fun Context.mediaSourceMime(path: String, fallback: String): String =
    path.originalUri()?.let { contentResolver.attachmentMimeType(it) }
        ?.takeUnless { it.isBlank() || it == "application/octet-stream" } ?: fallback

internal fun createGalleryEntry(context: Context, name: String, mime: String, testServer: Boolean = false): Uri {
    val video = mime.startsWith("video/")
    val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    val table = if (video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
    val directory = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
    val folder = if (testServer) "SufferedGram Test" else "SufferedGram"
    return createMediaEntry(context, table, "$directory/$folder/", name, mime)
}

private val mediaNames = Any()

private fun createMediaEntry(context: Context, table: Uri, directory: String, name: String, mime: String): Uri =
    synchronized(mediaNames) {
        val resolver = context.contentResolver
        var number = 0
        var candidate: String
        do {
            candidate = numberedFileName(name, number++)
            val taken = resolver.query(
                table, arrayOf(MediaStore.MediaColumns._ID),
                Bundle().apply {
                    putString(
                        ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
                    )
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(directory, candidate))
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }, null
            )?.use { it.moveToFirst() } == true
        } while (taken)
        val info = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, candidate)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        resolver.insert(table, info) ?: throw IOException("Media entry could not be created")
    }

internal fun publishGalleryEntry(context: Context, uri: Uri, path: String, checkActive: () -> Unit = {}) {
    val resolver = context.contentResolver
    resolver.openOutputStream(uri, "wt")?.use { output ->
        context.openMediaSource(path).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        }
    } ?: throw IOException("Gallery entry could not be written")
    checkActive()
    val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
    if (resolver.update(uri, published, null, null) <= 0) throw IOException("Gallery entry could not be published")
}

internal suspend fun ViewerMedia.shareUri(context: Context, path: String) = withContext(Dispatchers.IO) {
    path.originalUri()?.let { return@withContext it }
    val root = File(context.cacheDir, "viewer-share")
    val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
    root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
    val directory = File(root, UUID.randomUUID().toString())
    val copy = File(directory, exportName())
    var ready = false
    try {
        File(path).copyTo(copy)
        FileProvider.getUriForFile(context, "${context.packageName}.viewer", copy).also { ready = true }
    } finally {
        if (!ready) directory.deleteRecursively()
    }
}
