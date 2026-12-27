package dev.tgclient.chats

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentListOf
import org.drinkless.tdlib.TdApi

@JvmInline
internal value class ChatListId(val value: Int) {
    fun toTdList(): TdApi.ChatList = when (this) {
        Main -> TdApi.ChatListMain()
        Archive -> TdApi.ChatListArchive()
        else -> TdApi.ChatListFolder(value)
    }

    companion object {
        val Main = ChatListId(0)
        val Archive = ChatListId(-1)

        fun from(list: TdApi.ChatList): ChatListId? = when (list) {
            is TdApi.ChatListMain -> Main
            is TdApi.ChatListArchive -> Archive
            is TdApi.ChatListFolder -> ChatListId(list.chatFolderId)
            else -> null
        }
    }
}

@Immutable
internal data class ChatFolderTab(
    val id: ChatListId,
    val label: String,
    val icon: Int?,
    val colorId: Int = -1,
    val unread: Int = 0,
    val unreadUnmuted: Int = 0
)

@Immutable
internal data class ChatRow(
    val id: Long,
    val title: String,
    val preview: String,
    val time: String,
    val avatar: ChatAvatar,
    val unread: String?,
    val muted: Boolean,
    val pinned: Boolean,
    val draft: Boolean,
    val archived: Boolean,
    val unreadChannel: Boolean = false,
    val previewThumbnail: PreviewThumbnail? = null,
    val previewAccent: IntRange? = null,
    val unreadReactions: Int = 0,
    val unreadCount: Int = 0,
    val unreadMentions: Int = 0,
    val blocked: Boolean = false,
    /** A group or a channel: deleting it means leaving it. */
    val leavable: Boolean = false,
    val deletableForAll: Boolean = false
)

@Immutable
data class ChatAvatar(val fileId: Int?, val initials: String, val colorIndex: Int, val saved: Boolean = false)

@Immutable
internal data class ChatFolderPage(
    val rows: ImmutableList<ChatRow> = persistentListOf(),
    val loading: Boolean = true,
    val error: String? = null
)

@Immutable
internal data class ChatListState(
    val connectionStatus: Int? = null,
    val selected: ChatListId = ChatListId.Main,
    val folders: ImmutableList<ChatFolderTab> = persistentListOf(),
    val pages: ImmutableMap<ChatListId, ChatFolderPage> = persistentMapOf()
) {
    val page get() = pages[selected] ?: emptyFolderPage

    fun page(id: ChatListId) = pages[id] ?: emptyFolderPage
}

private val emptyFolderPage = ChatFolderPage()

internal fun TdApi.Chat.isSavedMessages(myId: Long): Boolean =
    myId != 0L && (type as? TdApi.ChatTypePrivate)?.userId == myId

internal fun List<ChatRow>.nextUnreadChannel(chatId: Long): ChatRow? {
    val current = indexOfFirst { it.id == chatId }
    for (index in current + 1 until size) {
        if (this[index].unreadChannel) return this[index]
    }
    for (index in 0 until current) {
        if (this[index].unreadChannel) return this[index]
    }
    return null
}
