package dev.tgclient.chats

import dev.tgclient.td.toFormattedText
import android.content.Context
import dev.tgclient.R
import dev.tgclient.ui.ClockFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.drinkless.tdlib.TdApi

private val weekdayFormat = DateTimeFormatter.ofPattern("EEE")
private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)
private val whitespace = Regex("[\\s\\p{Z}\\u0085]+")

internal fun singleLine(text: String): String = text.replace(whitespace, " ").trim()

internal data class ChatClock(
    val zone: ZoneId,
    val today: LocalDate = LocalDate.now(zone),
    val locale: Locale = Locale.getDefault(),
    val hour24: Boolean = ClockFormat.is24Hour
) {
    private val timeFormat = ClockFormat.timeFormatter(locale, hour24)

    fun time(epochSeconds: Int): String {
        if (epochSeconds <= 0) return ""
        val timestamp = Instant.ofEpochSecond(epochSeconds.toLong()).atZone(zone)
        val date = timestamp.toLocalDate()
        return when {
            date == today -> timestamp.format(timeFormat)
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
    is TdApi.MessageRichMessage -> singleLine(message.toFormattedText().previewText(context))
        .ifBlank { context.getString(R.string.rich_text) }
    else -> summaryLabel(context)
}
