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

    fun describe(context: Context, sender: String, emoji: String, content: TdApi.MessageContent): String {
        if (content is TdApi.MessagePoll) {
            return context.getString(R.string.reaction_to_poll, sender, emoji, quote(content.poll.question.previewText(context)))
        }
        val text = when (content) {
            is TdApi.MessageText -> content.text
            is TdApi.MessageRichMessage -> content.message.toFormattedText()
            else -> content.mediaCaption()
        }?.previewText(context)?.let(::singleLine).orEmpty()
        if (text.isNotEmpty()) return context.getString(R.string.reaction_to_text, sender, emoji, quote(text))
        if (content is TdApi.MessageSticker && content.sticker.emoji.isNotBlank()) {
            return context.getString(R.string.reaction_to_sticker_emoji, sender, emoji, content.sticker.emoji)
        }
        return context.getString(target(content), sender, emoji)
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

    private fun target(content: TdApi.MessageContent): Int = when (content) {
        is TdApi.MessagePhoto -> R.string.reaction_to_photo
        is TdApi.MessageVideo -> R.string.reaction_to_video
        is TdApi.MessageAnimation -> R.string.reaction_to_gif
        is TdApi.MessageVoiceNote -> R.string.reaction_to_voice
        is TdApi.MessageVideoNote -> R.string.reaction_to_video_note
        is TdApi.MessageSticker, is TdApi.MessageAnimatedEmoji -> R.string.reaction_to_sticker
        is TdApi.MessageAudio -> R.string.reaction_to_audio
        is TdApi.MessageDocument -> R.string.reaction_to_file
        is TdApi.MessageLocation, is TdApi.MessageVenue -> R.string.reaction_to_location
        is TdApi.MessageContact -> R.string.reaction_to_contact
        else -> R.string.reaction_to_message
    }

    private const val PAID = "⭐"
    private const val CUSTOM_FALLBACK = "✨"
}
