package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageEditingTest {
    @Test
    fun keepsOverlappingEntitiesAcrossSeparateChanges() {
        val bold = TdApi.TextEntityTypeBold()
        val link = TdApi.TextEntityTypeTextUrl("https://example.test")
        val original = TdApi.FormattedText("a words z", arrayOf(TdApi.TextEntity(2, 5, bold), TdApi.TextEntity(3, 3, link)))
        val edited = original.replacingText("first words z").replacingText("first words last")
        assertEquals("first words last", edited.text)
        assertEquals(listOf(6 to 5, 7 to 3), edited.entities.map { it.offset to it.length })
        assertSame(bold, edited.entities[0].type)
        assertSame(link, edited.entities[1].type)
    }

    @Test
    fun shiftsCustomEmojiByUtf16AndRemovesItsEntityWhenReplaced() {
        val emoji = TdApi.TextEntityTypeCustomEmoji(42L)
        val original = TdApi.FormattedText("a😀", arrayOf(TdApi.TextEntity(1, 2, emoji)))
        val shifted = original.replacingText("🌍a😀")
        assertEquals(3, shifted.entities.single().offset)
        assertEquals(2, shifted.entities.single().length)
        assertTrue(shifted.replacingText("🌍a😁").entities.isEmpty())
    }

    @Test
    fun usesTheActualEditLocationWhenRepeatedTextMakesTheDiffAmbiguous() {
        val original = TdApi.FormattedText("aaa", arrayOf(TdApi.TextEntity(1, 1, TdApi.TextEntityTypeBold())))
        val edited = original.replacingText("aa", editStart = 0, editEnd = 1)
        assertEquals(0, edited.entities.single().offset)
    }

    @Test
    fun supportsRemovingAWholeCaption() {
        val original = TdApi.FormattedText("Caption", arrayOf(TdApi.TextEntity(0, 7, TdApi.TextEntityTypeItalic())))
        val removed = original.replacingText("")
        assertEquals("", removed.text)
        assertTrue(removed.entities.isEmpty())
        assertFalse(original.entities.isEmpty())
    }
}
