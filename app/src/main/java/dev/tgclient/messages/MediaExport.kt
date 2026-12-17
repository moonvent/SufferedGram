package dev.tgclient.messages

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun ViewerMedia.exportName(): String {
    val name = fileName.substringAfterLast('/').substringAfterLast('\\').replace("\u0000", "")
    if (name.isNotBlank() && name != "." && name != "..") return name
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    return if (extension == null) "media-$id" else "media-$id.$extension"
}

internal suspend fun ViewerMedia.saveToGallery(context: Context, path: String) = withContext(Dispatchers.IO) {
    val uri = createGalleryEntry(context, exportName(), mime)
    var saved = false
    try {
        publishGalleryEntry(context, uri, path)
        saved = true
    } finally {
        if (!saved) context.contentResolver.delete(uri, null, null)
    }
}

internal fun createGalleryEntry(context: Context, name: String, mime: String): Uri {
    val video = mime.startsWith("video/")
    val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    val table = if (video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
    val info = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/TG Client" else "Pictures/TG Client")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    return context.contentResolver.insert(table, info) ?: throw IOException("Gallery entry could not be created")
}

internal fun publishGalleryEntry(context: Context, uri: Uri, path: String) {
    val resolver = context.contentResolver
    resolver.openOutputStream(uri, "wt")?.use { output ->
        File(path).inputStream().use { it.copyTo(output) }
    } ?: throw IOException("Gallery entry could not be written")
    val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
    if (resolver.update(uri, published, null, null) <= 0) throw IOException("Gallery entry could not be published")
}

internal suspend fun ViewerMedia.shareUri(context: Context, path: String) = withContext(Dispatchers.IO) {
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
