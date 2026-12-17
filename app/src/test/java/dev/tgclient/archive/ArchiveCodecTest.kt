package dev.tgclient.archive

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveCodecTest {
    @Test
    fun roundTripsTextEntitiesAndMedia() {
        val text = "🎬 café https://example.com"
        val entities = arrayOf(
            TdApi.TextEntity(0, 2, TdApi.TextEntityTypeCustomEmoji(1234567890123L)),
            TdApi.TextEntity(3, 4, TdApi.TextEntityTypeBold()),
            TdApi.TextEntity(8, 19, TdApi.TextEntityTypeTextUrl("https://example.com/target")),
            TdApi.TextEntity(3, 4, TdApi.TextEntityTypePreCode("kotlin")),
            TdApi.TextEntity(3, 4, TdApi.TextEntityTypeDateTime(
                1234, TdApi.DateTimeFormattingTypeAbsolute(
                    TdApi.DateTimePartPrecisionShort(), TdApi.DateTimePartPrecisionLong(), true
                )
            ))
        )
        val original = ArchiveContent(
            TdApi.MessageVideo.CONSTRUCTOR, TdApi.FormattedText(text, entities),
            ArchiveMedia(1920, 1080, 30, 42, "remote", byteArrayOf(1, 0, -1), "/cache/video", "/archive/video"),
            "A video", spoiler = true
        )

        val encoded = ArchiveCodec.encode(original)
        val decoded = ArchiveCodec.decode(encoded)
        assertEquals(text, decoded.text?.text)
        assertEquals(2, decoded.text?.entities?.first()?.length)
        assertEquals(1234567890123L, (decoded.text?.entities?.first()?.type as TdApi.TextEntityTypeCustomEmoji).customEmojiId)
        assertEquals("https://example.com/target", (decoded.text?.entities?.get(2)?.type as TdApi.TextEntityTypeTextUrl).url)
        assertArrayEquals(original.media?.minithumbnail, decoded.media?.minithumbnail)
        assertEquals("/archive/video", decoded.media?.localPath)
        assertArrayEquals(encoded, ArchiveCodec.encode(decoded))
    }

    @Test
    fun roundTripsTextBeyondModifiedUtfLimit() {
        val text = "界".repeat(25_000)
        val content = ArchiveContent(TdApi.MessageText.CONSTRUCTOR, TdApi.FormattedText(text, emptyArray()))
        assertEquals(text, ArchiveCodec.decode(ArchiveCodec.encode(content)).text?.text)
    }

    @Test
    fun onlyPermanentNonCacheDeletionsAreArchived() {
        assertTrue(shouldArchiveDeletion(permanent = true, fromCache = false))
        assertFalse(shouldArchiveDeletion(permanent = true, fromCache = true))
        assertFalse(shouldArchiveDeletion(permanent = false, fromCache = false))
        assertFalse(shouldArchiveDeletion(permanent = false, fromCache = true))
    }
}
