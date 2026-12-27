package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedMediaTest {
    private fun text(value: String, vararg entities: TdApi.TextEntity) =
        TdApi.MessageText(TdApi.FormattedText(value, arrayOf(*entities)), null, null)

    @Test
    fun linksKeepTheOrderOfTheTextWithoutRepeats() {
        val content = text(
            "see example.com and notes, example.com",
            TdApi.TextEntity(27, 11, TdApi.TextEntityTypeUrl()),
            TdApi.TextEntity(20, 5, TdApi.TextEntityTypeTextUrl("https://example.invalid/notes")),
            TdApi.TextEntity(4, 11, TdApi.TextEntityTypeUrl()),
            TdApi.TextEntity(0, 3, TdApi.TextEntityTypeBold())
        )
        assertEquals(listOf("example.com", "https://example.invalid/notes"), content.sharedLinks())
    }

    @Test
    fun aBrokenEntityIsNotALink() {
        assertEquals(emptyList<String>(), text("short", TdApi.TextEntity(2, 40, TdApi.TextEntityTypeUrl())).sharedLinks())
    }
}
