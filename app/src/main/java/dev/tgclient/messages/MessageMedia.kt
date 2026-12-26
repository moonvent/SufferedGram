package dev.tgclient.messages

import dev.tgclient.archive.ArchivedMessage
import org.drinkless.tdlib.TdApi

internal data class ViewerSource(
    val file: TdApi.File,
    val mime: String,
    val name: String,
    val motion: Boolean = false,
    val loop: Boolean = false,
    val previewOnly: Boolean = false,
    val streamSize: Long? = null
)

internal fun TdApi.MessageContent.viewerSource(): ViewerSource? = when (this) {
    is TdApi.MessagePhoto -> if (isSecret) null else photo.sizes
        .maxByOrNull { it.width.toLong() * it.height }?.let { ViewerSource(it.photo, "image/jpeg", "") }
    is TdApi.MessageVideo -> if (isSecret) null else with(video) {
        video?.let { file ->
            ViewerSource(
                file, mimeType.ifBlank { "video/mp4" }, fileName, motion = true,
                streamSize = file.size.takeIf { it > 0 }
            )
        }
    }
    is TdApi.MessageAnimation -> if (isSecret) null else with(animation) {
        val gif = mimeType == "image/gif" || fileName.endsWith(".gif", ignoreCase = true)
        animation?.let {
            ViewerSource(it, if (gif) "image/gif" else mimeType.ifBlank { "video/mp4" }, fileName, !gif, loop = true,
                streamSize = it.size.takeIf { size -> !gif && size > 0 })
        }
    }
    is TdApi.MessageDocument -> with(document) {
        val image = mimeType.startsWith("image/")
        if (mimeType.startsWith("video/")) ViewerSource(
            document, mimeType, fileName, motion = true, streamSize = document.size.takeIf { it > 0 }
        )
        else if (!image && thumbnail == null && minithumbnail == null) null
        else ViewerSource(document, mimeType.ifBlank { "application/octet-stream" }, fileName, previewOnly = !image)
    }
    else -> null
}

internal data class MediaTap(
    val messageId: Long,
    val albumIds: List<Long>,
    val thumbnail: MediaImage,
    val path: String?,
    val richMediaId: Long? = null,
    val archivedVersion: ArchivedMessage? = null,
    val startPositionMs: Long = 0
) {
    val viewerId get() = richMediaId ?: messageId
}

internal data class ViewerMedia(
    val id: Long,
    val sender: String,
    val senderKey: SenderKey?,
    val date: String,
    val image: MediaImage,
    val fileId: Int?,
    val mime: String,
    val fileName: String,
    val motion: Boolean,
    val loop: Boolean,
    val previewOnly: Boolean,
    val canSave: Boolean,
    val archivedPath: String? = null,
    val attachment: FileAttachment? = null,
    val isPhoto: Boolean = false,
    val sourceMessageId: Long = id,
    val streamSize: Long? = null,
    val silentLoop: Boolean = loop,
    val caption: TdApi.FormattedText? = null,
    val videoReply: ViewerVideoReply? = null,
    val albumId: Long = 0L
) {
    val hasCaption get() = !caption?.text.isNullOrBlank()
}

internal data class ViewerVideoReply(val messageId: Long, val topic: TdApi.MessageTopic?)

internal data class ViewerPage(val items: List<ViewerMedia>, val nextOlder: Long, val edge: Long?)

/** Whose text belongs to [item]: its own, or the only text of its album, which stands for all of the album. */
internal fun viewerCaptionSource(items: List<ViewerMedia>, item: ViewerMedia): ViewerMedia? =
    if (item.hasCaption) item
    else if (item.albumId == 0L) null
    else items.filter { it.albumId == item.albumId && it.hasCaption }.singleOrNull()

internal const val viewerPageSize = 24

internal fun mergeViewerItems(existing: List<ViewerMedia>, incoming: List<ViewerMedia>): List<ViewerMedia> =
    (existing + incoming).distinctBy(ViewerMedia::id).sortedBy(ViewerMedia::id)
