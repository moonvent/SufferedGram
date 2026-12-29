package dev.tgclient.messages

import org.drinkless.tdlib.TdApi

/** What the user can do to the selected words of a message being written. */
internal enum class TextFormat { Bold, Italic, Underline, Strikethrough, Spoiler, Code, Quote }

private fun TdApi.TextEntityType.format(): TextFormat? = when (this) {
    is TdApi.TextEntityTypeBold -> TextFormat.Bold
    is TdApi.TextEntityTypeItalic -> TextFormat.Italic
    is TdApi.TextEntityTypeUnderline -> TextFormat.Underline
    is TdApi.TextEntityTypeStrikethrough -> TextFormat.Strikethrough
    is TdApi.TextEntityTypeSpoiler -> TextFormat.Spoiler
    is TdApi.TextEntityTypeCode, is TdApi.TextEntityTypePre, is TdApi.TextEntityTypePreCode -> TextFormat.Code
    is TdApi.TextEntityTypeBlockQuote, is TdApi.TextEntityTypeExpandableBlockQuote -> TextFormat.Quote
    else -> null
}

/** The part of the selection that a format applies to: without spaces at its edges, a quote takes whole lines. */
internal fun TdApi.FormattedText.formatSpan(start: Int, end: Int, format: TextFormat? = null): TextSpan? {
    var from = start.coerceIn(0, text.length)
    var to = end.coerceIn(from, text.length)
    while (from < to && text[from].isWhitespace()) from++
    while (to > from && text[to - 1].isWhitespace()) to--
    if (from == to) return null
    if (format != TextFormat.Quote) return TextSpan(from, to)
    return TextSpan(text.lastIndexOf('\n', from - 1) + 1, text.indexOf('\n', to).let { if (it < 0) text.length else it })
}

/** Whether all of the selection has the format. */
internal fun TdApi.FormattedText.hasFormat(format: TextFormat, start: Int, end: Int): Boolean {
    val span = formatSpan(start, end, format) ?: return false
    var covered = span.start
    for (entity in entities.filter { it.type.format() == format }.sortedBy { it.offset }) {
        if (entity.offset > covered) break
        covered = maxOf(covered, entity.offset + entity.length)
    }
    return covered >= span.end
}

internal fun TdApi.FormattedText.toggleFormat(format: TextFormat, start: Int, end: Int): TdApi.FormattedText {
    val span = formatSpan(start, end, format) ?: return this
    if (hasFormat(format, start, end)) return cut(span) { it.format() == format }
    val cleared = cut(span) {
        val other = it.format()
        when (format) {
            TextFormat.Quote -> other == TextFormat.Quote
            // Code stands alone: the server drops every other format inside it.
            TextFormat.Code -> other != TextFormat.Quote
            else -> other == TextFormat.Code
        }
    }
    return cleared.with(span, when (format) {
        TextFormat.Bold -> TdApi.TextEntityTypeBold()
        TextFormat.Italic -> TdApi.TextEntityTypeItalic()
        TextFormat.Underline -> TdApi.TextEntityTypeUnderline()
        TextFormat.Strikethrough -> TdApi.TextEntityTypeStrikethrough()
        TextFormat.Spoiler -> TdApi.TextEntityTypeSpoiler()
        TextFormat.Code -> if (text.indexOf('\n', span.start) in span.start until span.end) TdApi.TextEntityTypePre()
            else TdApi.TextEntityTypeCode()
        TextFormat.Quote -> TdApi.TextEntityTypeBlockQuote()
    }, join = format != TextFormat.Code && format != TextFormat.Quote)
}

/** Puts an address behind the selected words, or takes it away when [url] is null. */
internal fun TdApi.FormattedText.withLink(url: String?, start: Int, end: Int): TdApi.FormattedText {
    val span = formatSpan(start, end) ?: return this
    if (url == null) {
        val removed = entities.filterNot { it.type is TdApi.TextEntityTypeTextUrl && it.overlaps(span) }
        return TdApi.FormattedText(text, removed.toTypedArray())
    }
    return cut(span) {
        it is TdApi.TextEntityTypeTextUrl || it is TdApi.TextEntityTypeMentionName || it.format() == TextFormat.Code
    }.with(span, TdApi.TextEntityTypeTextUrl(url), join = false)
}

/** The address behind the selected words. */
internal fun TdApi.FormattedText.linkIn(start: Int, end: Int): String? {
    val span = formatSpan(start, end) ?: return null
    return entities.firstOrNull { it.type is TdApi.TextEntityTypeTextUrl && it.overlaps(span) }
        ?.let { (it.type as TdApi.TextEntityTypeTextUrl).url }
}

internal fun TdApi.FormattedText.hasAnyFormat(start: Int, end: Int): Boolean {
    val span = formatSpan(start, end) ?: return false
    return entities.any { it.overlaps(span) && (it.type.format() != null || it.type is TdApi.TextEntityTypeTextUrl) }
}

internal fun TdApi.FormattedText.clearFormat(start: Int, end: Int): TdApi.FormattedText {
    val span = formatSpan(start, end) ?: return this
    val lines = formatSpan(start, end, TextFormat.Quote) ?: return this
    return cut(span) { it is TdApi.TextEntityTypeTextUrl || it.format().let { format -> format != null && format != TextFormat.Quote } }
        .cut(lines) { it.format() == TextFormat.Quote }
}

private fun TdApi.TextEntity.overlaps(span: TextSpan) = offset < span.end && offset + length > span.start

/** Takes the matching entities off [span] and leaves what sticks out on either side. */
private fun TdApi.FormattedText.cut(span: TextSpan, matches: (TdApi.TextEntityType) -> Boolean): TdApi.FormattedText {
    val kept = entities.flatMap { entity ->
        val end = entity.offset + entity.length
        val type = entity.type
        when {
            !entity.overlaps(span) || !matches(type) -> listOf(entity)
            // These stand for one person or one picture and cannot be divided.
            type is TdApi.TextEntityTypeMentionName || type is TdApi.TextEntityTypeCustomEmoji -> emptyList()
            else -> listOfNotNull(
                TdApi.TextEntity(entity.offset, span.start - entity.offset, type).takeIf { it.length > 0 },
                // A quote that goes on starts after the line break.
                (if (type.format() == TextFormat.Quote) span.end + 1 else span.end).let { from ->
                    TdApi.TextEntity(from, end - from, type).takeIf { it.length > 0 }
                }
            )
        }
    }
    return TdApi.FormattedText(text, kept.toTypedArray())
}

private fun TdApi.FormattedText.with(span: TextSpan, type: TdApi.TextEntityType, join: Boolean): TdApi.FormattedText {
    val (joined, rest) = entities.partition {
        join && it.type.format() == type.format() && it.offset <= span.end && it.offset + it.length >= span.start
    }
    val from = minOf(span.start, joined.minOfOrNull { it.offset } ?: span.start)
    val to = maxOf(span.end, joined.maxOfOrNull { it.offset + it.length } ?: span.end)
    val all = (rest + TdApi.TextEntity(from, to - from, type))
        .sortedWith(compareBy<TdApi.TextEntity> { it.offset }.thenByDescending { it.length })
    return TdApi.FormattedText(text, all.toTypedArray())
}
