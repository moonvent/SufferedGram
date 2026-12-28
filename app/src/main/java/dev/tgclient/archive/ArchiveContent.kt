package dev.tgclient.archive

import dev.tgclient.files.downloadedPath
import dev.tgclient.td.toFormattedText
import dev.tgclient.ui.GeoPoint
import org.drinkless.tdlib.TdApi

internal data class ArchiveContent(
    val kind: Int,
    val text: TdApi.FormattedText? = null,
    val media: ArchiveMedia? = null,
    val title: String = "",
    val spoiler: Boolean = false,
    val pollOptions: List<ArchivePollOption> = emptyList(),
    val pollVoters: Int? = null
)

internal data class ArchivePollOption(val text: String, val voters: Int?)

internal data class ArchiveMedia(
    val width: Int,
    val height: Int,
    val duration: Int,
    val fileId: Int,
    val remoteId: String,
    val minithumbnail: ByteArray?,
    val sourcePath: String?,
    val localPath: String? = null,
    val alternates: List<ArchiveFile> = emptyList(),
    val waveform: ByteArray? = null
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
            val sizes = photo.archiveSizes()
            val size = sizes.firstOrNull()
            if (!isSecret && size != null) {
                media = size.photo.archiveMedia(size.width, size.height, mini = photo.minithumbnail).copy(
                    alternates = sizes.drop(1).map {
                        ArchiveFile(it.photo.archiveFileId(), it.photo.downloadedPath())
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
            media = voiceNote.voice.archiveMedia(duration = voiceNote.duration).copy(waveform = voiceNote.waveform)
        }
        is TdApi.MessageVideoNote -> if (!isSecret) {
            media = videoNote.video.archiveMedia(
                videoNote.length, videoNote.length, videoNote.duration, videoNote.minithumbnail
            )
        }
        is TdApi.MessagePaidMedia -> text = caption
        is TdApi.MessageWidget -> text = caption
        is TdApi.MessageInvoice -> {
            text = paidMediaCaption
            title = productInfo.title
        }
        is TdApi.MessageSticker -> {
            title = sticker.emoji
            media = sticker.sticker.archiveMedia(sticker.width, sticker.height)
        }
        is TdApi.MessageAnimatedEmoji -> title = emoji
        is TdApi.MessageDice -> title = emoji
        is TdApi.MessagePoll -> text = poll.question
        is TdApi.MessagePollOptionAdded -> text = this.text
        is TdApi.MessagePollOptionDeleted -> text = this.text
        is TdApi.MessageChecklist -> text = list.title
        // Not of a live location: every move would be kept as an edit.
        is TdApi.MessageLocation -> title = GeoPoint(location.latitude, location.longitude).text
        is TdApi.MessageVenue -> {
            val name = listOf(venue.title, venue.address).filter { !it.isNullOrBlank() }.joinToString(", ")
            val point = GeoPoint(venue.location.latitude, venue.location.longitude).text
            title = if (name.isEmpty()) point else "$name ($point)"
        }
    }
    val poll = (this as? TdApi.MessagePoll)?.poll
    val options = poll?.options?.map {
        ArchivePollOption(it.text.text, it.voterCount.takeIf { poll.canSeeResults })
    }.orEmpty()
    return ArchiveContent(constructor, text, media, title, spoiler, options, poll?.totalVoterCount)
}

private fun TdApi.File.archiveMedia(
    width: Int = 0,
    height: Int = 0,
    duration: Int = 0,
    mini: TdApi.Minithumbnail? = null
) = ArchiveMedia(
    width, height, duration, id, archiveFileId(), mini?.data,
    downloadedPath()
)

internal fun TdApi.File.archiveFileId(): String =
    remote?.id.orEmpty().ifBlank { remote?.uniqueId.orEmpty().asUniqueKey() }

internal fun TdApi.File.archiveFileKey(): String =
    remote?.uniqueId.orEmpty().asUniqueKey().ifBlank { archiveFileId() }

private fun String.asUniqueKey() = if (isBlank()) "" else "unique:$this"

private fun TdApi.Photo.archiveSizes() = sizes.sortedByDescending { it.width.toLong() * it.height }

internal fun TdApi.MessageContent.photoOrVideoFiles(): List<TdApi.File> = when (this) {
    is TdApi.MessagePhoto -> if (isSecret) emptyList() else photo.archiveSizes().map { it.photo }
    is TdApi.MessageVideoNote -> if (isSecret) emptyList() else listOf(videoNote.video)
    is TdApi.MessageVideo -> if (isSecret) emptyList() else listOf(video.video)
    else -> emptyList()
}

internal fun TdApi.MessageContent.retainedFiles(): List<TdApi.File> = when (this) {
    is TdApi.MessageVoiceNote -> listOf(voiceNote.voice)
    is TdApi.MessageDocument -> listOf(document.document)
    is TdApi.MessageAnimation -> if (isSecret) emptyList() else listOf(animation.animation)
    is TdApi.MessageAudio -> listOf(audio.audio)
    is TdApi.MessageSticker -> listOf(sticker.sticker)
    else -> photoOrVideoFiles()
}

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
    val deletedAt: Int = 0,
    val threadId: Long? = null
) {
    val versionTime get() = maxOf(date, editDate, contentAt)
}

internal fun TdApi.Message.archivedMessage(): ArchivedMessage {
    val user = senderId as? TdApi.MessageSenderUser
    return ArchivedMessage(
        chatId, id, user?.userId ?: (senderId as? TdApi.MessageSenderChat)?.chatId ?: 0L,
        user != null, date, editDate, 0, isOutgoing, isChannelPost, canBeSaved,
        authorSignature.orEmpty(), content.archiveContent(),
        threadId = (topicId as? TdApi.MessageTopicThread)?.messageThreadId
    )
}

internal fun shouldArchiveDeletion(permanent: Boolean, fromCache: Boolean): Boolean = permanent && !fromCache

// View-once media, auto-delete timers and secret chats must never be retained.
internal fun TdApi.Message.disappears(secretChat: Boolean): Boolean =
    selfDestructType != null || autoDeleteIn > 0.0 || secretChat

internal fun ArchiveContent.withKnownPollCounts(previous: ArchiveContent): ArchiveContent {
    if (pollOptions.none { it.voters == null } || pollOptions.map { it.text } != previous.pollOptions.map { it.text }) {
        return this
    }
    return copy(pollOptions = pollOptions.mapIndexed { index, option ->
        option.copy(voters = option.voters ?: previous.pollOptions[index].voters)
    })
}

internal fun ArchiveContent.sameAs(other: ArchiveContent): Boolean {
    fun ArchiveContent.withoutCache() = copy(
        media = media?.copy(fileId = 0, sourcePath = null, localPath = null, alternates = emptyList(), waveform = null)
    )
    // Places were kept without their coordinates at first. Knowing them now is not an edit.
    val placeKind = kind == TdApi.MessageLocation.CONSTRUCTOR || kind == TdApi.MessageVenue.CONSTRUCTOR
    if (placeKind && kind == other.kind && (title.isBlank() || other.title.isBlank())) return true
    return ArchiveCodec.encode(withoutCache()).contentEquals(ArchiveCodec.encode(other.withoutCache()))
}
