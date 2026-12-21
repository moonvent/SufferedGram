package dev.tgclient.stickers

import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.TdApi

internal class StickerLibrary(private val client: TdClient) {
    val updates get() = client.updates

    private val recentRanks = MutableStateFlow<Map<Int, Int>?>(null)
    private val favoriteRanks = MutableStateFlow<Map<Int, Int>?>(null)
    private val rankLoad = Mutex()

    fun handle(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateRecentStickers -> if (!update.isAttached) {
                recentRanks.value = recentStickerRanks(update.stickerIds)
            }
            is TdApi.UpdateFavoriteStickers -> favoriteRanks.value = favoriteStickerRanks(update.stickerIds)
        }
    }

    suspend fun recent() = client.send(TdApi.GetRecentStickers(false)).stickers

    suspend fun suggestions(emoji: String, chatId: Long): List<TdApi.Sticker> {
        val type = TdApi.StickerTypeRegular()
        val known = client.send(TdApi.GetStickers(type, emoji, 48, chatId)).stickers
        if (known.isEmpty()) {
            return client.send(TdApi.SearchStickers(type, emoji, "", emptyArray(), 0, 24))
                .stickers.distinctBy { it.sticker.id }
        }
        loadMissingRanks()
        val recent = recentRanks.value.orEmpty()
        val favorites = favoriteRanks.value.orEmpty()
        return known.distinctBy { it.sticker.id }
            .sortedWith(
                // Telegram Android gives TGS priority in this list. WEBM uses the regular order.
                compareByDescending<TdApi.Sticker> { it.format is TdApi.StickerFormatTgs }
                    .thenBy { favorites[it.sticker.id] ?: Int.MAX_VALUE }
                    .thenBy { recent[it.sticker.id] ?: Int.MAX_VALUE }
            )
            .take(24)
    }

    private suspend fun loadMissingRanks() {
        if (recentRanks.value != null && favoriteRanks.value != null) return
        rankLoad.withLock {
            // GetStickers already loads both lists in TDLib. Read a snapshot if no
            // update has supplied one, and keep any update that arrives during the read.
            if (recentRanks.value == null) {
                try {
                    recentRanks.compareAndSet(null, recentStickerRanks(recent().map { it.sticker.id }.toIntArray()))
                } catch (_: TdException) {
                    // Sorting can continue with the information available.
                }
            }
            if (favoriteRanks.value == null) {
                try {
                    val ids = client.send(TdApi.GetFavoriteStickers()).stickers.map { it.sticker.id }.toIntArray()
                    favoriteRanks.compareAndSet(null, favoriteStickerRanks(ids))
                } catch (_: TdException) {
                    // Sorting can continue with the information available.
                }
            }
        }
    }

    private fun recentStickerRanks(ids: IntArray) =
        (0 until minOf(20, ids.size)).associateBy({ ids[it] }, { it })

    private fun favoriteStickerRanks(ids: IntArray) =
        ids.indices.associateBy({ ids[it] }, { ids.lastIndex - it })

    suspend fun recommended() =
        client.send(TdApi.GetTrendingStickerSets(TdApi.StickerTypeRegular(), 0, 24)).sets

    suspend fun installed() = client.send(TdApi.GetInstalledStickerSets(TdApi.StickerTypeRegular())).sets

    suspend fun set(setId: Long) = client.send(TdApi.GetStickerSet(setId))

    suspend fun change(setId: Long, installed: Boolean) {
        client.send(TdApi.ChangeStickerSet(setId, installed, false))
    }
}
