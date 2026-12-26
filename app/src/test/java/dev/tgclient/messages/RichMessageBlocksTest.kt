package dev.tgclient.messages

import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import dev.tgclient.bots.ButtonLook
import dev.tgclient.bots.PostButton
import dev.tgclient.td.toFormattedText
import kotlinx.collections.immutable.persistentListOf
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RichMessageBlocksTest {
    @Test
    fun mapsTextWithFormattingAndLeavesThePreviewFlattened() {
        val link = TdApi.RichTextUrl(plain("Open"), "https://example.com", false)
        val tag = TdApi.RichTextHashtag(plain("#update"), "update")
        val message = rich(
            TdApi.PageBlockTitle(plain("Title")),
            TdApi.PageBlockParagraph(TdApi.RichTexts(arrayOf(link, plain(" "), tag))),
            TdApi.PageBlockDivider(),
            TdApi.PageBlockPreformatted(plain("a\n  b"), "text"),
            TdApi.PageBlockPullQuote(plain("Quote"), plain("Credit")),
            TdApi.PageBlockAnchor("end"),
            TdApi.PageBlockUnsupported()
        )
        val input = mutableListOf<TdApi.FormattedText>()
        val page = map(message, input)
        val title = (page.blocks[0].content as RichContent.Text).text.blocks.single().text
        assertEquals(FontWeight.Bold, title.spanStyles.single().item.fontWeight)
        val paragraph = (page.blocks[1].content as RichContent.Text).text.blocks.single().text
        assertEquals(listOf("#update"), paragraph.getStringAnnotations(0, paragraph.length).map { it.item })
        val url = input[1].entities.first()
        assertEquals(0, url.offset)
        assertEquals(4, url.length)
        assertEquals("https://example.com", (url.type as TdApi.TextEntityTypeTextUrl).url)
        assertEquals(RichContent.Divider, page.blocks[2].content)
        val code = (page.blocks[3].content as RichContent.Text).text.blocks.single()
        assertTrue(code.isCode)
        assertEquals("a\n  b", code.text.text)
        assertCaption(page.blocks[4], null, "Credit")
        assertEquals(RichContent.Unsupported, page.blocks[5].content)
        assertEquals("Title\n\nOpen #update\n\na\n  b\n\nQuote\n— Credit", message.toFormattedText().text)
    }

    @Test
    fun indexesVisualMediaInReadingOrderAcrossAllContainers() {
        val caption = TdApi.PageBlockCaption(plain("Description"), plain("Photographer"))
        val photo = photo(41)
        val video = TdApi.Video(12, 640, 480, "video.mp4", "video/mp4", false, true, null, null, file(42))
        val animation = TdApi.Animation(2, 320, 320, "loop.gif", "image/gif", false, null, null, file(43))
        val page = map(rich(
            TdApi.PageBlockCover(TdApi.PageBlockPhoto(photo, caption, "", true)),
            TdApi.PageBlockCollage(arrayOf(TdApi.PageBlockVideo(video, caption, false, true, false)), caption),
            TdApi.PageBlockSlideshow(arrayOf(
                TdApi.PageBlockEmbeddedPost("", "Author", null, 0, arrayOf(
                    TdApi.PageBlockAnimation(animation, null, false, false)
                ), null),
                TdApi.PageBlockPhoto(photo, null, "", false)
            ), null),
            TdApi.PageBlockDetails(plain("Details"), arrayOf(TdApi.PageBlockPhoto(photo(44), null, "", false)), false)
        ))
        assertEquals(listOf(41, 42, 43, 41, 44), page.visuals.map { it.fileId })
        assertEquals(5, page.visuals.map { it.id }.distinct().size)
        assertEquals(page.visuals.map { it.id }, page.visuals.map { it.image.viewerMessageId })
        assertTrue(page.visuals[0].image.hasSpoiler)
        assertCaption(page.blocks[0], "Description", "Photographer")
        assertFalse((page.blocks[1].content as RichContent.Gallery).slideshow)
        assertTrue(page.visuals[1].motion)
        assertTrue(page.visuals[1].loop)
        assertFalse(page.visuals[1].silentLoop)
        assertEquals(8192L, page.visuals[1].streamSize)
        assertTrue((page.blocks[2].content as RichContent.Gallery).slideshow)
        assertFalse(page.visuals[2].motion)
        assertTrue(page.visuals[2].silentLoop)
        assertFalse((page.blocks[3].content as RichContent.Disclosure).open)
    }

    @Test
    fun mapsNestedSoundLocationAndRelatedArticlesAndHandlesMissingMedia() {
        val audio = TdApi.Audio(14, "Track", "Artist", "track.ogg", "audio/ogg", null, null, emptyArray(), file(45))
        val voice = TdApi.VoiceNote(3, byteArrayOf(1), "audio/ogg", null, file(46))
        val place = TdApi.PageBlockMap(TdApi.Location(1.0, 2.0, 0.0), 12, 320, 200, null)
        val list = TdApi.PageBlockList(arrayOf(TdApi.PageBlockListItem("1.", arrayOf(
            TdApi.PageBlockBlockQuote(arrayOf(TdApi.PageBlockAudio(audio, null)), null)
        ), false, false, 1, "1")))
        val article = TdApi.PageBlockRelatedArticle("https://example.com", "Article", "", null, "", 0)
        val tracked = mutableListOf<Int>()
        val page = map(rich(
            list, TdApi.PageBlockVoiceNote(voice, null), place,
            TdApi.PageBlockRelatedArticles(plain("Related"), arrayOf(article)),
            TdApi.PageBlockVideo(null, TdApi.PageBlockCaption(plain("Unavailable"), null), false, false, false)
        ), tracked = tracked)
        val item = (page.blocks[0].content as RichContent.ListItems).items.single()
        assertEquals("1.", item.label)
        val sound = (item.children.single().content as RichContent.Quote).children.single().content as RichContent.Sound
        assertEquals("Track - Artist", sound.title)
        assertEquals(14_000L, sound.durationMs)
        assertNull(sound.waveform)
        val note = page.blocks[1].content as RichContent.Sound
        assertEquals(3000L, note.durationMs)
        assertTrue(note.waveform != null)
        assertEquals(listOf(45, 46), tracked)
        assertEquals(RichContent.Location(1.0, 2.0), page.blocks[2].content)
        val related = page.blocks[3].content as RichContent.Disclosure
        assertEquals(DisclosureKind.Related, related.kind)
        assertEquals("Article", (related.children.single().content as RichContent.Text).text.blocks.single().text.text)
        assertEquals(RichContent.Unsupported, page.blocks[4].content)
        assertCaption(page.blocks[4], "Unavailable", null)
    }

    @Test
    fun revealingOneBlockSpoilerDoesNotChangeOtherBlocksWithTheSameOffset() {
        val paragraph = TdApi.PageBlockParagraph(TdApi.RichTextSpoiler(plain("Hidden")))
        val page = map(rich(paragraph, paragraph))
        val first = (page.blocks.first().content as RichContent.Text).text
        val second = (page.blocks.last().content as RichContent.Text).text
        val masked = first.blocks.single().text
        assertEquals("******", masked.text)
        val link = masked.getLinkAnnotations(0, masked.length).single().item
        link.linkInteractionListener?.onClick(link)
        assertEquals("Hidden", first.blocks.single().text.text)
        assertEquals("******", second.blocks.single().text.text)
    }

    @Test
    fun mappingAnEditedMessageRebuildsTheMediaIndex() {
        val mapper = mapper()
        val first = mapper.map(rich(TdApi.PageBlockPhoto(photo(47), null, "", false)))
        val edited = mapper.map(rich(TdApi.PageBlockPhoto(photo(48), null, "", false)))

        assertEquals(47, first.visuals.single().fileId)
        assertEquals(48, edited.visuals.single().fileId)
        assertEquals(first.visuals.single().id, edited.visuals.single().id)
    }

    @Test
    fun mapsButtonsInsideAPost() {
        val join = TdApi.InlineKeyboardButtonTypeCallback(byteArrayOf(1))
        val open = TdApi.InlineKeyboardButtonTypeUrl("https://example.com")
        val label = TdApi.RichTexts(arrayOf(TdApi.RichTextCustomEmoji(5L, "*"), plain(" Join")))
        val message = rich(
            TdApi.PageBlockParagraph(plain("Text")),
            TdApi.PageBlockButtonRow(arrayOf(TdApi.InlineButton(label, TdApi.ButtonStyleSuccess(), join)), null),
            TdApi.PageBlockButtonRow(
                arrayOf(TdApi.InlineButton(plain("Open"), null, open), TdApi.InlineButton(plain("No"), TdApi.ButtonStyleDanger(), open)),
                TdApi.PageBlockHorizontalAlignmentCenter()
            ),
            TdApi.PageBlockButtonRow(emptyArray(), null)
        )
        val page = map(message)
        assertEquals(3, page.blocks.size)
        assertEquals(RichContent.Buttons(persistentListOf(PostButton("* Join", join, ButtonLook.Accent)), null), page.blocks[1].content)
        val row = page.blocks[2].content as RichContent.Buttons
        assertEquals(Alignment.CenterHorizontally, row.align)
        assertEquals(listOf(ButtonLook.Plain, ButtonLook.Danger), row.buttons.map { it.look })
        assertEquals("Text", message.toFormattedText().text)
    }

    @Test
    fun aButtonWithinALineKeepsItsTextAndLink() {
        val button = TdApi.InlineButton(plain("here"), null, TdApi.InlineKeyboardButtonTypeUrl("https://example.com"))
        val text = TdApi.RichTexts(arrayOf(plain("Tap "), TdApi.RichTextButton(button))).toFormattedText()
        assertEquals("Tap here", text.text)
        assertEquals("https://example.com", (text.entities.single().type as TdApi.TextEntityTypeTextUrl).url)
    }

    private fun assertCaption(block: RichBlock, text: String?, credit: String?) {
        assertEquals(text, block.caption?.text?.blocks?.single()?.text?.text)
        assertEquals(credit, block.caption?.credit?.blocks?.single()?.text?.text)
    }

    private fun map(
        message: TdApi.RichMessage,
        input: MutableList<TdApi.FormattedText> = mutableListOf(),
        tracked: MutableList<Int> = mutableListOf()
    ): RichPage = mapper(input, tracked).map(message)

    private fun mapper(
        input: MutableList<TdApi.FormattedText> = mutableListOf(),
        tracked: MutableList<Int> = mutableListOf()
    ) = RichBlockMapper(
        text = { formatted ->
            input += formatted
            // Android's Uri parser is unavailable in JVM tests. Assert URL entities before formatting.
            val supported = formatted.entities.filterNot { it.type is TdApi.TextEntityTypeTextUrl }
            RichBlockText(TdApi.FormattedText(formatted.text, supported.toTypedArray()), '*') { it() }
        },
        image = { content, _ ->
            val spoiler = content is TdApi.MessagePhoto && content.hasSpoiler
            MediaImage(null, null, 1f, 0, hasSpoiler = spoiler)
        },
        track = { tracked += it.id }
    )

    private fun plain(text: String) = TdApi.RichTextPlain(text)

    private fun rich(vararg blocks: TdApi.PageBlock) = TdApi.RichMessage(arrayOf(*blocks), false, true)

    private fun photo(id: Int) = TdApi.Photo(false, null, arrayOf(TdApi.PhotoSize("x", file(id), 640, 480, intArrayOf())))

    private fun file(id: Int) = TdApi.File(id, 8192, 8192, TdApi.LocalFile("", true, false, false, false, 0, 0, 0), null)
}
