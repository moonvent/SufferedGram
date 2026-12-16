package dev.tgclient.chats

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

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
    val draft: Boolean
)

@Immutable
data class ChatAvatar(val fileId: Int?, val initials: String, val colorIndex: Int)

@Immutable
data class ChatListState(
    val rows: ImmutableList<ChatRow> = persistentListOf(),
    val loading: Boolean = true,
    val error: String? = null,
    val connectionStatus: Int? = null
)
