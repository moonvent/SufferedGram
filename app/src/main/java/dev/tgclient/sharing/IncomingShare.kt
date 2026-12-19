package dev.tgclient.sharing

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import dev.tgclient.messages.AttachmentSource
import dev.tgclient.messages.StagedAttachments
import dev.tgclient.messages.attachmentMimeType
import dev.tgclient.messages.attachmentName
import dev.tgclient.messages.copyAttachmentTo
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class ParsedShare<T>(val text: String, val streams: List<T>)

internal fun <T> parseShare(
    action: String?, mimeType: String?, streams: List<T>, text: List<CharSequence>, subject: CharSequence?,
    clipStreams: List<T> = emptyList(), clipText: List<CharSequence> = emptyList(), data: T? = null
): ParsedShare<T>? {
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null
    val body = text.ifEmpty { clipText }.filter { it.isNotBlank() }.joinToString("\n")
    val title = subject?.toString().orEmpty()
    val message = listOf(title, body).filter(String::isNotBlank).distinct().joinToString("\n")
    val attachments = when {
        streams.isNotEmpty() -> streams
        mimeType == "text/plain" && message.isNotEmpty() -> emptyList() // A text preview can carry a thumbnail.
        else -> clipStreams.ifEmpty { listOfNotNull(data) }
    }
    return ParsedShare(message, attachments.distinct()).takeIf { message.isNotEmpty() || attachments.isNotEmpty() }
}

internal fun Intent.readShare(): ParsedShare<Uri>? {
    val streams: List<Uri>
    val body: List<CharSequence>
    if (action == Intent.ACTION_SEND_MULTIPLE) {
        val streamList: List<*>? = IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java)
        val textList: List<*>? = getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)
        streams = streamList.orEmpty().filterIsInstance<Uri>().ifEmpty {
            listOfNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
        }
        body = textList.orEmpty().filterIsInstance<CharSequence>().ifEmpty {
            listOfNotNull(getCharSequenceExtra(Intent.EXTRA_TEXT))
        }
    } else {
        streams = listOfNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
        body = listOfNotNull(getCharSequenceExtra(Intent.EXTRA_TEXT))
    }
    val clip = clipData
    val items = if (clip == null) emptyList() else List(clip.itemCount, clip::getItemAt)
    return parseShare(
        action, type, streams, body, getCharSequenceExtra(Intent.EXTRA_SUBJECT),
        items.mapNotNull { it.uri }, items.mapNotNull { it.text }, data
    )
}

internal fun Intent.isShareIntent(): Boolean =
    action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE

internal fun Intent.shareShortcut(): String? = getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)

internal data class ShareRequirements(
    val hasText: Boolean, val photos: Boolean = false, val videos: Boolean = false, val documents: Boolean = false
) {
    fun permits(text: Boolean, photo: Boolean, video: Boolean, document: Boolean): Boolean =
        if (photos || videos || documents) document || !documents && (!photos || photo) && (!videos || video)
        else hasText && text
}

internal data class ShareDraft(
    val text: String,
    val files: List<AttachmentSource.Copied>,
    val failed: Int,
    val cache: ShareCache
) {
    val requirements = ShareRequirements(
        text.isNotBlank(),
        photos = files.any { it.mimeType.startsWith("image/") },
        videos = files.any { it.mimeType.startsWith("video/") },
        documents = files.any { !it.mimeType.startsWith("image/") && !it.mimeType.startsWith("video/") }
    )
    val isEmpty = text.isBlank() && files.isEmpty()

    fun attachments(): StagedAttachments? = files.takeIf { it.isNotEmpty() }?.let {
        StagedAttachments(it, fromMediaPicker = !requirements.documents, shareCache = cache, shareRequirements = requirements)
    }
}

internal class ShareCache(private val context: Context, private val id: String) {
    private val root get() = File(context.cacheDir, "incoming-shares")
    private val directory get() = File(root, id)
    private var references = 1

    @Synchronized
    fun acquire(): Boolean {
        if (references == 0) return false
        references++
        return true
    }

    @Synchronized
    fun release() {
        if (--references == 0) cleanup.launch { directory.deleteRecursively() }
    }

    suspend fun copy(share: ParsedShare<Uri>, intentType: String?): ShareDraft {
        if (pruned.compareAndSet(false, true)) {
            val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            root.listFiles()?.forEach { if (it.lastModified() < cutoff) it.deleteRecursively() }
        }
        val resolver = context.contentResolver
        val shareDirectory = directory
        val files = share.streams.mapIndexedNotNull { index, uri ->
            currentCoroutineContext().ensureActive()
            if (uri.scheme != "content") return@mapIndexedNotNull null
            val subdirectory = File(shareDirectory, index.toString())
            try {
                val type = resolver.attachmentMimeType(uri)
                val name = resolver.attachmentName(uri, type.ifBlank { intentType.orEmpty() })
                val mime = type.takeUnless { it.isBlank() || it == "application/octet-stream" || '*' in it }
                    ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.ROOT))
                    ?: intentType?.lowercase(Locale.ROOT)?.takeUnless { it == "*/*" }
                    ?: type
                val file = File(subdirectory, name)
                if (!subdirectory.mkdirs() && !subdirectory.isDirectory) throw IOException("Share directory unavailable")
                resolver.openInputStream(uri)?.use { source ->
                    file.outputStream().use { source.copyAttachmentTo(it) }
                } ?: throw IOException("Shared file unavailable")
                AttachmentSource.Copied(file, mime, uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                subdirectory.deleteRecursively()
                null
            } catch (_: RuntimeException) {
                subdirectory.deleteRecursively()
                null
            }
        }
        return ShareDraft(share.text, files, share.streams.size - files.size, this)
    }

    private companion object {
        val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pruned = AtomicBoolean()
    }
}
