package dev.tgclient.chats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoField
import java.util.Locale
import org.drinkless.tdlib.TdApi

private val russian = Locale.forLanguageTag("ru")
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", russian)
private val weekdayFormat = DateTimeFormatter.ofPattern("EE", russian)
private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.yy", russian)
private val whitespace = Regex("[\\s\\p{Z}\\u0085]+")

internal fun singleLine(text: String): String = text.replace(whitespace, " ").trim()

internal data class ChatClock(val zone: ZoneId, val today: LocalDate = LocalDate.now(zone)) {
    private val monday = today.with(ChronoField.DAY_OF_WEEK, 1)

    fun time(epochSeconds: Int): String {
        if (epochSeconds <= 0) return ""
        val timestamp = Instant.ofEpochSecond(epochSeconds.toLong()).atZone(zone)
        val date = timestamp.toLocalDate()
        return when {
            date == today -> timestamp.format(timeFormat)
            date >= monday && date < monday.plusWeeks(1) -> timestamp.format(weekdayFormat)
            else -> timestamp.format(dateFormat)
        }
    }
}

internal fun chatInitials(title: String): String {
    val first = title.indexOfFirst { !it.isWhitespace() }
    if (first < 0) return "?"
    val second = title.indexOf(' ', first).let { if (it >= 0) it + 1 else -1 }
    return buildString {
        appendCodePoint(title.codePointAt(first))
        if (second in title.indices) appendCodePoint(title.codePointAt(second))
    }.uppercase(russian)
}

internal fun TdApi.DraftMessage.preview(): String =
    when (val input = content) {
        is TdApi.DraftMessageContentText -> singleLine(input.text.text)
        is TdApi.DraftMessageContentVideoNote -> "Видеосообщение"
        is TdApi.DraftMessageContentVoiceNote -> "Голосовое сообщение"
        is TdApi.DraftMessageContentRichMessage, is TdApi.DraftMessageContentInputRichMessage ->
            "Форматированный текст"
        else -> ""
    }.let { if (it.isEmpty()) "Черновик" else "Черновик: $it" }

internal fun TdApi.MessageContent.preview(): String = when (this) {
    is TdApi.MessageText -> singleLine(text.text)
    is TdApi.MessagePhoto, is TdApi.MessageExpiredPhoto -> "Фото"
    is TdApi.MessageVideo, is TdApi.MessageExpiredVideo -> "Видео"
    is TdApi.MessageVoiceNote, is TdApi.MessageExpiredVoiceNote -> "Голосовое сообщение"
    is TdApi.MessageVideoNote, is TdApi.MessageExpiredVideoNote -> "Видеосообщение"
    is TdApi.MessageSticker -> "Стикер"
    is TdApi.MessageDocument -> "Файл"
    is TdApi.MessageAnimation -> "Анимация"
    is TdApi.MessageAudio -> "Аудио"
    is TdApi.MessagePaidMedia -> "Платные медиа"
    is TdApi.MessageRichMessage -> "Форматированный текст"
    is TdApi.MessageLocation, is TdApi.MessageVenue -> "Местоположение"
    is TdApi.MessageContact -> "Контакт"
    is TdApi.MessageAnimatedEmoji -> emoji
    is TdApi.MessageDice -> emoji
    is TdApi.MessagePoll -> "Опрос"
    is TdApi.MessageStory -> "История"
    is TdApi.MessageGame -> "Игра"
    is TdApi.MessagePinMessage -> "Сообщение закреплено"
    is TdApi.MessageBasicGroupChatCreate, is TdApi.MessageSupergroupChatCreate -> "Чат создан"
    is TdApi.MessageChatChangeTitle -> "Название чата изменено"
    is TdApi.MessageChatChangePhoto, is TdApi.MessageChatDeletePhoto -> "Фото чата изменено"
    is TdApi.MessageChatAddMembers, is TdApi.MessageChatJoinByLink -> "Новые участники"
    is TdApi.MessageChatDeleteMember -> "Участник покинул чат"
    else -> "[Сообщение]"
}
