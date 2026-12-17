package dev.tgclient.messages

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import dev.tgclient.R
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Immutable
internal data class FileAttachment(
    val fileId: Int? = null,
    val name: String,
    val mime: String = "",
    val size: Long = 0,
    val detail: String = "",
    val path: String? = null,
    val canExport: Boolean = true
) {
    val mimeType get() = mime.takeUnless { it.isBlank() || it.equals("application/octet-stream", true) }
        ?: extensionMime(name.ifBlank { path.orEmpty() }) ?: "application/octet-stream"

    val icon: Int get() {
        val extensionType = extensionMime(name.ifBlank { path.orEmpty() }) ?: mimeType
        return when {
            extensionType.startsWith("image/") -> R.drawable.ic_file_image
            extensionType.startsWith("audio/") -> R.drawable.ic_audio
            extensionType.startsWith("video/") -> R.drawable.ic_video_note
            extensionType in archiveTypes -> R.drawable.ic_file_archive
            else -> R.drawable.ic_document
        }
    }

    private fun exportName(source: File): String =
        safeFileName(name) ?: safeFileName(source.name) ?: "file"

    suspend fun openOrShare(context: Context, path: String, share: Boolean) {
        val intent = withContext(Dispatchers.IO) {
            val source = File(path)
            if (!source.isFile) throw IOException("Attachment was removed")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.viewer", source, exportName(source))
            val intent = if (share) {
                Intent(Intent.ACTION_SEND).setType(mimeType).putExtra(Intent.EXTRA_STREAM, uri)
            } else {
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType)
            }
            intent.clipData = ClipData.newRawUri(null, uri)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!share && context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).isEmpty()) {
                throw ActivityNotFoundException()
            }
            intent
        }
        context.startActivity(Intent.createChooser(intent, null))
    }

    suspend fun saveToDownloads(context: Context, path: String) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/TG Client/"
        val name = exportName(File(path))
        downloadNames.withLock {
            var number = 0
            var candidate: String
            do {
                candidate = numberedFileName(name, number++)
                val taken = resolver.query(
                    collection, arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                    arrayOf(relativePath, candidate), null
                )?.use { it.moveToFirst() } == true
            } while (taken)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, candidate)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val entry = resolver.insert(collection, values) ?: throw IOException("Download entry could not be created")
            var published = false
            try {
                publishGalleryEntry(context, entry, path)
                published = true
            } finally {
                if (!published) resolver.delete(entry, null, null)
            }
        }
    }
}

private val downloadNames = Mutex()
private val archiveTypes = setOf(
    "application/zip", "application/gzip", "application/x-gzip", "application/x-tar",
    "application/x-7z-compressed", "application/vnd.rar", "application/x-rar-compressed"
)

private fun extensionMime(name: String): String? =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())

internal fun safeFileName(name: String): String? =
    name.substringAfterLast('/').substringAfterLast('\\').replace("\u0000", "")
        .takeIf { it.isNotBlank() && it != "." && it != ".." }

internal fun numberedFileName(name: String, number: Int): String {
    if (number == 0) return name
    val dot = name.lastIndexOf('.')
    return if (dot in 1 until name.lastIndex) {
        "${name.substring(0, dot)} ($number)${name.substring(dot)}"
    } else "$name ($number)"
}
