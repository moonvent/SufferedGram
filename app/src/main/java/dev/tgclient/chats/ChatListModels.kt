package dev.tgclient.chats

import androidx.compose.runtime.Immutable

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
    val rows: List<ChatRow> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null
)
