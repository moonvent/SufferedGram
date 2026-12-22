package dev.tgclient.messages

import dev.tgclient.ui.LocalSemanticColours
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles

private const val tagCharacters = "\\p{L}\\p{M}\\p{Nd}_\\u00B7\\u200C\\u0D80-\\u0DFF"
private val tagPattern = Regex(
    """(?<![$tagCharacters/#@?=&.%\x24])""" +
        """(?:#(?=[$tagCharacters]*\p{L})[$tagCharacters]{1,256}|\x24(?:1INCH|[A-Z]{1,8}))""" +
        """(?:@[a-zA-Z0-9_]{3,32})?(?![$tagCharacters#\x24])"""
)

internal const val MESSAGE_TAG = "message-tag"
internal val LocalMessageTagSearch = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Opens whoever a mention in a message names. Texts formatted without a handler of their own use it. */
internal val LocalMentionOpen = staticCompositionLocalOf<((MessageMention) -> Unit)?> { null }

internal fun findMessageTags(text: String): Sequence<MatchResult> =
    if ('#' in text || '$' in text) tagPattern.findAll(text) else emptySequence()

internal fun isTagQuery(query: String): Boolean =
    query.length > 1 && (query[0] == '#' || query[0] == '$') && query.none(Char::isWhitespace)

@Composable
internal fun AnnotatedString.withMessageTagLinks(): AnnotatedString {
    val onSearch = LocalMessageTagSearch.current
    val tint = LocalSemanticColours.current.link
    val onMention = LocalMentionOpen.current
    val hasTags = onSearch != null && hasStringAnnotations(MESSAGE_TAG, 0, length)
    val hasMentions = onMention != null && hasStringAnnotations(MENTION, 0, length)
    if (!hasTags && !hasMentions && (tint == Color.Unspecified || !hasLinkAnnotations(0, length))) return this
    return remember(this, onSearch, onMention, tint) {
        val style = if (tint == Color.Unspecified) linkStyle else {
            TextLinkStyles(style = linkStyle.style?.copy(color = tint))
        }
        val text = if (tint == Color.Unspecified) this else mapAnnotations { range ->
            val link = when (val item = range.item) {
                is LinkAnnotation.Url -> item.copy(styles = style)
                is LinkAnnotation.Clickable -> item.copy(styles = style)
                else -> return@mapAnnotations range
            }
            AnnotatedString.Range(link, range.start, range.end, range.tag)
        }
        if (!hasTags && !hasMentions) text else AnnotatedString.Builder(text).apply {
            if (onMention != null) for (mention in text.getStringAnnotations(MENTION, 0, text.length)) {
                addLink(
                    LinkAnnotation.Clickable(mention.item, style) { onMention(MessageMention.decode(mention.item)) },
                    mention.start, mention.end
                )
            }
            if (onSearch != null) for (tag in text.getStringAnnotations(MESSAGE_TAG, 0, text.length)) {
                addLink(LinkAnnotation.Clickable(tag.item, style) { onSearch(tag.item) }, tag.start, tag.end)
            }
        }.toAnnotatedString()
    }
}
