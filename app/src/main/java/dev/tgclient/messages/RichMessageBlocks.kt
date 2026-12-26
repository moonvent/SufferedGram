package dev.tgclient.messages

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import dev.tgclient.bots.PostButton
import dev.tgclient.bots.look
import dev.tgclient.media.VoiceSamples
import dev.tgclient.td.toBlockText
import dev.tgclient.td.toFormattedText
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.drinkless.tdlib.TdApi

@Stable
internal class RichBlockText(
    private val formatted: TdApi.FormattedText,
    private val mask: Char,
    private val dispatch: (() -> Unit) -> Unit
) {
    private val revealed = mutableSetOf<Int>()

    private fun format(): ImmutableList<TextBlock> = formatMessageText(formatted, mask, revealed) { offset ->
        dispatch { if (revealed.add(offset)) blocks = format() }
    }

    var blocks by mutableStateOf(format())
        private set
}

@Immutable
internal class RichPage(
    val blocks: ImmutableList<RichBlock>,
    val visuals: ImmutableList<RichVisual>
)

@Immutable
internal data class RichBlock(val id: Long, val content: RichContent, val caption: RichCaption? = null)

@Immutable
internal data class RichCaption(val text: RichBlockText?, val credit: RichBlockText?)

@Immutable
internal data class RichVisual(
    val id: Long,
    val image: MediaImage,
    val fileId: Int,
    val mime: String,
    val fileName: String,
    val motion: Boolean,
    val loop: Boolean,
    val silentLoop: Boolean,
    val isPhoto: Boolean,
    val streamSize: Long?
)

@Immutable
internal sealed interface RichContent {
    data class Text(val text: RichBlockText) : RichContent
    data class Visual(val media: RichVisual) : RichContent
    data class Sound(val fileId: Int, val durationMs: Long, val waveform: VoiceSamples?, val title: String?) : RichContent
    data class Location(val latitude: Double, val longitude: Double) : RichContent
    data class Quote(val children: ImmutableList<RichBlock>, val heading: RichBlockText? = null) : RichContent
    data class Disclosure(
        val heading: RichBlockText?,
        val children: ImmutableList<RichBlock>,
        val open: Boolean,
        val kind: DisclosureKind
    ) : RichContent
    data class ListItems(val items: ImmutableList<RichListItem>) : RichContent
    data class Gallery(val children: ImmutableList<RichBlock>, val slideshow: Boolean) : RichContent
    /** Without [align] the buttons share the whole width. */
    data class Buttons(val buttons: ImmutableList<PostButton>, val align: Alignment.Horizontal?) : RichContent
    data object Divider : RichContent
    data object Unsupported : RichContent
}

internal enum class DisclosureKind { Details, Quote, Related }

@Immutable
internal data class RichListItem(val label: String?, val checked: Boolean?, val children: ImmutableList<RichBlock>)

internal class RichBlockMapper(
    private val text: (TdApi.FormattedText) -> RichBlockText,
    private val image: (TdApi.MessageContent, Boolean) -> MediaImage?,
    private val track: (TdApi.File) -> Unit
) {
    private var nextId = 0L
    private val visuals = mutableListOf<RichVisual>()

    fun map(message: TdApi.RichMessage): RichPage {
        nextId = 0L
        visuals.clear()
        val blocks = children(message.blocks, 0)
        return RichPage(blocks, visuals.toImmutableList())
    }

    /** Paid media once it is open: the items as a gallery, with the caption where the author put it. */
    fun map(content: TdApi.MessagePaidMedia): RichPage {
        nextId = 0L
        visuals.clear()
        val tiles = content.media.size > 1
        val items = content.media.map { media ->
            val id = nextId++
            when (media) {
                is TdApi.PaidMediaPhoto -> visual(id, TdApi.MessagePhoto(media.photo, null, null, false, false, false), null, tiles)
                is TdApi.PaidMediaVideo -> visual(
                    id, TdApi.MessageVideo(media.video, emptyArray(), emptyArray(), media.cover, media.startTimestamp, null, false, false, false),
                    null, tiles
                )
                else -> RichBlock(id, RichContent.Unsupported)
            }
        }.toImmutableList()
        val gallery = if (tiles) RichBlock(nextId++, RichContent.Gallery(items, false)) else items.firstOrNull()
        val caption = content.caption?.takeIf { it.text.isNotBlank() }?.let { RichBlock(nextId++, RichContent.Text(text(it))) }
        val blocks = if (content.showCaptionAboveMedia) listOfNotNull(caption, gallery) else listOfNotNull(gallery, caption)
        return RichPage(blocks.toImmutableList(), visuals.toImmutableList())
    }

    private fun children(blocks: Array<TdApi.PageBlock>?, depth: Int, tiles: Boolean = false) =
        blocks.orEmpty().mapNotNull { block(it, depth, tiles) }.toImmutableList()

    private fun block(block: TdApi.PageBlock?, depth: Int, tile: Boolean = false): RichBlock? {
        if (block is TdApi.PageBlockAnchor) return null
        val id = nextId++
        if (depth >= 48) return RichBlock(id, RichContent.Unsupported)
        val childDepth = depth + 1
        return when (block) {
            is TdApi.PageBlockTitle, is TdApi.PageBlockSubtitle, is TdApi.PageBlockHeader,
            is TdApi.PageBlockSubheader, is TdApi.PageBlockSectionHeading, is TdApi.PageBlockKicker,
            is TdApi.PageBlockParagraph, is TdApi.PageBlockPreformatted, is TdApi.PageBlockFooter,
            is TdApi.PageBlockThinking -> block.toBlockText().takeIf { it.text.isNotBlank() }?.let {
                RichBlock(id, RichContent.Text(text(it)))
            }
            is TdApi.PageBlockAuthorDate -> block.author.asText()?.let { RichBlock(id, RichContent.Text(it)) }
            is TdApi.PageBlockMathematicalExpression -> TdApi.RichTextMathematicalExpression(block.expression)
                .asText()?.let { RichBlock(id, RichContent.Text(it)) }
            is TdApi.PageBlockDivider -> RichBlock(id, RichContent.Divider)
            is TdApi.PageBlockButtonRow -> block.buttons.orEmpty().takeIf { it.isNotEmpty() }?.let { buttons ->
                RichBlock(id, RichContent.Buttons(
                    buttons.map { PostButton(it.text.toFormattedText().text, it.type, it.style.look()) }.toImmutableList(),
                    when (block.align) {
                        is TdApi.PageBlockHorizontalAlignmentLeft -> Alignment.Start
                        is TdApi.PageBlockHorizontalAlignmentCenter -> Alignment.CenterHorizontally
                        is TdApi.PageBlockHorizontalAlignmentRight -> Alignment.End
                        else -> null
                    }
                ))
            }
            is TdApi.PageBlockList -> RichBlock(id, RichContent.ListItems(block.items.orEmpty().map { item ->
                RichListItem(
                    item.label?.takeIf(String::isNotBlank),
                    if (item.hasCheckbox) item.isChecked else null,
                    children(item.blocks, childDepth)
                )
            }.toImmutableList()))
            is TdApi.PageBlockBlockQuote -> RichBlock(
                id, RichContent.Quote(children(block.blocks, childDepth)), caption(null, block.credit)
            )
            is TdApi.PageBlockExpandableBlockQuote -> RichBlock(
                id, RichContent.Disclosure(null, children(block.blocks, childDepth), false, DisclosureKind.Quote),
                caption(null, block.credit)
            )
            is TdApi.PageBlockPullQuote -> RichBlock(
                id, RichContent.Quote(persistentListOf(), TdApi.RichTextItalic(block.text).asText()),
                caption(null, block.credit)
            )
            is TdApi.PageBlockPhoto -> visual(id, block.photo?.let {
                TdApi.MessagePhoto(it, null, null, false, block.hasSpoiler, false)
            }, block.caption, tile)
            is TdApi.PageBlockVideo -> visual(id, block.video?.let {
                TdApi.MessageVideo(it, emptyArray(), emptyArray(), null, 0, null, false, block.hasSpoiler, false)
            }, block.caption, tile, block.isLooped)
            is TdApi.PageBlockAnimation -> visual(id, block.animation?.let {
                TdApi.MessageAnimation(it, null, false, block.hasSpoiler, false)
            }, block.caption, tile)
            is TdApi.PageBlockVoiceNote -> {
                val note = block.voiceNote
                val sound = note?.voice?.let {
                    track(it)
                    RichContent.Sound(it.id, note.duration * 1000L, VoiceSamples(note.waveform ?: byteArrayOf()), null)
                }
                RichBlock(id, sound ?: RichContent.Unsupported, block.caption.asCaption())
            }
            is TdApi.PageBlockAudio -> {
                val audio = block.audio
                val sound = audio?.audio?.let {
                    track(it)
                    val title = listOf(audio.title.orEmpty(), audio.performer.orEmpty()).filter(String::isNotBlank)
                        .joinToString(" - ").ifBlank { audio.fileName.orEmpty() }
                    RichContent.Sound(it.id, audio.duration * 1000L, null, title)
                }
                RichBlock(id, sound ?: RichContent.Unsupported, block.caption.asCaption())
            }
            is TdApi.PageBlockCover -> block(block.cover, childDepth, tile)
            is TdApi.PageBlockEmbeddedPost -> RichBlock(
                id, RichContent.Quote(children(block.blocks, childDepth), linkedText(block.author, block.url)),
                block.caption.asCaption()
            )
            is TdApi.PageBlockCollage -> RichBlock(
                id, RichContent.Gallery(children(block.blocks, childDepth, tiles = true), false), block.caption.asCaption()
            )
            is TdApi.PageBlockSlideshow -> RichBlock(
                id, RichContent.Gallery(children(block.blocks, childDepth), true), block.caption.asCaption()
            )
            is TdApi.PageBlockMap -> {
                val location = block.location?.takeIf {
                    it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0
                }
                RichBlock(
                    id, location?.let { RichContent.Location(it.latitude, it.longitude) } ?: RichContent.Unsupported,
                    block.caption.asCaption()
                )
            }
            is TdApi.PageBlockDetails -> RichBlock(
                id, RichContent.Disclosure(block.header.asText(), children(block.blocks, childDepth), block.isOpen, DisclosureKind.Details)
            )
            is TdApi.PageBlockRelatedArticles -> RichBlock(
                id, RichContent.Disclosure(block.header.asText(), block.articles.orEmpty().mapNotNull { article ->
                    linkedText(article.title, article.url)?.let { RichBlock(nextId++, RichContent.Text(it)) }
                }.toImmutableList(), false, DisclosureKind.Related)
            )
            else -> RichBlock(id, RichContent.Unsupported)
        }
    }

    private fun visual(
        id: Long, content: TdApi.MessageContent?, caption: TdApi.PageBlockCaption?, tile: Boolean, loop: Boolean = false
    ): RichBlock {
        val source = content?.viewerSource()
        val thumbnail = if (source == null) null else image(content, tile)
        val visual = if (source == null || thumbnail == null) RichContent.Unsupported else {
            if (source.file.local?.isDownloadingCompleted == true) track(source.file)
            val media = RichVisual(
                id, thumbnail.copy(viewerMessageId = id), source.file.id, source.mime, source.name,
                source.motion, source.loop || loop, source.loop, content is TdApi.MessagePhoto, source.streamSize
            )
            visuals += media
            RichContent.Visual(media)
        }
        return RichBlock(id, visual, caption.asCaption())
    }

    private fun linkedText(label: String?, url: String?): RichBlockText? {
        val value = label.orEmpty().ifBlank { url.orEmpty() }
        return TdApi.RichTextUrl(TdApi.RichTextPlain(value), url, false).asText()
    }

    private fun TdApi.RichText?.asText(): RichBlockText? =
        this?.toFormattedText()?.takeIf { it.text.isNotBlank() }?.let(text)

    private fun TdApi.PageBlockCaption?.asCaption(): RichCaption? = this?.let { caption(it.text, it.credit) }

    private fun caption(value: TdApi.RichText?, credit: TdApi.RichText?): RichCaption? {
        val body = value.asText()
        val attribution = credit?.let { TdApi.RichTextItalic(it).asText() }
        return if (body == null && attribution == null) null else RichCaption(body, attribution)
    }
}
