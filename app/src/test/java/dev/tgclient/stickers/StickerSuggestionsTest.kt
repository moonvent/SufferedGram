package dev.tgclient.stickers

import dev.tgclient.td.TdBackend
import dev.tgclient.td.TdClient
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Test

class StickerSuggestionsTest {
    private val sticker = sticker(1)

    private fun sticker(fileId: Int, stickerFormat: TdApi.StickerFormat = TdApi.StickerFormatWebp()) =
        TdApi.Sticker().apply {
            sticker = TdApi.File().apply { id = fileId }
            format = stickerFormat
        }

    private fun library(reply: (TdApi.Function<*>) -> TdApi.Stickers) = StickerLibrary(
        TdClient(backend = object : TdBackend {
            override fun start(update: (TdApi.Update) -> Unit) = Unit
            override suspend fun send(function: TdApi.Function<*>) = reply(function)
        })
    )

    @Test
    fun keepsCompoundEmojiAndUsesCurrentChatWithoutDuplicateStickers() = runBlocking {
        val emoji = "👩🏽‍💻"
        val library = library {
            when (it) {
                is TdApi.GetStickers -> {
                    assertEquals(42L, it.chatId)
                    assertEquals(emoji, it.query)
                    TdApi.Stickers(arrayOf(sticker, sticker))
                }
                is TdApi.GetRecentStickers, is TdApi.GetFavoriteStickers -> TdApi.Stickers(emptyArray())
                else -> error("Unexpected request")
            }
        }
        assertEquals(listOf(sticker), library.suggestions(emoji, 42))
    }

    @Test
    fun searchesPublicSetsWhenNoKnownStickersMatch() = runBlocking {
        val library = library {
            when (it) {
                is TdApi.GetStickers -> TdApi.Stickers(emptyArray())
                is TdApi.SearchStickers -> {
                    assertEquals("😂", it.emojis)
                    assertEquals("", it.query)
                    TdApi.Stickers(arrayOf(sticker))
                }
                else -> error("Unexpected request")
            }
        }
        assertEquals(listOf(sticker), library.suggestions("😂", 42))
    }

    @Test
    fun ranksTgsThenFavoritesAndRecentsAndReusesAccountRanks() = runBlocking {
        val animated = sticker(2, TdApi.StickerFormatTgs())
        val recent = sticker(3, TdApi.StickerFormatTgs())
        val newest = sticker(4, TdApi.StickerFormatTgs())
        val favorite = sticker(5, TdApi.StickerFormatTgs())
        val otherFavorite = sticker(6, TdApi.StickerFormatTgs())
        val video = sticker(7, TdApi.StickerFormatWebm())
        var rankRequests = 0
        val library = library {
            when (it) {
                is TdApi.GetStickers ->
                    TdApi.Stickers(arrayOf(sticker, animated, recent, newest, favorite, otherFavorite, video))
                is TdApi.GetRecentStickers -> {
                    rankRequests++
                    TdApi.Stickers(arrayOf(newest, recent, video))
                }
                is TdApi.GetFavoriteStickers -> {
                    rankRequests++
                    TdApi.Stickers(arrayOf(otherFavorite, favorite, sticker))
                }
                else -> error("Unexpected request")
            }
        }
        assertEquals(
            listOf(favorite, otherFavorite, newest, recent, animated, sticker, video),
            library.suggestions("😂", 42)
        )
        library.handle(TdApi.UpdateFavoriteStickers(intArrayOf()))
        library.handle(TdApi.UpdateRecentStickers(false, intArrayOf(3, 4, 7)))
        library.handle(TdApi.UpdateRecentStickers(true, intArrayOf(2)))
        assertEquals(
            listOf(recent, newest, animated, favorite, otherFavorite, video, sticker),
            library.suggestions("😄", 43)
        )
        assertEquals(2, rankRequests)
    }
}
