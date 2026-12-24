package dev.tgclient.messages

import dev.tgclient.R
import dev.tgclient.td.TdException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/** Setting reactions and showing who reacted. */
internal class ReactionActions(chat: OpenChat) : OpenChatPart(chat) {

    private val emojiThumbnails = mutableMapOf<Long, Deferred<Int?>>()
    private val reacting = mutableSetOf<Long>()

    var defaultType: Reaction? = null

    suspend fun choices(id: Long): List<ReactionChoice> = try {
        client.send(TdApi.GetMessageAvailableReactions(chatId, id, 7)).choices()
    } catch (_: TdException) {
        emptyList()
    }

    fun react(id: Long, type: Reaction? = null) = scope.launch {
        if (id in deleted || !reacting.add(id)) return@launch
        try {
            val reaction = type ?: run {
                val available = client.send(TdApi.GetMessageAvailableReactions(chatId, id, 7))
                val default = defaultType ?: run {
                    val option = client.send(TdApi.GetOption("default_reaction")) as? TdApi.OptionValueString
                    defaultType ?: option?.value?.let(::defaultReaction)
                }
                val alreadyChosen = timeline[id]?.reactions?.any { it.type == default && it.chosen } == true
                val allowCustom = default is Reaction.Custom && available.allowCustomEmoji &&
                    available.unavailabilityReason == null &&
                    (client.send(TdApi.GetOption("is_premium")) as? TdApi.OptionValueBoolean)?.value == true
                quickReaction(default, available.choices(), alreadyChosen || allowCustom)
            } ?: return@launch
            if (reaction == Reaction.Paid || id in deleted) return@launch
            setReaction(id, reaction, add = !isReactionChosen(id, reaction))
        } catch (_: TdException) {
            report(R.string.message_reaction_error)
        } finally {
            reacting.remove(id)
        }
    }

    fun react(ids: List<Long>, reaction: Reaction) = scope.launch {
        if (ids.size !in 1..maxSelectionActionIds || reaction == Reaction.Paid ||
            ids.any { it in deleted || it in reacting }
        ) return@launch
        reacting.addAll(ids)
        try {
            val chosen = coroutineScope {
                ids.map { id -> async { id to isReactionChosen(id, reaction) } }.awaitAll().toMap()
            }
            val failed = coroutineScope {
                selectionReactionChanges(chosen).map { (id, add) ->
                    async {
                        if (id in deleted) return@async false
                        try {
                            setReaction(id, reaction, add)
                            true
                        } catch (_: TdException) {
                            false
                        }
                    }
                }.awaitAll().any { !it }
            }
            if (failed) report(R.string.message_reaction_error)
        } catch (_: TdException) {
            report(R.string.message_reaction_error)
        } finally {
            reacting.removeAll(ids.toSet())
        }
    }

    private suspend fun isReactionChosen(id: Long, reaction: Reaction): Boolean =
        timeline[id]?.reactions?.any { it.type == reaction && it.chosen }
            ?: client.send(TdApi.GetMessage(chatId, id)).interactionInfo?.reactions
                .chips(id).any { it.type == reaction && it.chosen }

    private suspend fun setReaction(id: Long, reaction: Reaction, add: Boolean) {
        if (add) client.send(TdApi.AddMessageReaction(chatId, id, reaction.toTd(), false, true))
        else client.send(TdApi.RemoveMessageReaction(chatId, id, reaction.toTd()))
    }

    suspend fun emojiThumbnail(id: Long): Int? = onSession {
        emojiThumbnails.getOrPut(id) {
            scope.async {
                try {
                    val sticker = client.send(TdApi.GetCustomEmojiStickers(longArrayOf(id))).stickers
                        .firstOrNull { (it.fullType as? TdApi.StickerFullTypeCustomEmoji)?.customEmojiId == id }
                    val thumbnail = sticker?.thumbnail?.takeIf {
                        it.format is TdApi.ThumbnailFormatWebp || it.format is TdApi.ThumbnailFormatJpeg ||
                            it.format is TdApi.ThumbnailFormatPng
                    }?.file
                    val image = thumbnail ?: sticker?.takeIf { it.format is TdApi.StickerFormatWebp }?.sticker
                    image?.let(files::track)
                    image?.id
                } catch (_: TdException) {
                    null
                }
            }
        }.await()
    }

    suspend fun reactors(chip: ReactionChip, offset: String): ReactorsPage = onSession {
        val page = client.send(TdApi.GetMessageAddedReactions(chatId, chip.messageId, chip.type.toTd(), offset, 40))
        val keys = page.reactions.mapNotNull { it.senderId.senderKey() }.distinct()
        val users = coroutineScope { keys.map { key -> async { Reactor(key, people.resolve(key)) } }.awaitAll() }
        ReactorsPage(users, page.nextOffset.takeUnless { it == offset }.orEmpty())
    }
}
