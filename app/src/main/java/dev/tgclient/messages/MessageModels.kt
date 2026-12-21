package dev.tgclient.messages

import dev.tgclient.bots.InlineBotKeyboard
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.media.PlaybackItem
import dev.tgclient.media.PlaybackKey
import dev.tgclient.media.PlaybackKind
import dev.tgclient.media.VoiceSamples
import dev.tgclient.stickers.StickerContent
import java.security.MessageDigest
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

internal enum class MessageKind {
    Text, Photo, Album, Video, Animation, Voice, Circle, Sticker, Document, Audio,
    Location, Contact, Poll, Service, Other
}

internal enum class Delivery { Sending, Sent, Read, Failed }

@Immutable
internal data class MessageRef(val chatId: Long, val id: Long, val openInThread: Boolean = false)

@Immutable
internal data class ReplyPreview(val target: MessageRef?, val sender: String?, val text: String)

@Immutable
internal data class TextBlock(val text: AnnotatedString, val isCode: Boolean, val timestampSourceId: Long? = null)

@Immutable
internal data class MediaImage(
    val fileId: Int?,
    val minithumbnail: MiniImage?,
    val aspectRatio: Float,
    val descriptionId: Int,
    val duration: String? = null,
    val hasSpoiler: Boolean = false,
    val wideFileId: Int? = null,
    val archivedPath: String? = null,
    val viewerMessageId: Long? = null,
    val originalAspectRatio: Float = aspectRatio,
    val fullSizeFileId: Int? = null
)

// TDLib's JPEG data is copied once and is only passed to Coil for decoding.
@Immutable
internal class MiniImage(data: ByteArray) {
    private val bytes = data.copyOf()
    val cacheKey = "mini:" + MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    fun coilData(): Any = bytes
}

@Immutable
internal data class WebPreview(
    val site: String,
    val title: String,
    val url: String?,
    val description: String = "",
    val image: MediaImage? = null,
    // Large media spans the preview's width; otherwise it is a small square beside the text.
    val largeImage: Boolean = false,
    val imageAbove: Boolean = false
)

@Immutable
internal data class VoiceContent(
    val fileId: Int,
    val durationMs: Long,
    val waveform: VoiceSamples?,
    val listened: Boolean
)

@Immutable
internal data class VideoNoteContent(
    val fileId: Int,
    val durationMs: Long,
    val thumbnail: MediaImage,
    val viewed: Boolean
)

@Immutable
internal data class MessageBody(
    val kind: MessageKind,
    val blocks: ImmutableList<TextBlock> = persistentListOf(),
    val image: MediaImage? = null,
    val title: String = "",
    val detail: String = "",
    val web: WebPreview? = null,
    val copyText: String = "",
    val voice: VoiceContent? = null,
    val videoNote: VideoNoteContent? = null,
    val archivedPath: String? = null,
    val attachment: FileAttachment? = null,
    val summaryIcon: Int? = null,
    val sticker: StickerContent? = null,
    val richPage: RichPage? = null,
    val poll: PollState? = null,
    val audioDurationMs: Long? = null,
    val sourceMessageId: Long = 0
)

internal inline fun MessageBody.playbackItem(
    chatId: Long,
    messageId: Long,
    sender: () -> String
): PlaybackItem? {
    voice?.let {
        val key = PlaybackKey(chatId, messageId, PlaybackKind.Voice, archivedPath = archivedPath)
        return PlaybackItem(key, it.fileId, it.durationMs, sender(), archivedPath)
    }
    videoNote?.let {
        val key = PlaybackKey(chatId, messageId, PlaybackKind.VideoNote, archivedPath = archivedPath)
        return PlaybackItem(key, it.fileId, it.durationMs, sender(), archivedPath)
    }
    audioDurationMs?.let { duration ->
        val fileId = attachment?.fileId ?: return null
        return PlaybackItem(PlaybackKey(chatId, messageId, PlaybackKind.Audio), fileId, duration, sender())
    }
    return null
}

@Immutable
internal data class PendingUpload(val messageId: Long, val fileId: Int)

@Immutable
internal data class MessageRow(
    val id: Long,
    val messageIds: ImmutableList<Long>,
    val kind: MessageKind,
    val body: MessageBody,
    val album: ImmutableList<MediaImage>,
    val albumBodies: ImmutableList<MessageBody>,
    val uploads: ImmutableList<PendingUpload>,
    val outgoing: Boolean,
    val channel: Boolean,
    val connectedAbove: Boolean,
    val connectedBelow: Boolean,
    val date: String?,
    val unread: Boolean,
    val sender: String?,
    val senderColor: Int,
    val groupIncoming: Boolean,
    val avatar: ChatAvatar?,
    val reply: ReplyPreview?,
    val forwarded: String?,
    val forwardedTarget: MessageRef? = null,
    val canRecoverVideoNote: Boolean = false,
    val time: String,
    val signature: String?,
    val editedIds: ImmutableList<Long>,
    val deleted: Boolean,
    val pinned: Boolean,
    val sendMarks: Int,
    val delivery: Delivery?,
    val views: String?,
    val viewsDescription: String?,
    val canCopy: Boolean,
    val copySender: String,
    val copyDate: Int,
    val actionable: Boolean,
    val actionId: Long,
    val reactions: ImmutableList<ReactionChip>,
    val playbackItem: PlaybackItem?,
    val entrance: MessageEntrance? = null,
    val mediaAlbumId: Long = 0L,
    val botKeyboard: InlineBotKeyboard? = null,
    val threadFooter: ThreadFooter? = null,
    val albumPlaybackItems: ImmutableList<PlaybackItem> = persistentListOf()
)

@Immutable
internal data class ScrollTarget(val request: Int, val index: Int, val highlightId: Long?, val center: Boolean)

@Immutable
internal data class UnreadBadge(val count: String, val jumpDescription: String)

@Immutable
internal data class MessageFeedState(
    val title: String,
    val rows: ImmutableList<MessageRow> = persistentListOf(),
    val channel: Boolean = false,
    val loading: Boolean = true,
    val hasOlder: Boolean = false,
    val hasNewer: Boolean = false,
    val unread: UnreadBadge? = null,
    val unreadReactions: Int = 0,
    val scrollTarget: ScrollTarget? = null,
    val error: Int? = null,
    val playbackQueue: ImmutableList<PlaybackItem> = persistentListOf(),
    val lastReadInbox: Long = 0L
)

@Immutable
internal data class ComposerState(
    val ready: Boolean = false,
    val whenOnline: Boolean = false,
    val allowed: Boolean = false,
    val voiceAllowed: Boolean = false,
    val videoNoteAllowed: Boolean = false,
    val photosAllowed: Boolean = false,
    val videosAllowed: Boolean = false,
    val documentsAllowed: Boolean = false,
    val stickersAllowed: Boolean = false,
    val pollsAllowed: Boolean = false,
    val channelPoll: Boolean = false,
    val maxPollOptions: Int = defaultPollOptionCount,
    val maxPollPeriod: Int = 730 * 3600,
    val replyPlaceholder: String? = null,
    val initialText: String = "",
    val reply: ReplyPreview? = null,
    val sending: Boolean = false,
    val accepted: Int = 0,
    val edit: MessageEdit? = null,
    val editError: Boolean = false,
    val sendError: String? = null,
    /** The private chat partner's name when they refuse voice and video messages. */
    val notesRefusedBy: String? = null,
    /** The private chat partner's name when only Premium users may start a chat with them. */
    val premiumOnlyPartner: String? = null
) {
    val attachmentsAllowed get() = photosAllowed || videosAllowed || documentsAllowed
    val canSendEmptyReply get() = allowed && edit == null && reply?.target != null

    fun textToSend(text: String): String? = when {
        !allowed || edit != null -> null
        text.isNotBlank() -> text
        canSendEmptyReply -> "."
        else -> null
    }
}
