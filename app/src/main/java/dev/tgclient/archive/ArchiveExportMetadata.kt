package dev.tgclient.archive

import org.json.JSONArray
import org.drinkless.tdlib.TdApi

internal data class ArchiveForward(val id: Long, val user: Boolean, val label: String = "")

internal data class ArchiveReply(val chatId: Long, val id: Long, val quote: ArchiveContent?)

internal data class ArchiveReaction(val type: Int, val emoji: String, val count: Int)

internal data class ArchiveExportMetadata(
    val reply: ArchiveReply? = null,
    val forward: ArchiveForward? = null,
    val reactions: List<ArchiveReaction> = emptyList()
)

internal fun TdApi.Message.exportMetadata(): ArchiveExportMetadata {
    val reply = (replyTo as? TdApi.MessageReplyToMessage)?.let {
        val quote = it.quote?.text?.takeIf { text -> text.text.isNotBlank() }
        val content = quote?.let { text -> ArchiveContent(TdApi.MessageText.CONSTRUCTOR, text) }
            ?: it.content?.archiveContent()?.copy(media = null)
        ArchiveReply(if (it.chatId == 0L) chatId else it.chatId, it.messageId, content)
    }
    val forward = when (val origin = forwardInfo?.origin) {
        is TdApi.MessageOriginUser -> ArchiveForward(origin.senderUserId, true)
        is TdApi.MessageOriginHiddenUser -> ArchiveForward(0L, false, origin.senderName)
        is TdApi.MessageOriginChat -> ArchiveForward(origin.senderChatId, false, origin.authorSignature.orEmpty())
        is TdApi.MessageOriginChannel -> ArchiveForward(origin.chatId, false, origin.authorSignature.orEmpty())
        else -> null
    }
    return ArchiveExportMetadata(reply, forward, interactionInfo?.reactions.archiveReactions())
}

internal fun TdApi.MessageReactions?.archiveReactions(): List<ArchiveReaction> = this?.reactions.orEmpty().mapNotNull { reaction ->
    when (val type = reaction.type) {
        is TdApi.ReactionTypeEmoji -> ArchiveReaction(type.constructor, type.emoji, reaction.totalCount)
        is TdApi.ReactionTypeCustomEmoji, is TdApi.ReactionTypePaid ->
            ArchiveReaction(type.constructor, "", reaction.totalCount)
        else -> null
    }
}

internal fun List<ArchiveReaction>.encodeReactions(): String = JSONArray().apply {
    for ((type, emoji, count) in this@encodeReactions) put(JSONArray().put(type).put(emoji).put(count))
}.toString()

internal fun String.decodeReactions(): List<ArchiveReaction> {
    val entries = JSONArray(this)
    return List(entries.length()) { index ->
        val entry = entries.getJSONArray(index)
        ArchiveReaction(entry.getInt(0), entry.getString(1), entry.getInt(2))
    }
}
