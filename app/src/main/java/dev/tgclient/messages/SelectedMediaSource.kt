package dev.tgclient.messages

import dev.tgclient.td.TdException
import kotlinx.coroutines.flow.map
import org.drinkless.tdlib.TdApi

/**
 * Finds the files of selected messages. [isLoaded] tells whether the feed holds everything between two messages with
 * their neighbours, so an album there has no parts that are still to be loaded.
 */
internal class SelectedMediaSource(
    chat: OpenChat,
    private val rows: () -> List<MessageRow>,
    private val latestId: () -> Long,
    private val isLoaded: (first: Long, last: Long) -> Boolean
) : OpenChatPart(chat) {

    suspend fun messages(selection: List<MessageRow>): List<SelectedMediaMessage> = onSession {
        val selected = LinkedHashMap<Long, SelectedMediaMessage>()
        val albumIds = selection.mapNotNull { it.mediaAlbumId.takeUnless { id -> id == 0L } }.toSet()
        val visibleParts = if (albumIds.isEmpty()) emptyList() else {
            rows().filter { it.mediaAlbumId in albumIds }
        }
        val albums = (selection + visibleParts).filter { it.mediaAlbumId != 0L }.groupBy(MessageRow::mediaAlbumId)
        for (row in selection) {
            for (original in row.messageIds) {
                val id = chat.current(original)
                selected[id] = SelectedMediaMessage(id, row.deleted)
            }
        }
        for ((albumId, parts) in albums) {
            val ids = parts.flatMap(MessageRow::messageIds).map { chat.current(it) }.distinct().sorted()
            for (id in ids) selected.putIfAbsent(id, SelectedMediaMessage(id, false))
            val loaded = ids.all(timeline::contains) &&
                isLoaded(ids.first(), ids.last())
            if (ids.size >= 10 || loaded) continue
            val anchor = ids[ids.size / 2]
            val members = ids.toHashSet()
            suspend fun loadMembers(from: Long, offset: Int, limit: Int): Array<TdApi.Message> {
                val page = try {
                    client.send(TdApi.GetChatHistory(chatId, from, offset, limit, false)).messages
                } catch (_: TdException) {
                    // Items present in the feed are still available to save.
                    return emptyArray()
                }
                for (message in page) {
                    if (message.mediaAlbumId == albumId && message.id !in deleted) {
                        members.add(message.id)
                        selected[message.id] = SelectedMediaMessage(message.id, false, message)
                    }
                }
                return page
            }
            val page = loadMembers(anchor, -10, 20)
            // TDLib can return a short cached page at a history boundary.
            val newest = page.firstOrNull()
            if (members.size < 10 && newest?.mediaAlbumId == albumId && newest.id < latestId()) {
                loadMembers(newest.id, -10, 10)
            }
            var oldest = page.lastOrNull()
            while (members.size < 10 && oldest?.mediaAlbumId == albumId) {
                val next = loadMembers(oldest.id, 0, 10).lastOrNull()
                if (next == null || next.id >= oldest.id) break
                oldest = next
            }
        }
        selected.values.toList()
    }

    suspend fun file(selected: SelectedMediaMessage): SelectedMediaFile? = onSession {
        val id = chat.current(selected.id)
        val item = timeline[id]
        val archived = item?.archived ?: if (selected.archived || id in deleted) {
            chat.archivedMessages(id, id).firstOrNull()
        } else null
        if (archived != null) {
            archived.selectedMediaFile()?.let { return@onSession it }
            val remoteId = archived.recoverableVideoNoteId() ?: return@onSession null
            val file = client.send(TdApi.GetRemoteFile(remoteId, TdApi.FileTypeVideoNote()))
            files.track(file)
            return@onSession SelectedMediaFile.Download(file, "", "video/mp4", gallery = true)
        }
        if (selected.archived || id in deleted) return@onSession null

        val message = item?.message ?: selected.message ?: client.send(TdApi.GetMessage(chatId, id))
        val canSave = message.selfDestructType == null &&
            client.send(TdApi.GetMessageProperties(chatId, id)).canBeSaved
        if (!canSave) return@onSession SelectedMediaFile.Protected
        if (id in deleted) return@onSession null
        (timeline[id]?.content ?: item?.content ?: message.content).selectedMediaFile()?.also {
            files.track(it.file)
        }
    }
}
