package dev.tgclient.messages

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.media.PlaybackItem

internal enum class MessageKind {
    Text, Photo, Album, Video, Animation, Voice, Circle, Sticker, Document, Audio,
    Location, Contact, Poll, Service, Other
}

internal enum class Delivery { Sending, Sent, Read, Failed }

@Immutable
internal data class MessageRef(val chatId: Long, val id: Long)

@Immutable
internal data class ReplyPreview(val target: MessageRef?, val sender: String?, val text: String)

@Immutable
internal data class TextBlock(val text: AnnotatedString, val isCode: Boolean)

@Immutable
internal data class MediaImage(
    val fileId: Int?,
    val minithumbnail: MiniImage?,
    val aspectRatio: Float,
    val descriptionId: Int,
    val duration: String? = null,
    val hasSpoiler: Boolean = false,
    val wideFileId: Int? = null
)

// TDLib's JPEG data is copied once and is only passed to Coil for decoding.
@Immutable
internal class MiniImage(data: ByteArray) {
    internal val bytes = data.copyOf()
}

@Immutable
internal data class WebPreview(val site: String, val title: String, val url: String?)

@Immutable
internal data class VoiceContent(
    val fileId: Int,
    val durationMs: Long,
    val waveform: IntArray,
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
    val blocks: List<TextBlock> = emptyList(),
    val image: MediaImage? = null,
    val title: String = "",
    val detail: String = "",
    val web: WebPreview? = null,
    val copyText: String = "",
    val voice: VoiceContent? = null,
    val videoNote: VideoNoteContent? = null
)

@Immutable
internal data class MessageRow(
    val id: Long,
    val messageIds: List<Long>,
    val kind: MessageKind,
    val body: MessageBody,
    val album: List<MediaImage>,
    val albumBodies: List<MessageBody>,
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
    val time: String,
    val signature: String?,
    val edited: Boolean,
    val pinned: Boolean,
    val delivery: Delivery?,
    val views: String?,
    val viewsDescription: String?,
    val canCopy: Boolean,
    val playbackItem: PlaybackItem?
)

@Immutable
internal data class ScrollTarget(val request: Int, val index: Int)

@Immutable
internal data class UnreadBadge(val count: String, val jumpDescription: String)

@Immutable
internal data class MessageFeedState(
    val title: String,
    val rows: List<MessageRow> = emptyList(),
    val loading: Boolean = true,
    val hasOlder: Boolean = false,
    val hasNewer: Boolean = false,
    val unread: UnreadBadge? = null,
    val scrollTarget: ScrollTarget? = null,
    val error: Int? = null,
    val playbackQueue: List<PlaybackItem> = emptyList()
)

@Immutable
internal data class ComposerState(
    val ready: Boolean = false,
    val allowed: Boolean = false,
    val voiceAllowed: Boolean = false,
    val videoNoteAllowed: Boolean = false,
    val initialText: String = "",
    val reply: ReplyPreview? = null,
    val sending: Boolean = false,
    val accepted: Int = 0,
    val sendError: String? = null
)
