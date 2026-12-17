package dev.tgclient.messages

import dev.tgclient.td.TdClient
import org.drinkless.tdlib.TdApi

internal data class MessageEdit(
    val message: TdApi.Message,
    val original: TdApi.FormattedText,
    val caption: Boolean,
    val aboveMedia: Boolean = false
) {
    val id get() = message.id

    suspend fun apply(client: TdClient, text: TdApi.FormattedText) {
        if (caption) {
            client.send(TdApi.EditMessageCaption(message.chatId, id, message.replyMarkup, text, aboveMedia))
        } else {
            val content = TdApi.InputMessageText(text, null, false)
            client.send(TdApi.EditMessageText(message.chatId, id, message.replyMarkup, content))
        }
    }
}

internal fun TdApi.Message.editTarget(content: TdApi.MessageContent = this.content): MessageEdit? {
    if (!isOutgoing || sendingState != null) return null
    return when (content) {
        is TdApi.MessageText -> MessageEdit(this, content.text, caption = false)
        is TdApi.MessagePhoto -> MessageEdit(this, content.caption, true, content.showCaptionAboveMedia)
        is TdApi.MessageVideo -> MessageEdit(this, content.caption, true, content.showCaptionAboveMedia)
        is TdApi.MessageAnimation -> MessageEdit(this, content.caption, true, content.showCaptionAboveMedia)
        is TdApi.MessageAudio -> MessageEdit(this, content.caption, true)
        is TdApi.MessageDocument -> MessageEdit(this, content.caption, true)
        is TdApi.MessageVoiceNote -> MessageEdit(this, content.caption, true)
        is TdApi.MessagePaidMedia -> MessageEdit(this, content.caption, true, content.showCaptionAboveMedia)
        is TdApi.MessageWidget -> MessageEdit(this, content.caption, true, content.showCaptionAboveMedia)
        is TdApi.MessageInvoice -> content.paidMediaCaption?.let { MessageEdit(this, it, true) }
        else -> null
    }
}

// TDLib and Compose both measure offsets in UTF-16. Apply each input change to the current
// ranges so two separate edits do not erase formatting on the unchanged text between them.
internal fun TdApi.FormattedText.replacingText(
    next: String, editStart: Int = -1, editEnd: Int = -1
): TdApi.FormattedText {
    if (text == next) return this
    if (entities.isEmpty()) return TdApi.FormattedText(next, emptyArray())
    val delta = next.length - text.length
    val preferredEnd = editEnd + delta
    val matchesSelection = editStart in 0..editEnd && editEnd <= text.length &&
        preferredEnd in editStart..next.length &&
        text.regionMatches(0, next, 0, editStart) &&
        text.regionMatches(editEnd, next, preferredEnd, text.length - editEnd)
    val start = if (matchesSelection) editStart else text.commonPrefixWith(next).length
    val end = if (matchesSelection) editEnd else {
        val suffix = text.substring(start).commonSuffixWith(next.substring(start)).length
        text.length - suffix
    }
    val nextEnd = end + delta
    val updated = entities.mapNotNull { entity ->
        val from = entity.offset
        val to = from + entity.length
        val type = entity.type
        when {
            to <= start -> entity
            from >= end -> TdApi.TextEntity(from + delta, entity.length, type)
            type is TdApi.TextEntityTypeCustomEmoji || type is TdApi.TextEntityTypeMentionName -> null
            else -> {
                val newFrom = if (from <= start) from else nextEnd
                val newTo = if (to >= end) to + delta else start
                if (newTo <= newFrom) null else TdApi.TextEntity(newFrom, newTo - newFrom, type)
            }
        }
    }.sortedWith(compareBy<TdApi.TextEntity> { it.offset }.thenByDescending { it.length })
    return TdApi.FormattedText(next, updated.toTypedArray())
}
