package dev.tgclient.messages

import android.content.ClipData
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch
import dev.tgclient.R
import org.drinkless.tdlib.TdApi

private const val MEDIA_TIMESTAMP = "media-timestamp"
internal val LocalMediaTimestamp = staticCompositionLocalOf<((Long, Int) -> Unit)?> { null }

@Composable
internal fun TextBlock.withMediaTimestampLinks(): AnnotatedString {
    val source = timestampSourceId ?: return text
    val open = LocalMediaTimestamp.current ?: return text
    return remember(text, source, open) {
        AnnotatedString.Builder(text).apply {
            for (timestamp in text.getStringAnnotations(MEDIA_TIMESTAMP, 0, text.length)) {
                val seconds = timestamp.item.toInt()
                addLink(LinkAnnotation.Clickable(timestamp.item, linkStyle) { open(source, seconds) },
                    timestamp.start, timestamp.end)
            }
        }.toAnnotatedString()
    }
}

private const val COPY_TEXT = "copy-text"

/** Copies text to the clipboard; Android 13+ confirms it itself, older versions get a toast. */
@Composable
internal fun rememberTextCopy(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(clipboard, context, scope) {
        { text ->
            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(text, text))) }
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.bot_copied, Toast.LENGTH_SHORT).show()
        }
    }
}

/** Bot commands and inline monospace code copy themselves on tap. */
@Composable
internal fun AnnotatedString.withCopyLinks(): AnnotatedString {
    if (!hasStringAnnotations(COPY_TEXT, 0, length)) return this
    val copy = rememberTextCopy()
    return remember(this, copy) {
        AnnotatedString.Builder(this).apply {
            for (target in getStringAnnotations(COPY_TEXT, 0, this@withCopyLinks.length)) {
                addLink(LinkAnnotation.Clickable(target.item) { copy(target.item) }, target.start, target.end)
            }
        }.toAnnotatedString()
    }
}

private val monospace = SpanStyle(fontFamily = FontFamily.Monospace)
internal val linkStyle = TextLinkStyles(style = SpanStyle(textDecoration = TextDecoration.Underline))
private val schemePrefix = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
private val bareHostPort = Regex("^[^/:?#]+:[0-9]+(?:[/?#]|$)")

internal fun browserUrl(value: String): String? {
    val input = value.trim()
    if (input.isEmpty() || input.any { it.isWhitespace() || it.isISOControl() }) return null
    val hasScheme = schemePrefix.containsMatchIn(input)
    if (!hasScheme && ':' in input.substringBefore('/').substringBefore('?').substringBefore('#') &&
        !bareHostPort.containsMatchIn(input)
    ) return null
    val uri = Uri.parse(when {
        hasScheme -> input
        input.startsWith("//") -> "https:$input"
        else -> "https://$input"
    })
    return uri.toString().takeIf {
        (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) && !uri.host.isNullOrBlank()
    }
}

internal const val CUSTOM_EMOJI_ENTITY = "custom_emoji"

private data class Entity(val start: Int, val end: Int, val type: TdApi.TextEntityType)

private fun Entity.blocksTagFallback(): Boolean = when (type) {
    is TdApi.TextEntityTypeBold, is TdApi.TextEntityTypeItalic, is TdApi.TextEntityTypeUnderline,
    is TdApi.TextEntityTypeStrikethrough, is TdApi.TextEntityTypeSpoiler, is TdApi.TextEntityTypeBlockQuote,
    is TdApi.TextEntityTypeExpandableBlockQuote -> false
    else -> true
}

internal sealed interface MessageMention {
    data class Username(val value: String) : MessageMention
    data class UserId(val value: Long) : MessageMention

    /** As the value of a [MENTION] annotation; a username never starts with a digit. */
    fun encoded(): String = when (this) {
        is Username -> value
        is UserId -> value.toString()
    }

    companion object {
        fun decode(value: String): MessageMention = value.toLongOrNull()?.let(::UserId) ?: Username(value)
    }
}

internal const val MENTION = "mention"

private const val shownTargetLimit = 80

// A link whose text hides its address ("click here") gets the real address after it, as
// "click here [https://example.org/page]", so the reader sees where it leads before tapping.
// Links inside spoilers are left alone so the address does not give the spoiler away.
internal fun withLinkTargets(formatted: TdApi.FormattedText): TdApi.FormattedText = addLinkTargets(formatted).text

/** Whether messages show the addresses of links hidden behind words. A setting; texts that are already formatted stay as they are. */
internal object LinkTargets {
    @Volatile
    var shown = true
}

internal class TextWithTargets(val text: TdApi.FormattedText, val added: ImmutableList<TextSpan> = persistentListOf())

private fun addLinkTargets(formatted: TdApi.FormattedText): TextWithTargets {
    val raw = formatted.text
    val spoilers = formatted.entities.filter { it.type is TdApi.TextEntityTypeSpoiler }
    val inserts = formatted.entities.mapNotNull { entity ->
        val type = entity.type as? TdApi.TextEntityTypeTextUrl ?: return@mapNotNull null
        val start = entity.offset
        val end = start + entity.length
        if (start < 0 || entity.length <= 0 || end > raw.length) return@mapNotNull null
        if (spoilers.any { it.offset < end && it.offset + it.length > start }) return@mapNotNull null
        val target = type.url.trim()
        val shown = raw.substring(start, end).trim()
        if (target.isEmpty() || sameAddress(shown, target)) return@mapNotNull null
        val label = if (target.length <= shownTargetLimit) target else target.take(shownTargetLimit - 1) + "…"
        end to (target to label)
    }.distinctBy { it.first }.sortedBy { it.first }
    if (inserts.isEmpty()) return TextWithTargets(formatted)
    val spans = persistentListOf<TextSpan>().builder()
    val text = StringBuilder()
    val added = ArrayList<TdApi.TextEntity>()
    var cursor = 0
    val shifts = ArrayList<Pair<Int, Int>>() // (position in the original text, characters inserted there)
    for ((at, link) in inserts) {
        text.append(raw, cursor, at)
        val (target, label) = link
        spans += TextSpan(text.length, text.length + label.length + 3)
        text.append(" [")
        added += TdApi.TextEntity(text.length, label.length, TdApi.TextEntityTypeTextUrl(target))
        text.append(label).append(']')
        shifts += at to label.length + 3
        cursor = at
    }
    text.append(raw, cursor, raw.length)
    fun moved(offset: Int, end: Boolean) =
        offset + shifts.sumOf { (at, length) -> if (at < offset || !end && at == offset) length else 0 }
    val entities = formatted.entities.map { entity ->
        val start = moved(entity.offset, end = false)
        val stop = moved(entity.offset + entity.length, end = true)
        TdApi.TextEntity(start, stop - start, entity.type)
    } + added
    return TextWithTargets(TdApi.FormattedText(text.toString(), entities.sortedBy { it.offset }.toTypedArray()), spans.build())
}

private fun sameAddress(shown: String, target: String): Boolean {
    fun bare(value: String) = value.lowercase().removePrefix("https://").removePrefix("http://")
        .removePrefix("www.").trimEnd('/')
    return bare(shown) == bare(target)
}

internal fun formatMessageText(
    original: TdApi.FormattedText?,
    mask: Char,
    revealed: Set<Int>,
    openMention: ((MessageMention) -> Unit)? = null,
    timestampSourceId: Long? = null,
    showTargets: Boolean = LinkTargets.shown,
    reveal: (Int) -> Unit
): ImmutableList<TextBlock> {
    val withTargets = original?.let { if (showTargets) addLinkTargets(it) else TextWithTargets(it) }
    val formatted = withTargets?.text
    val added = withTargets?.added ?: persistentListOf()
    val raw = formatted?.text.orEmpty()
    if (raw.isEmpty()) return persistentListOf()
    if (formatted?.entities.isNullOrEmpty() && '#' !in raw && '$' !in raw) {
        return persistentListOf(TextBlock(AnnotatedString(raw), false, messageId = timestampSourceId))
    }
    val entities = formatted?.entities.orEmpty().mapNotNull { entity ->
        val start = entity.offset
        val end = start.toLong() + entity.length
        if (start < 0 || end <= start || end > raw.length) null else Entity(start, end.toInt(), entity.type)
    }
    val explicitTags = entities.filter {
        it.type is TdApi.TextEntityTypeHashtag || it.type is TdApi.TextEntityTypeCashtag
    }.map { it.start until it.end }
    val fallbackTags = findMessageTags(raw).map(MatchResult::range).filter { range ->
        entities.none { it.start <= range.last && it.end > range.first && it.blocksTagFallback() }
    }.toList()
    val tags = (explicitTags + fallbackTags).sortedBy(IntRange::first)
    if (entities.isEmpty() && tags.isEmpty()) {
        return persistentListOf(TextBlock(AnnotatedString(raw), false, messageId = timestampSourceId))
    }
    val spoilers = entities.filter { it.type is TdApi.TextEntityTypeSpoiler && it.start !in revealed }
    val blocks = persistentListOf<TextBlock>().builder()

    fun addBlock(from: Int, to: Int, code: Boolean = false, quote: Boolean = false) {
        if (from >= to) return
        val activeSpoilers = spoilers.filter { it.start < to && it.end > from }
        val display = if (activeSpoilers.isEmpty()) raw.substring(from, to) else {
            val chars = raw.substring(from, to).toCharArray()
            for (spoiler in activeSpoilers) {
                for (i in maxOf(from, spoiler.start) until minOf(to, spoiler.end)) {
                    if (!chars[i - from].isWhitespace()) chars[i - from] = mask
                }
            }
            chars.concatToString()
        }
        val styled = buildAnnotatedString {
            append(display)
            for ((start, end, type) in entities) {
                if (start >= to || end <= from) continue
                val left = maxOf(start, from) - from
                val right = minOf(end, to) - from
                when (type) {
                    is TdApi.TextEntityTypeBold -> addStyle(SpanStyle(fontWeight = FontWeight.Bold), left, right)
                    is TdApi.TextEntityTypeItalic -> addStyle(SpanStyle(fontStyle = FontStyle.Italic), left, right)
                    is TdApi.TextEntityTypeUnderline ->
                        addStyle(SpanStyle(textDecoration = TextDecoration.Underline), left, right)
                    is TdApi.TextEntityTypeStrikethrough ->
                        addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), left, right)
                    is TdApi.TextEntityTypeCode -> {
                        addStyle(monospace, left, right)
                        if (start >= from && end <= to && activeSpoilers.none { it.start < end && it.end > start }) {
                            addStringAnnotation(COPY_TEXT, raw.substring(start, end), left, right)
                        }
                    }
                    // A block of code inside a quote.
                    is TdApi.TextEntityTypePre, is TdApi.TextEntityTypePreCode -> if (!code) addStyle(monospace, left, right)
                    is TdApi.TextEntityTypeCustomEmoji -> {
                        if (start >= from && end <= to && activeSpoilers.none { it.start < end && it.end > start }) {
                            addStringAnnotation(CUSTOM_EMOJI_ENTITY, type.customEmojiId.toString(), left, right)
                        }
                    }
                    is TdApi.TextEntityTypeMention, is TdApi.TextEntityTypeMentionName -> {
                        addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), left, right)
                        if (activeSpoilers.none { it.start < end && it.end > start }) {
                            val mention = if (type is TdApi.TextEntityTypeMentionName) MessageMention.UserId(type.userId)
                                else MessageMention.Username(raw.substring(start, end).removePrefix("@"))
                            if (openMention == null) addStringAnnotation(MENTION, mention.encoded(), left, right)
                            else addLink(LinkAnnotation.Clickable(raw.substring(start, end), linkStyle) { openMention(mention) },
                                left, right)
                        }
                    }
                    is TdApi.TextEntityTypeBotCommand -> {
                        if (start >= from && end <= to && activeSpoilers.none { it.start < end && it.end > start }) {
                            addStringAnnotation(COPY_TEXT, raw.substring(start, end), left, right)
                        }
                    }
                    is TdApi.TextEntityTypeMediaTimestamp -> {
                        if (activeSpoilers.none { it.start < end && it.end > start }) {
                            addStringAnnotation(MEDIA_TIMESTAMP, type.mediaTimestamp.toString(), left, right)
                        }
                    }
                    is TdApi.TextEntityTypeEmailAddress -> {
                        if (activeSpoilers.none { it.start < end && it.end > start }) {
                            val address = "mailto:" + Uri.encode(raw.substring(start, end), "@")
                            addLink(LinkAnnotation.Url(address, linkStyle), left, right)
                        }
                    }
                    is TdApi.TextEntityTypeUrl, is TdApi.TextEntityTypeTextUrl -> {
                        if (activeSpoilers.none { it.start < end && it.end > start }) {
                            val url = if (type is TdApi.TextEntityTypeTextUrl) type.url else raw.substring(start, end)
                            browserUrl(url)?.let { addLink(LinkAnnotation.Url(it, linkStyle), left, right) }
                        }
                    }
                }
            }
            if (!code) for (tag in tags) {
                val start = tag.first
                val end = tag.last + 1
                if (start >= from && end <= to && activeSpoilers.none { it.start < end && it.end > start }) {
                    addStringAnnotation(MESSAGE_TAG, raw.substring(start, end), start - from, end - from)
                }
            }
            for (spoiler in activeSpoilers) {
                val link = LinkAnnotation.Clickable(spoiler.start.toString(), linkStyle) { reveal(spoiler.start) }
                addLink(link, maxOf(spoiler.start, from) - from, minOf(spoiler.end, to) - from)
            }
        }
        val source = timestampSourceId?.takeIf { styled.hasStringAnnotations(MEDIA_TIMESTAMP, 0, styled.length) }
        blocks += TextBlock(styled, code, source, quote, from, timestampSourceId, added)
    }

    var cursor = 0
    for (entity in entities.sortedBy(Entity::start)) {
        val code = entity.type is TdApi.TextEntityTypePre || entity.type is TdApi.TextEntityTypePreCode
        val quote = entity.type is TdApi.TextEntityTypeBlockQuote || entity.type is TdApi.TextEntityTypeExpandableBlockQuote
        if (entity.start < cursor || !code && !quote) continue
        val before = if (entity.start > cursor && raw[entity.start - 1] == '\n') entity.start - 1 else entity.start
        addBlock(cursor, before)
        val after = if (raw[entity.end - 1] == '\n') entity.end - 1 else entity.end
        addBlock(entity.start, after, code, quote)
        cursor = entity.end
        if (cursor < raw.length && raw[cursor] == '\n') cursor++
    }
    addBlock(cursor, raw.length)
    return blocks.build()
}
