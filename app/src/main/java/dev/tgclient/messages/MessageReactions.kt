package dev.tgclient.messages

import androidx.compose.runtime.Immutable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import org.drinkless.tdlib.TdApi

@Immutable
internal sealed interface Reaction {
    data class Emoji(val value: String) : Reaction
    data class Custom(val id: Long) : Reaction
    data object Paid : Reaction

    fun toTd(): TdApi.ReactionType = when (this) {
        is Emoji -> TdApi.ReactionTypeEmoji(value)
        is Custom -> TdApi.ReactionTypeCustomEmoji(id)
        Paid -> TdApi.ReactionTypePaid()
    }
}

internal fun TdApi.ReactionType?.toReaction(): Reaction? = when (this) {
    is TdApi.ReactionTypeEmoji -> Reaction.Emoji(emoji)
    is TdApi.ReactionTypeCustomEmoji -> Reaction.Custom(customEmojiId)
    is TdApi.ReactionTypePaid -> Reaction.Paid
    else -> null
}

internal fun defaultReaction(value: String): Reaction? {
    if (value.isBlank() || value == "-" || value == "$") return null
    if (!value.startsWith('#')) return Reaction.Emoji(value)
    // TDLib stores custom reaction options as '#' followed by the base64-encoded int64.
    val bytes = try {
        Base64.getDecoder().decode(value.substring(1))
    } catch (_: IllegalArgumentException) {
        return null
    }
    return bytes.takeIf { it.size == Long.SIZE_BYTES }?.let {
        Reaction.Custom(ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).long)
    }
}

@Immutable
internal data class ReactionChoice(val type: Reaction, val needsPremium: Boolean)

internal fun TdApi.AvailableReactions.choices(): List<ReactionChoice> =
    (topReactions.orEmpty().asSequence() + recentReactions.orEmpty().asSequence() +
        popularReactions.orEmpty().asSequence())
        .mapNotNull { item -> item.type.toReaction()?.let { ReactionChoice(it, item.needsPremium) } }
        .filter { it.type != Reaction.Paid }.distinctBy { it.type }.toList()

internal fun quickReaction(
    default: Reaction?,
    choices: List<ReactionChoice>,
    allowUnlistedDefault: Boolean = false
): Reaction? {
    if (allowUnlistedDefault && default != null && default != Reaction.Paid) return default
    val allowed = choices.filterNot(ReactionChoice::needsPremium)
    return allowed.firstOrNull { it.type == default }?.type
        ?: allowed.firstOrNull { it.type is Reaction.Emoji }?.type
}

@Immutable
internal data class ReactionChip(
    val messageId: Long,
    val type: Reaction,
    val count: Int,
    val chosen: Boolean,
    val canListSenders: Boolean,
    val pulseAt: Long = 0L
)

internal fun TdApi.MessageReactions?.chips(messageId: Long): ImmutableList<ReactionChip> {
    val canList = this?.canGetAddedReactions == true
    return this?.reactions.orEmpty().mapNotNull { reaction ->
        reaction.type.toReaction()?.let {
            ReactionChip(messageId, it, reaction.totalCount, reaction.isChosen, canList)
        }
    }.toImmutableList()
}
