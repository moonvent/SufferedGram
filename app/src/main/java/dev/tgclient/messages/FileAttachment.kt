package dev.tgclient.messages

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.webkit.MimeTypeMap
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import dev.tgclient.R
import dev.tgclient.files.originalUri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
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
            val uri = path.originalUri() ?: File(path).let { source ->
                if (!source.isFile) throw IOException("Attachment was removed")
                FileProvider.getUriForFile(context, "${context.packageName}.viewer", source, exportName(source))
            }
            val type = context.mediaSourceMime(path, mimeType)
            val intent = if (share) {
                Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            } else {
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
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

    suspend fun saveToDownloads(context: Context, path: String) =
        withContext(Dispatchers.IO) { saveMediaFile(context, path, exportName(File(path)), mimeType, gallery = false) }
}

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
