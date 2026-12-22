package dev.tgclient.chats

import android.content.Context
import dev.tgclient.R
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import dev.tgclient.td.toFormattedText
import org.drinkless.tdlib.TdApi

/**
 * One line about a reaction to the user's own message, for the chat list and notifications:
 * `Alex reacted 👍 to "Hello there, how…"`, or `Alex reacted 👍 to your photo` when the message has no text.
 */
internal object ReactionText {
    private const val QUOTE_LIMIT = 40

    /** Without a [sender] the line leaves the name out: `Reacted 👍 to your photo`, for places that show it already. */
    fun describe(context: Context, sender: String?, emoji: String, content: TdApi.MessageContent): String {
        fun line(named: Int, unnamed: Int, vararg details: String): String =
            if (sender == null) context.getString(unnamed, emoji, *details) else context.getString(named, sender, emoji, *details)
        if (content is TdApi.MessagePoll) {
            return line(R.string.reaction_to_poll, R.string.reacted_to_poll, quote(content.poll.question.previewText(context)))
        }
        val text = when (content) {
            is TdApi.MessageText -> content.text
            is TdApi.MessageRichMessage -> content.message.toFormattedText()
            else -> content.mediaCaption()
        }?.previewText(context)?.let(::singleLine).orEmpty()
        if (text.isNotEmpty()) return line(R.string.reaction_to_text, R.string.reacted_to_text, quote(text))
        return when (content) {
            is TdApi.MessagePhoto -> line(R.string.reaction_to_photo, R.string.reacted_to_photo)
            is TdApi.MessageVideo -> line(R.string.reaction_to_video, R.string.reacted_to_video)
            is TdApi.MessageAnimation -> line(R.string.reaction_to_gif, R.string.reacted_to_gif)
            is TdApi.MessageVoiceNote -> line(R.string.reaction_to_voice, R.string.reacted_to_voice)
            is TdApi.MessageVideoNote -> line(R.string.reaction_to_video_note, R.string.reacted_to_video_note)
            is TdApi.MessageSticker -> content.sticker.emoji.takeIf(String::isNotBlank)
                ?.let { line(R.string.reaction_to_sticker_emoji, R.string.reacted_to_sticker_emoji, it) }
                ?: line(R.string.reaction_to_sticker, R.string.reacted_to_sticker)
            is TdApi.MessageAnimatedEmoji -> line(R.string.reaction_to_sticker, R.string.reacted_to_sticker)
            is TdApi.MessageAudio -> line(R.string.reaction_to_audio, R.string.reacted_to_audio)
            is TdApi.MessageDocument -> line(R.string.reaction_to_file, R.string.reacted_to_file)
            is TdApi.MessageLocation, is TdApi.MessageVenue -> line(R.string.reaction_to_location, R.string.reacted_to_location)
            is TdApi.MessageContact -> line(R.string.reaction_to_contact, R.string.reacted_to_contact)
            else -> line(R.string.reaction_to_message, R.string.reacted_to_message)
        }
    }

    /** The reaction as an emoji: a custom emoji shows the emoji it stands for, a paid reaction a star. */
    suspend fun emoji(client: TdClient, type: TdApi.ReactionType): String = when (type) {
        is TdApi.ReactionTypeEmoji -> type.emoji
        is TdApi.ReactionTypePaid -> PAID
        is TdApi.ReactionTypeCustomEmoji -> try {
            client.send(TdApi.GetCustomEmojiStickers(longArrayOf(type.customEmojiId))).stickers
                .firstOrNull()?.emoji?.takeIf(String::isNotBlank)
        } catch (_: TdException) {
            null
        } ?: CUSTOM_FALLBACK
        else -> CUSTOM_FALLBACK
    }

    internal fun quote(text: String): String {
        val line = singleLine(text)
        if (line.length <= QUOTE_LIMIT) return line
        var end = QUOTE_LIMIT
        if (Character.isHighSurrogate(line[end - 1])) end--
        return line.substring(0, end).trimEnd() + "…"
    }

    private const val PAID = "⭐"
    private const val CUSTOM_FALLBACK = "✨"
}
