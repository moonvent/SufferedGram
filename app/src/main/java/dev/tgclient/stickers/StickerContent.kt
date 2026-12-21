package dev.tgclient.stickers

import androidx.compose.runtime.Immutable
import dev.tgclient.files.FileRepository
import org.drinkless.tdlib.TdApi

internal enum class StickerRender { Image, Lottie, Video, Preview;

    val animated get() = this == Lottie || this == Video
}

internal fun stickerRender(format: TdApi.StickerFormat): StickerRender = when (format) {
    is TdApi.StickerFormatWebp -> StickerRender.Image
    is TdApi.StickerFormatTgs -> StickerRender.Lottie
    is TdApi.StickerFormatWebm -> StickerRender.Video
    else -> StickerRender.Preview
}

@Immutable
internal data class StickerAsset(val fileId: Int, val render: StickerRender)

@Immutable
internal data class StickerContent(
    val emoji: String,
    val width: Int,
    val height: Int,
    val setId: Long,
    val asset: StickerAsset?,
    val thumbnail: StickerAsset?,
    val animatedEmoji: Boolean = false
)

internal fun TdApi.Thumbnail.toStickerAsset(files: FileRepository): StickerAsset? {
    val render = when (format) {
        is TdApi.ThumbnailFormatJpeg, is TdApi.ThumbnailFormatPng, is TdApi.ThumbnailFormatWebp -> StickerRender.Image
        is TdApi.ThumbnailFormatTgs -> StickerRender.Lottie
        else -> return null
    }
    files.track(file)
    return StickerAsset(file.id, render)
}

internal fun TdApi.Sticker.toStickerContent(files: FileRepository): StickerContent {
    val render = stickerRender(format)
    val asset = if (render == StickerRender.Preview) null else {
        files.track(sticker)
        StickerAsset(sticker.id, render)
    }
    return StickerContent(emoji, width, height, setId, asset, thumbnail?.toStickerAsset(files))
}

internal data class StickerSize(val width: Float, val height: Float)

internal fun fitSticker(width: Int, height: Int, maxSide: Float): StickerSize {
    val side = maxSide.coerceAtLeast(0f)
    if (width <= 0 || height <= 0) return StickerSize(side, side)
    val scale = side / maxOf(width, height)
    return StickerSize(width * scale, height * scale)
}

// Accessed only by the parser worker.
internal class StickerLru<K, V>(private val capacity: Int) :
    LinkedHashMap<K, V>(capacity, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean = size > capacity
}
