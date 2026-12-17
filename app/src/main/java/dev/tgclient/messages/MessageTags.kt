package dev.tgclient.messages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation

private const val tagCharacters = "\\p{L}\\p{M}\\p{Nd}_\\u00B7\\u200C\\u0D80-\\u0DFF"
private val tagPattern = Regex(
    """(?<![$tagCharacters/#@?=&.%\x24])""" +
        """(?:#(?=[$tagCharacters]*\p{L})[$tagCharacters]{1,256}|\x24(?:1INCH|[A-Z]{1,8}))""" +
        """(?:@[a-zA-Z0-9_]{3,32})?(?![$tagCharacters#\x24])"""
)

internal const val MESSAGE_TAG = "message-tag"
internal val LocalMessageTagSearch = staticCompositionLocalOf<((String) -> Unit)?> { null }

internal fun findMessageTags(text: String): Sequence<MatchResult> =
    if ('#' in text || '$' in text) tagPattern.findAll(text) else emptySequence()

internal fun isTagQuery(query: String): Boolean =
    query.length > 1 && (query[0] == '#' || query[0] == '$') && query.none(Char::isWhitespace)

@Composable
internal fun AnnotatedString.withMessageTagLinks(): AnnotatedString {
    val onSearch = LocalMessageTagSearch.current
    if (onSearch == null || !hasStringAnnotations(MESSAGE_TAG, 0, length)) return this
    return remember(this, onSearch) {
        val text = this
        AnnotatedString.Builder(text).apply {
            for (tag in text.getStringAnnotations(MESSAGE_TAG, 0, text.length)) {
                addLink(LinkAnnotation.Clickable(tag.item, linkStyle) { onSearch(tag.item) }, tag.start, tag.end)
            }
        }.toAnnotatedString()
    }
}
