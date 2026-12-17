package dev.tgclient.archive

import dev.tgclient.td.toFormattedText
import org.drinkless.tdlib.TdApi

internal data class ArchiveContent(
    val kind: Int,
    val text: TdApi.FormattedText? = null,
    val media: ArchiveMedia? = null,
    val title: String = "",
    val spoiler: Boolean = false
)

internal data class ArchiveMedia(
    val width: Int,
    val height: Int,
    val duration: Int,
    val fileId: Int,
    val remoteId: String,
    val minithumbnail: ByteArray?,
    val sourcePath: String?,
    val localPath: String? = null,
    val alternates: List<ArchiveFile> = emptyList()
)

internal data class ArchiveFile(val remoteId: String, val sourcePath: String?)

internal fun TdApi.MessageContent.archiveContent(): ArchiveContent {
    var text: TdApi.FormattedText? = null
    var media: ArchiveMedia? = null
    var title = ""
    var spoiler = false
    when (this) {
        is TdApi.MessageText -> text = this.text
        is TdApi.MessageRichMessage -> text = message.toFormattedText()
        is TdApi.MessagePhoto -> {
            text = caption
            spoiler = hasSpoiler || isSecret
            val size = photo.sizes.lastOrNull()
            if (!isSecret && size != null) {
                media = size.photo.archiveMedia(size.width, size.height, mini = photo.minithumbnail).copy(
                    alternates = photo.sizes.dropLast(1).asReversed().map {
                        ArchiveFile(it.photo.remote?.id.orEmpty(), it.photo.downloadedPath())
                    }
                )
            }
        }
        is TdApi.MessageVideo -> {
            text = caption
            spoiler = hasSpoiler || isSecret
            if (!isSecret) media = video.video.archiveMedia(video.width, video.height, video.duration, video.minithumbnail)
        }
        is TdApi.MessageAnimation -> {
            text = caption
            spoiler = hasSpoiler || isSecret
            if (!isSecret) {
                media = animation.animation.archiveMedia(
                    animation.width, animation.height, animation.duration, animation.minithumbnail
                )
            }
        }
        is TdApi.MessageDocument -> {
            text = caption
            title = document.fileName
            media = document.document.archiveMedia(mini = document.minithumbnail)
        }
        is TdApi.MessageAudio -> {
            text = caption
            title = audio.title.ifBlank { audio.fileName }
            media = audio.audio.archiveMedia(duration = audio.duration, mini = audio.albumCoverMinithumbnail)
        }
        is TdApi.MessageVoiceNote -> {
            text = caption
            media = voiceNote.voice.archiveMedia(duration = voiceNote.duration)
        }
        is TdApi.MessageVideoNote -> if (!isSecret) {
            media = videoNote.video.archiveMedia(
                videoNote.length, videoNote.length, videoNote.duration, videoNote.minithumbnail
            )
        }
        is TdApi.MessageSticker -> {
            title = sticker.emoji
            media = sticker.sticker.archiveMedia(sticker.width, sticker.height)
        }
        is TdApi.MessageAnimatedEmoji -> title = emoji
        is TdApi.MessageDice -> title = emoji
        is TdApi.MessagePoll -> text = poll.question
        is TdApi.MessageChecklist -> text = list.title
    }
    return ArchiveContent(constructor, text, media, title, spoiler)
}

private fun TdApi.File.archiveMedia(
    width: Int = 0,
    height: Int = 0,
    duration: Int = 0,
    mini: TdApi.Minithumbnail? = null
) = ArchiveMedia(
    width, height, duration, id, remote?.id.orEmpty(), mini?.data,
    downloadedPath()
)

private fun TdApi.File.downloadedPath() = local?.path?.takeIf { local.isDownloadingCompleted && it.isNotBlank() }

internal data class ArchivedMessage(
    val chatId: Long,
    val id: Long,
    val senderId: Long,
    val senderIsUser: Boolean,
    val date: Int,
    val editDate: Int,
    val contentAt: Int,
    val outgoing: Boolean,
    val channel: Boolean,
    val canCopy: Boolean,
    val signature: String,
    val content: ArchiveContent,
    val deletedAt: Int = 0
) {
    val versionTime get() = maxOf(date, editDate, contentAt)
}

internal fun TdApi.Message.archivedMessage(): ArchivedMessage {
    val user = senderId as? TdApi.MessageSenderUser
    return ArchivedMessage(
        chatId, id, user?.userId ?: (senderId as? TdApi.MessageSenderChat)?.chatId ?: 0L,
        user != null, date, editDate, 0, isOutgoing, isChannelPost, canBeSaved,
        authorSignature.orEmpty(), content.archiveContent()
    )
}

internal fun shouldArchiveDeletion(permanent: Boolean, fromCache: Boolean): Boolean = permanent && !fromCache

internal fun ArchiveContent.sameAs(other: ArchiveContent): Boolean {
    fun ArchiveContent.withoutCache() = copy(
        media = media?.copy(fileId = 0, sourcePath = null, localPath = null, alternates = emptyList())
    )
    return ArchiveCodec.encode(withoutCache()).contentEquals(ArchiveCodec.encode(other.withoutCache()))
}
