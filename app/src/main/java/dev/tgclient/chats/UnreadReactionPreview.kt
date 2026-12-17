package dev.tgclient.chats

internal fun hasUnreadReactions(count: Int): Boolean = count > 0

internal fun unreadReactionPreview(
    count: Int,
    observedAtMillis: Long?,
    lastMessageDate: Int,
    hasDraft: Boolean,
    preview: String?
): String? = preview?.takeIf {
    hasUnreadReactions(count) && observedAtMillis != null &&
        observedAtMillis > lastMessageDate * 1000L && !hasDraft
}
