package dev.tgclient.messages

import dev.tgclient.media.LoopingMedia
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
internal data class MessageRef(
    val chatId: Long,
    val id: Long,
    val openInThread: Boolean = false,
    // Only for a jump: the fragment to mark on arrival. Keys of reply lookups never carry it.
    val quote: QuoteRange? = null
)

@Immutable
internal data class ReplyPreview(
    val target: MessageRef?,
    val sender: String?,
    val text: String,
    /** The fragment the sender chose; [text] then shows it, with its line breaks. */
    val quote: QuoteRange? = null,
    /** Whose profile the name opens. */
    val author: SenderKey? = null
)

/**
 * Who wrote a forwarded message first and when; [target] opens the original where that is possible, otherwise the name
 * opens the profile of [author].
 */
@Immutable
internal data class ForwardOrigin(val label: String?, val time: String?, val target: MessageRef?, val author: SenderKey? = null)

/** A part of the shown text: offsets in UTF-16 units, [end] not included. */
@Immutable
internal data class TextSpan(val start: Int, val end: Int)

/** One piece of a message's text. [start] and [added], the link addresses this app put in, are places in the whole shown text. */
@Immutable
internal data class TextBlock(
    val text: AnnotatedString,
    val isCode: Boolean,
    val timestampSourceId: Long? = null,
    val isQuote: Boolean = false,
    val start: Int = 0,
    val messageId: Long? = null,
    val added: ImmutableList<TextSpan> = persistentListOf()
) {
    /** Where the character at [offset] of this block is in the text as it was sent. */
    fun sourceOffset(offset: Int): Int {
        val shown = start + offset
        return shown - added.sumOf { (minOf(shown, it.end) - it.start).coerceAtLeast(0) }
    }

    /** The part of the block without the added addresses. A part that is nothing but an address stays. */
    fun copyText(from: Int, to: Int): String {
        if (added.isEmpty()) return text.text.substring(from, to)
        val own = buildString {
            for (i in from until to) if (added.none { start + i in it.start until it.end }) append(text.text[i])
        }
        return own.ifBlank { text.text.substring(from, to).trim(' ', '[', ']') }
    }
}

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
    /** A saved video whose first picture stands in for a thumbnail. */
    val archivedVideo: String? = null,
    val viewerMessageId: Long? = null,
    val originalAspectRatio: Float = aspectRatio,
    val fullSizeFileId: Int? = null,
    val loop: LoopingMedia? = null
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

/** Paid media before the purchase: the blurred preview of the first item, how many there are, and the price in Stars. */
@Immutable
internal data class LockedMedia(val price: Long, val preview: MediaImage, val label: String)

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
    val locked: LockedMedia? = null,
    val poll: PollState? = null,
    val place: MessagePlace? = null,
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
    val forwarded: ForwardOrigin?,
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
    /** Sent, or kept after it was deleted. */
    val deletable: Boolean,
    val actionId: Long,
    val reactions: ImmutableList<ReactionChip>,
    val playbackItem: PlaybackItem?,
    val entrance: MessageEntrance? = null,
    val mediaAlbumId: Long = 0L,
    val botKeyboard: InlineBotKeyboard? = null,
    /** The bot behind the buttons inside a post. */
    val botId: Long? = null,
    val threadFooter: ThreadFooter? = null,
    val albumPlaybackItems: ImmutableList<PlaybackItem> = persistentListOf(),
    /** Who wrote an incoming message of a group. */
    val author: SenderKey? = null
)

/** Where a scroll puts its message: at the newest edge, in the middle, or with its first line at the top of the screen. */
internal enum class ScrollAlign { Latest, Center, Top }

@Immutable
internal data class ScrollTarget(
    val request: Int, val index: Int, val highlightId: Long?, val align: ScrollAlign, val quote: QuoteRange? = null
)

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
    val unreadMentions: Int = 0,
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
    val reply: ReplyPreview? = null,
    val sending: Boolean = false,
    /** Round videos being cropped or split before they are sent. The composer stays usable meanwhile. */
    val preparingNotes: Int = 0,
    val accepted: Int = 0,
    /** How many attachments of the last send were left, when an album after the first one failed. */
    val unsent: Int = 0,
    val edit: MessageEdit? = null,
    val editError: Boolean = false,
    val sendError: String? = null,
    /** The private chat partner's name when they refuse voice and video messages. */
    val notesRefusedBy: String? = null,
    /** The private chat partner's name when only Premium users may start a chat with them. */
    val premiumOnlyPartner: String? = null,
    /** Stars that each message costs here; 0 when writing is free. */
    val messagePrice: Long = 0L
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
