package dev.tgclient.messages

import dev.tgclient.archive.ArchivedMessage
import dev.tgclient.td.TdException
import kotlinx.coroutines.flow.map
import org.drinkless.tdlib.TdApi

/** Photos and videos of the chat for the full-screen viewer. */
internal class ChatMediaSource(chat: OpenChat) : OpenChatPart(chat) {
    private val clock by lazy(LazyThreadSafetyMode.NONE) { MessageClock(context) }

    suspend fun seed(tap: MediaTap): List<ViewerMedia> = onSession {
        tap.archivedVersion?.let { version ->
            return@onSession listOfNotNull(archivedViewerMedia(version, tap.thumbnail))
        }
        if (tap.richMediaId != null) {
            val item = timeline[chat.current(tap.messageId)] ?: return@onSession emptyList()
            val message = item.message
            val visuals = item.body().richPage?.visuals.orEmpty()
            if (message.selfDestructType != null || visuals.none { it.id == tap.richMediaId }) return@onSession emptyList()
            val signature = message.authorSignature.takeIf { it.isNotBlank() }
            val senderKey = item.sender.takeIf { signature == null }
            val sender = signature ?: people.cachedName(senderKey) ?: chat.title
            val date = clock.dateTime(message.date)
            return@onSession visuals.map { visual ->
                ViewerMedia(
                    visual.id, sender, senderKey, date,
                    if (visual.id == tap.richMediaId) tap.thumbnail else visual.image,
                    visual.fileId, visual.mime, visual.fileName, visual.motion, visual.loop,
                    previewOnly = false, canSave = message.canBeSaved, isPhoto = visual.isPhoto,
                    sourceMessageId = message.id, streamSize = visual.streamSize, silentLoop = visual.silentLoop
                )
            }
        }
        (tap.albumIds + tap.messageId).distinct().sorted().mapNotNull { id ->
            val item = timeline[chat.current(id)] ?: return@mapNotNull unloaded(id, tap.thumbnail.takeIf { id == tap.messageId })
            val image = if (id == tap.messageId) tap.thumbnail else item.body().image
            val archived = item.archived
            if (archived != null && image != null) {
                archivedViewerMedia(archived, image)?.copy(albumId = item.album)
            } else viewerMedia(item.message, item.content, image)
        }
    }

    /** A message that the list of all media found and the feed has not loaded. */
    private suspend fun unloaded(id: Long, thumbnail: MediaImage?): ViewerMedia? {
        if (id in deleted) return null
        val message = try {
            client.send(TdApi.GetMessage(chatId, id))
        } catch (_: TdException) {
            return null
        }
        val image = thumbnail ?: chat.formatting.viewerImage(message.content, message.mediaAlbumId != 0L)
        return viewerMedia(message, message.content, image)
    }

    private fun archivedViewerMedia(message: ArchivedMessage, image: MediaImage): ViewerMedia? {
        val path = message.content.media?.localPath ?: return null
        val kind = message.content.kind
        val animation = kind == TdApi.MessageAnimation.CONSTRUCTOR
        val gif = animation && path.endsWith(".gif", ignoreCase = true)
        val motion = kind == TdApi.MessageVideo.CONSTRUCTOR || animation && !gif
        val sender = SenderKey(message.senderId, message.senderIsUser)
        return ViewerMedia(
            message.id, message.signature.ifBlank { chat.title }, sender.takeIf { message.signature.isBlank() },
            clock.dateTime(message.date), image, null,
            if (gif) "image/gif" else if (motion) "video/mp4" else "image/jpeg", "",
            motion, animation, previewOnly = false, canSave = message.canCopy,
            archivedPath = path, isPhoto = kind == TdApi.MessagePhoto.CONSTRUCTOR, caption = message.content.text
        )
    }

    suspend fun page(from: Long, newer: Boolean): ViewerPage = onSession {
        val result = client.send(TdApi.SearchChatMessages(
            chatId, threadTopic, "", null, from, if (newer) -viewerPageSize else 0,
            viewerPageSize + 1, TdApi.SearchMessagesFilterPhotoAndVideo()
        ))
        val messages = result.messages.filter { if (newer) it.id > from else it.id <= from }
        val items = messages.mapNotNull { message ->
            if (message.id in deleted) null else {
                val image = chat.formatting.viewerImage(message.content, message.mediaAlbumId != 0L)
                viewerMedia(message, message.content, image)
            }
        }
        ViewerPage(items, result.nextFromMessageId, messages.maxOfOrNull { it.id })
    }

    suspend fun sender(media: ViewerMedia): String = onSession {
        val key = media.senderKey ?: return@onSession media.sender
        people.cachedName(key)?.let { return@onSession it }
        try {
            if (key.user) {
                val user = client.send(TdApi.GetUser(key.id))
                listOf(user.firstName, user.lastName).filter(String::isNotBlank).joinToString(" ").ifBlank { media.sender }
            } else client.send(TdApi.GetChat(key.id)).title.ifBlank { media.sender }
        } catch (_: TdException) {
            media.sender
        }
    }

    suspend fun canSave(id: Long): Boolean = onSession {
        id !in deleted && client.send(TdApi.GetMessageProperties(chatId, id)).canBeSaved
    }

    suspend fun canReply(target: ViewerVideoReply): Boolean = onSession {
        try {
            target.messageId !in deleted && client.send(TdApi.GetMessageProperties(chatId, target.messageId)).canBeReplied
        } catch (_: TdException) {
            false
        }
    }

    private fun viewerMedia(message: TdApi.Message, content: TdApi.MessageContent, image: MediaImage?): ViewerMedia? {
        if (image == null || message.selfDestructType != null) return null
        val source = content.viewerSource() ?: return null
        archive.seen(arrayOf(message))
        files.track(source.file)
        val signature = message.authorSignature.takeIf { it.isNotBlank() }
        val senderKey = message.senderId.senderKey().takeIf { signature == null }
        val sender = signature ?: people.cachedName(senderKey) ?: chat.title
        return ViewerMedia(
            message.id, sender, senderKey, clock.dateTime(message.date), image, source.file.id, source.mime, source.name,
            source.motion, source.loop, source.previewOnly, message.canBeSaved,
            attachment = if (content is TdApi.MessageDocument) FileAttachment(
                fileId = source.file.id,
                name = source.name,
                mime = source.mime,
                size = source.file.size.takeIf { it > 0 } ?: source.file.expectedSize,
                canExport = message.canBeSaved
            ) else null,
            isPhoto = content is TdApi.MessagePhoto, streamSize = source.streamSize, caption = content.formattedText(),
            videoReply = if (content is TdApi.MessageVideo && message.sendingState == null && message.schedulingState == null) {
                ViewerVideoReply(message.id, message.topicId)
            } else null,
            albumId = message.mediaAlbumId
        )
    }
}
