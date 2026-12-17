package dev.tgclient.stickers

import dev.tgclient.td.TdClient
import org.drinkless.tdlib.TdApi

internal class StickerLibrary(private val client: TdClient) {
    val updates get() = client.updates

    suspend fun recent() = client.send(TdApi.GetRecentStickers(false)).stickers

    suspend fun installed() = client.send(TdApi.GetInstalledStickerSets(TdApi.StickerTypeRegular())).sets

    suspend fun set(setId: Long) = client.send(TdApi.GetStickerSet(setId))

    suspend fun change(setId: Long, installed: Boolean) {
        client.send(TdApi.ChangeStickerSet(setId, installed, false))
    }
}
