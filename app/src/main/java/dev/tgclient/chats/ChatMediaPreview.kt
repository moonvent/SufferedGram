package dev.tgclient.chats

import android.content.Context
import androidx.compose.runtime.Immutable
import dev.tgclient.R
import dev.tgclient.messages.MiniImage
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import dev.tgclient.files.downloadedPath
import org.drinkless.tdlib.TdApi

internal data class AlbumPreviewPart(val id: Long, val content: TdApi.MessageContent)

internal suspend fun TdClient.previewAlbum(message: TdApi.Message): List<AlbumPreviewPart> {
    if (message.mediaAlbumId == 0L) return emptyList()
    val nearby = try {
        send(TdApi.GetChatHistory(message.chatId, message.id, 0, 10, true)).messages
    } catch (_: TdException) {
        return emptyList()
    }
    return nearby.reversed().mapNotNull { item ->
        if (item.mediaAlbumId == message.mediaAlbumId && item.id < message.id) AlbumPreviewPart(item.id, item.content)
        else null
    }
}

internal data class MediaCaption(val label: String, val caption: String) {
    fun text(context: Context): String = context.getString(R.string.media_preview_with_caption, label, caption)
}

@Immutable
// path: a small size already on disk (never downloaded for the list); otherwise the inline minithumbnail.
internal data class PreviewThumbnail(val label: String, val path: String?, val miniature: MiniImage?)

internal fun mediaCaption(
    context: Context,
    content: TdApi.MessageContent,
    olderAlbumParts: List<AlbumPreviewPart> = emptyList(),
    album: Boolean = false
): MediaCaption? {
    val first = olderAlbumParts.firstOrNull()?.content ?: content
    val caption = (olderAlbumParts.asSequence().map(AlbumPreviewPart::content) + sequenceOf(content))
        .mapNotNull { it.mediaCaption() }
        .map { singleLine(it.previewText(context)) }
        .firstOrNull(String::isNotBlank) ?: return null
    val label = when {
        first is TdApi.MessageDocument -> singleLine(first.document.fileName)
            .ifBlank { context.getString(R.string.file) }
        album && (first is TdApi.MessagePhoto || first is TdApi.MessageVideo) ->
            context.getString(R.string.media_preview_album)
        else -> first.preview(context)
    }
    return MediaCaption(label, caption)
}

internal fun TdApi.MessageContent.mediaCaption(): TdApi.FormattedText? = when (this) {
    is TdApi.MessagePhoto -> caption
    is TdApi.MessageVideo -> caption
    is TdApi.MessageAnimation -> caption
    is TdApi.MessageAudio -> caption
    is TdApi.MessageDocument -> caption
    is TdApi.MessageVoiceNote -> caption
    else -> null
}

internal fun TdApi.MessageContent.previewThumbnail(label: () -> String): PreviewThumbnail? {
    val (miniature, path) = when (this) {
        is TdApi.MessagePhoto -> {
            if (isSecret || hasSpoiler) return null
            photo.minithumbnail to photo.sizes.minByOrNull { maxOf(it.width, it.height) }?.photo?.downloadedPath()
        }
        is TdApi.MessageVideo -> {
            if (isSecret || hasSpoiler) return null
            video.minithumbnail to video.thumbnail?.file?.downloadedPath()
        }
        is TdApi.MessageAnimation -> {
            if (isSecret || hasSpoiler) return null
            animation.minithumbnail to animation.thumbnail?.file?.downloadedPath()
        }
        is TdApi.MessageDocument -> document.minithumbnail to null
        is TdApi.MessageVideoNote -> if (isSecret) return null else videoNote.minithumbnail to null
        else -> return null
    }
    val inline = miniature?.data?.takeIf { it.isNotEmpty() }
    if (path == null && inline == null) return null
    return PreviewThumbnail(label(), path, if (path == null) inline?.let(::MiniImage) else null)
}
