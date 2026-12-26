package dev.tgclient.td

import org.drinkless.tdlib.TdApi

/**
 * Flattens a rich message (TDLib page blocks) into plain formatted text with entities, so the
 * previews and archived text can use it without loading media.
 */
fun TdApi.RichMessage.toFormattedText(): TdApi.FormattedText =
    RichTextFlattener().apply { blocks.forEach { block(it) } }.build()

internal fun TdApi.PageBlock.toBlockText(): TdApi.FormattedText =
    RichTextFlattener().apply { block(this@toBlockText) }.build()

internal fun TdApi.RichText.toFormattedText(): TdApi.FormattedText =
    RichTextFlattener().apply { rich(this@toFormattedText) }.build()

private class RichTextFlattener {
    private val out = StringBuilder()
    private val entities = ArrayList<TdApi.TextEntity>()

    fun build(): TdApi.FormattedText {
        val end = out.trimEnd().length
        val kept = entities
            .mapNotNull { e ->
                val length = minOf(e.length, end - e.offset)
                if (length > 0) TdApi.TextEntity(e.offset, length, e.type) else null
            }
            .sortedBy { it.offset }
        return TdApi.FormattedText(out.substring(0, end), kept.toTypedArray())
    }

    fun block(block: TdApi.PageBlock) {
        when (block) {
            is TdApi.PageBlockTitle -> paragraph { styled(TdApi.TextEntityTypeBold()) { rich(block.title) } }
            is TdApi.PageBlockSubtitle -> paragraph { rich(block.subtitle) }
            is TdApi.PageBlockHeader -> paragraph { styled(TdApi.TextEntityTypeBold()) { rich(block.header) } }
            is TdApi.PageBlockSubheader -> paragraph { styled(TdApi.TextEntityTypeBold()) { rich(block.subheader) } }
            is TdApi.PageBlockSectionHeading -> paragraph { styled(TdApi.TextEntityTypeBold()) { rich(block.text) } }
            is TdApi.PageBlockKicker -> paragraph { rich(block.kicker) }
            is TdApi.PageBlockParagraph -> paragraph { rich(block.text) }
            is TdApi.PageBlockPreformatted -> paragraph {
                styled(TdApi.TextEntityTypePreCode(block.language.orEmpty())) { rich(block.text) }
            }
            is TdApi.PageBlockFooter -> paragraph { styled(TdApi.TextEntityTypeItalic()) { rich(block.footer) } }
            is TdApi.PageBlockThinking -> paragraph { styled(TdApi.TextEntityTypeItalic()) { rich(block.text) } }
            is TdApi.PageBlockList -> block.items.forEachIndexed { index, item ->
                if (index == 0) paragraphBreak() else lineBreak()
                out.append(item.label.ifBlank { "•" }).append(' ')
                inline(item.blocks)
            }
            is TdApi.PageBlockBlockQuote -> paragraph {
                styled(TdApi.TextEntityTypeBlockQuote()) { inline(block.blocks); credit(block.credit) }
            }
            is TdApi.PageBlockExpandableBlockQuote -> paragraph {
                styled(TdApi.TextEntityTypeExpandableBlockQuote()) { inline(block.blocks); credit(block.credit) }
            }
            is TdApi.PageBlockPullQuote -> paragraph {
                styled(TdApi.TextEntityTypeItalic()) { rich(block.text) }
                credit(block.credit)
            }
            is TdApi.PageBlockDetails -> {
                paragraph { styled(TdApi.TextEntityTypeBold()) { rich(block.header) } }
                block.blocks.forEach { block(it) }
            }
            else -> Unit
        }
    }

    /** Child blocks of a list item or quote, joined by line breaks instead of paragraphs. */
    private fun inline(blocks: Array<TdApi.PageBlock>) {
        var first = true
        for (child in blocks) {
            val start = out.length
            if (!first) out.append('\n')
            val before = out.length
            when (child) {
                is TdApi.PageBlockParagraph -> rich(child.text)
                is TdApi.PageBlockPreformatted -> rich(child.text)
                is TdApi.PageBlockPullQuote -> rich(child.text)
                is TdApi.PageBlockList -> child.items.forEachIndexed { i, item ->
                    if (i > 0) out.append('\n')
                    out.append(item.label.ifBlank { "•" }).append(' ')
                    inline(item.blocks)
                }
                else -> Unit
            }
            if (out.length == before) out.setLength(start) else first = false
        }
    }

    private fun credit(credit: TdApi.RichText?) {
        val start = out.length
        out.append("\n— ")
        val before = out.length
        rich(credit)
        if (out.length == before) out.setLength(start)
    }

    fun rich(text: TdApi.RichText?) {
        when (text) {
            null -> Unit
            is TdApi.RichTextPlain -> plain(text.text)
            is TdApi.RichTexts -> text.texts.forEach { rich(it) }
            is TdApi.RichTextBold -> styled(TdApi.TextEntityTypeBold()) { rich(text.text) }
            is TdApi.RichTextItalic -> styled(TdApi.TextEntityTypeItalic()) { rich(text.text) }
            is TdApi.RichTextUnderline -> styled(TdApi.TextEntityTypeUnderline()) { rich(text.text) }
            is TdApi.RichTextStrikethrough -> styled(TdApi.TextEntityTypeStrikethrough()) { rich(text.text) }
            is TdApi.RichTextSpoiler -> styled(TdApi.TextEntityTypeSpoiler()) { rich(text.text) }
            is TdApi.RichTextFixed -> styled(TdApi.TextEntityTypeCode()) { rich(text.text) }
            is TdApi.RichTextMathematicalExpression -> styled(TdApi.TextEntityTypeCode()) { out.append(text.expression) }
            is TdApi.RichTextMention -> styled(TdApi.TextEntityTypeMention()) { rich(text.text) }
            is TdApi.RichTextMentionName -> styled(TdApi.TextEntityTypeMentionName(text.userId)) { rich(text.text) }
            is TdApi.RichTextHashtag -> styled(TdApi.TextEntityTypeHashtag()) { rich(text.text) }
            is TdApi.RichTextCashtag -> styled(TdApi.TextEntityTypeCashtag()) { rich(text.text) }
            is TdApi.RichTextBotCommand -> styled(TdApi.TextEntityTypeBotCommand()) { rich(text.text) }
            is TdApi.RichTextEmailAddress -> styled(TdApi.TextEntityTypeEmailAddress()) { rich(text.text) }
            is TdApi.RichTextPhoneNumber -> styled(TdApi.TextEntityTypePhoneNumber()) { rich(text.text) }
            is TdApi.RichTextBankCardNumber -> styled(TdApi.TextEntityTypeBankCardNumber()) { rich(text.text) }
            is TdApi.RichTextUrl -> link(text.url) { rich(text.text) }
            is TdApi.RichTextReferenceLink -> link(text.url) { rich(text.text) }
            is TdApi.RichTextAnchorLink -> link(text.url) { rich(text.text) }
            is TdApi.RichTextCustomEmoji -> out.append(text.alternativeText)
            is TdApi.RichTextSubscript -> rich(text.text)
            is TdApi.RichTextSuperscript -> rich(text.text)
            is TdApi.RichTextMarked -> rich(text.text)
            is TdApi.RichTextDateTime -> rich(text.text)
            is TdApi.RichTextTonAddress -> rich(text.text)
            is TdApi.RichTextDiff -> rich(text.text)
            is TdApi.RichTextReference -> rich(text.text)
            is TdApi.RichTextButton -> when (val type = text.button.type) {
                is TdApi.InlineKeyboardButtonTypeUrl -> link(type.url) { rich(text.button.text) }
                is TdApi.InlineKeyboardButtonTypeUser -> styled(TdApi.TextEntityTypeMentionName(type.userId)) { rich(text.button.text) }
                else -> rich(text.button.text)
            }
            else -> Unit
        }
    }

    private inline fun link(url: String?, body: () -> Unit) {
        if (url.isNullOrBlank()) body() else styled(TdApi.TextEntityTypeTextUrl(url), body)
    }

    private inline fun styled(type: TdApi.TextEntityType, body: () -> Unit) {
        val start = out.length
        body()
        val length = out.length - start
        if (length > 0) entities += TdApi.TextEntity(start, length, type)
    }

    private inline fun paragraph(body: () -> Unit) {
        val start = out.length
        paragraphBreak()
        val before = out.length
        body()
        if (out.length == before) out.setLength(start)
    }

    // Rich texts often carry their own blank lines; collapse runs so spacing stays one blank line.
    private fun plain(text: String) {
        val collapsed = text.replace(BLANK_RUN, "\n\n")
        if (collapsed.startsWith('\n') && (out.isEmpty() || out.endsWith('\n'))) {
            trimTrailingBreaks()
            if (out.isNotEmpty()) out.append(if (collapsed.startsWith("\n\n")) "\n\n" else "\n")
            out.append(collapsed.trimStart('\n'))
        } else {
            out.append(collapsed)
        }
    }

    private fun paragraphBreak() {
        trimTrailingBreaks()
        if (out.isNotEmpty()) out.append("\n\n")
    }

    private fun lineBreak() {
        trimTrailingBreaks()
        if (out.isNotEmpty()) out.append('\n')
    }

    /** Drops trailing whitespace and shortens entities that reached into it. */
    private fun trimTrailingBreaks() {
        var end = out.length
        while (end > 0 && out[end - 1].isWhitespace()) end--
        if (end == out.length) return
        out.setLength(end)
        for (i in entities.indices.reversed()) {
            val e = entities[i]
            val length = minOf(e.length, end - e.offset)
            if (length <= 0) entities.removeAt(i)
            else if (length != e.length) entities[i] = TdApi.TextEntity(e.offset, length, e.type)
        }
    }

    private companion object {
        val BLANK_RUN = Regex("\n[ \\t]*\n(?:[ \\t]*\n)+")
    }
}
