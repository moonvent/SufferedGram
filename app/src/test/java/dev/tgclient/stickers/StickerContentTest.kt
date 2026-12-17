package dev.tgclient.stickers

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StickerContentTest {
    @Test
    fun formatsChooseTheSupportedRenderer() {
        assertEquals(StickerRender.Image, stickerRender(TdApi.StickerFormatWebp()))
        assertEquals(StickerRender.Lottie, stickerRender(TdApi.StickerFormatTgs()))
        assertEquals(StickerRender.Preview, stickerRender(TdApi.StickerFormatWebm()))
    }

    @Test
    fun fitKeepsAspectWhileLimitingTheLongestSide() {
        assertEquals(StickerSize(180f, 90f), fitSticker(512, 256, 180f))
        assertEquals(StickerSize(60f, 180f), fitSticker(1, 3, 180f))
        assertEquals(StickerSize(62f, 62f), fitSticker(100, 100, 62f))
    }

    @Test
    fun missingDimensionsUseASquare() {
        assertEquals(StickerSize(96f, 96f), fitSticker(0, 512, 96f))
        assertEquals(StickerSize(96f, 96f), fitSticker(512, -1, 96f))
        assertEquals(StickerSize(0f, 0f), fitSticker(512, 512, -1f))
    }

    @Test
    fun lruEvictsTheLeastRecentlyAccessedFile() {
        val cache = StickerLru<Int, String>(2)
        cache[101] = "one"
        cache[102] = "two"
        assertEquals("one", cache[101])
        cache[103] = "three"
        assertEquals(listOf(101, 103), cache.keys.toList())
        assertNull(cache[102])
        cache[101] = "updated"
        cache[104] = "four"
        assertEquals(mapOf(101 to "updated", 104 to "four"), cache)
    }
}
