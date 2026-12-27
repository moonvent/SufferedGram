package dev.tgclient.chats

internal enum class ChatAction {
    Mute, MarkRead, MarkUnread, Pin, Unpin, Archive, Unarchive,
    /** Takes the chat out of the list with its messages. Leaves groups and channels. */
    Delete,
    /** [Delete] that also deletes the messages for the other person of a private chat. */
    DeleteForAll,
    Block, Unblock
}

internal class ChatSelection(val rows: List<ChatRow>) {
    val ids: Set<Long> = rows.mapTo(linkedSetOf()) { it.id }
    val count = ids.size
    val allMuted = rows.all { it.muted }
    val readAction = if (rows.any { it.unread != null }) ChatAction.MarkRead else ChatAction.MarkUnread
    val pinAction = if (rows.all { it.pinned }) ChatAction.Unpin else ChatAction.Pin
    val archiveAction = if (rows.all { it.archived }) ChatAction.Unarchive else ChatAction.Archive
    /** Only people can be blocked: null when a group, a channel or Saved Messages is selected too. */
    val blockAction = when {
        rows.any { it.leavable || it.avatar.saved } -> null
        rows.all { it.blocked } -> ChatAction.Unblock
        else -> ChatAction.Block
    }
}
