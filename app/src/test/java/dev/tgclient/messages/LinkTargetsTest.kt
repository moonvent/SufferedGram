package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LinkTargetsTest {
    private fun text(raw: String, vararg entities: TdApi.TextEntity) = TdApi.FormattedText(raw, arrayOf(*entities))
    private fun link(offset: Int, length: Int, url: String) =
        TdApi.TextEntity(offset, length, TdApi.TextEntityTypeTextUrl(url))

    @Test
    fun hiddenAddressFollowsTheLinkText() {
        val result = withLinkTargets(text("see here now", link(4, 4, "https://example.org/a")))
        assertEquals("see here [https://example.org/a] now", result.text)
        val target = result.entities.last()
        assertEquals("https://example.org/a", result.text.substring(target.offset, target.offset + target.length))
    }

    @Test
    fun laterEntitiesShiftAndEnclosingOnesGrow() {
        val bold = TdApi.TextEntity(0, 12, TdApi.TextEntityTypeBold())
        val italic = TdApi.TextEntity(9, 3, TdApi.TextEntityTypeItalic())
        val result = withLinkTargets(text("see here now", bold, link(4, 4, "https://x.org"), italic))
        assertEquals("see here [https://x.org] now", result.text)
        val grown = result.entities.single { it.type is TdApi.TextEntityTypeBold }
        assertEquals(result.text.length, grown.length)
        val moved = result.entities.single { it.type is TdApi.TextEntityTypeItalic }
        assertEquals("now", result.text.substring(moved.offset, moved.offset + moved.length))
    }

    @Test
    fun visibleAddressesAndSpoilersStayAsTheyAre() {
        val plain = text("example.org", link(0, 11, "https://www.example.org/"))
        assertSame(plain, withLinkTargets(plain))
        val hidden = text("secret", TdApi.TextEntity(0, 6, TdApi.TextEntityTypeSpoiler()), link(0, 6, "https://x.org"))
        assertSame(hidden, withLinkTargets(hidden))
    }

    @Test
    fun longAddressesAreShortened() {
        val url = "https://example.org/" + "a".repeat(100)
        val result = withLinkTargets(text("go", link(0, 2, url)))
        assertEquals(80, result.text.length - "go [".length - "]".length)
        assertEquals(url, (result.entities.last().type as TdApi.TextEntityTypeTextUrl).url)
    }
}
