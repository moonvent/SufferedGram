package dev.tgclient.chats

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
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
    val icon: Int,
    val colorId: Int = -1,
    val unread: Int = 0,
    val unreadUnmuted: Int = 0
)

@Immutable
data class ChatRow(
    val id: Long,
    val title: String,
    val preview: String,
    val time: String,
    val avatar: ChatAvatar,
    val unread: String?,
    val muted: Boolean,
    val pinned: Boolean,
    val draft: Boolean,
    val archived: Boolean
)

@Immutable
data class ChatAvatar(val fileId: Int?, val initials: String, val colorIndex: Int)

@Immutable
internal data class ChatListState(
    val rows: ImmutableList<ChatRow> = persistentListOf(),
    val loading: Boolean = true,
    val error: String? = null,
    val connectionStatus: Int? = null,
    val selected: ChatListId = ChatListId.Main,
    val folders: ImmutableList<ChatFolderTab> = persistentListOf()
)
