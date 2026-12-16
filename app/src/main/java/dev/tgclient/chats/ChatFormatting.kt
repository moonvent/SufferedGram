package dev.tgclient.chats

import dev.tgclient.td.toFormattedText
import android.content.Context
import dev.tgclient.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.drinkless.tdlib.TdApi

private val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val weekdayFormat = DateTimeFormatter.ofPattern("EEE")
private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)
private val whitespace = Regex("[\\s\\p{Z}\\u0085]+")

internal fun singleLine(text: String): String = text.replace(whitespace, " ").trim()

internal data class ChatClock(val zone: ZoneId, val today: LocalDate = LocalDate.now(zone), val locale: Locale = Locale.getDefault()) {

    fun time(epochSeconds: Int): String {
        if (epochSeconds <= 0) return ""
        val timestamp = Instant.ofEpochSecond(epochSeconds.toLong()).atZone(zone)
        val date = timestamp.toLocalDate()
        return when {
            date == today -> timestamp.format(timeFormat.withLocale(locale))
            date > today.minusDays(7) && date < today -> timestamp.format(weekdayFormat.withLocale(locale))
            else -> timestamp.format(dateFormat.withLocale(locale))
        }
    }
}

internal fun chatInitials(context: Context, title: String): String {
    val first = title.indexOfFirst { !it.isWhitespace() }
    if (first < 0) return context.getString(R.string.avatar_unknown)
    val second = title.indexOf(' ', first).let { if (it >= 0) it + 1 else -1 }
    return buildString {
        appendCodePoint(title.codePointAt(first))
        if (second in title.indices) appendCodePoint(title.codePointAt(second))
    }.uppercase(Locale.getDefault())
}

internal fun TdApi.FormattedText.previewText(context: Context): String {
    if (entities.none { it.type is TdApi.TextEntityTypeSpoiler }) return text
    val mask = context.getString(R.string.message_spoiler_mask).first()
    val masked = StringBuilder(text)
    for (entity in entities) {
        if (entity.type !is TdApi.TextEntityTypeSpoiler) continue
        val start = entity.offset.coerceIn(0, text.length)
        val end = (entity.offset.toLong() + entity.length).coerceIn(start.toLong(), text.length.toLong()).toInt()
        for (index in start until end) if (!masked[index].isWhitespace()) masked.setCharAt(index, mask)
    }
    return masked.toString()
}

internal fun TdApi.DraftMessage.preview(context: Context): String =
    when (val input = content) {
        is TdApi.DraftMessageContentText -> singleLine(input.text.previewText(context))
        is TdApi.DraftMessageContentVideoNote -> context.getString(R.string.video_note)
        is TdApi.DraftMessageContentVoiceNote -> context.getString(R.string.voice_note)
        is TdApi.DraftMessageContentRichMessage, is TdApi.DraftMessageContentInputRichMessage ->
            context.getString(R.string.rich_text)
        else -> ""
    }.let { if (it.isEmpty()) context.getString(R.string.draft) else context.getString(R.string.draft_preview, it) }

internal fun TdApi.MessageContent.preview(context: Context): String = when (this) {
    is TdApi.MessageText -> singleLine(text.previewText(context))
    is TdApi.MessagePhoto, is TdApi.MessageExpiredPhoto -> context.getString(R.string.photo)
    is TdApi.MessageVideo, is TdApi.MessageExpiredVideo -> context.getString(R.string.video)
    is TdApi.MessageVoiceNote, is TdApi.MessageExpiredVoiceNote -> context.getString(R.string.voice_note)
    is TdApi.MessageVideoNote, is TdApi.MessageExpiredVideoNote -> context.getString(R.string.video_note)
    is TdApi.MessageSticker -> context.getString(R.string.sticker)
    is TdApi.MessageDocument -> context.getString(R.string.file)
    is TdApi.MessageAnimation -> context.getString(R.string.animation)
    is TdApi.MessageAudio -> context.getString(R.string.audio)
    is TdApi.MessagePaidMedia -> context.getString(R.string.paid_media)
    is TdApi.MessageRichMessage -> singleLine(message.toFormattedText().previewText(context))
        .ifEmpty { context.getString(R.string.rich_text) }
    is TdApi.MessageLocation, is TdApi.MessageVenue -> context.getString(R.string.location)
    is TdApi.MessageContact -> context.getString(R.string.contact)
    is TdApi.MessageAnimatedEmoji -> emoji
    is TdApi.MessageDice -> emoji
    is TdApi.MessagePoll -> context.getString(R.string.poll)
    is TdApi.MessageStory -> context.getString(R.string.story)
    is TdApi.MessageGame -> context.getString(R.string.game)
    is TdApi.MessagePinMessage -> context.getString(R.string.message_pinned)
    is TdApi.MessageBasicGroupChatCreate, is TdApi.MessageSupergroupChatCreate -> context.getString(R.string.chat_created)
    is TdApi.MessageChatChangeTitle -> context.getString(R.string.chat_title_changed)
    is TdApi.MessageChatChangePhoto, is TdApi.MessageChatDeletePhoto -> context.getString(R.string.chat_photo_changed)
    is TdApi.MessageChatAddMembers, is TdApi.MessageChatJoinByLink -> context.getString(R.string.chat_joined)
    is TdApi.MessageChatDeleteMember -> context.getString(R.string.chat_left)
    else -> context.getString(R.string.message_unsupported)
}
