package dev.tgclient.chats

internal enum class ChatAction {
    Mute, MarkRead, MarkUnread, Pin, Unpin, Archive, Unarchive
}

internal class ChatSelection(rows: List<ChatRow>) {
    val ids: Set<Long> = rows.mapTo(linkedSetOf()) { it.id }
    val count = ids.size
    val allMuted = rows.all { it.muted }
    val readAction = if (rows.any { it.unread != null }) ChatAction.MarkRead else ChatAction.MarkUnread
    val pinAction = if (rows.all { it.pinned }) ChatAction.Unpin else ChatAction.Pin
    val archiveAction = if (rows.all { it.archived }) ChatAction.Unarchive else ChatAction.Archive
}
