package dev.tgclient.search

internal data class SearchSnippet(
    val text: String,
    val highlights: List<IntRange>,
    val hasEarlierText: Boolean,
    val hasLaterText: Boolean
)

private val termSeparator = Regex("[\\s\\p{Z}]+")
private const val SNIPPET_LENGTH = 132
private const val MATCH_CONTEXT = 20

internal fun searchSnippet(text: String, query: String): SearchSnippet {
    val phrase = query.trim()
    val words = phrase.split(termSeparator).filter { it.isNotEmpty() }.distinct()
    val phraseIndex = if (phrase.isNotEmpty()) text.indexOf(phrase, ignoreCase = true) else -1
    val terms = if (phraseIndex >= 0) listOf(phrase) else words
    val firstMatch = if (phraseIndex >= 0) phraseIndex else
        terms.map { text.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0

    val desiredStart = (firstMatch - MATCH_CONTEXT).coerceIn(0, (text.length - SNIPPET_LENGTH).coerceAtLeast(0))
    val start = if (desiredStart > 0 && text[desiredStart].isLowSurrogate()) desiredStart - 1 else desiredStart
    val desiredEnd = (start + SNIPPET_LENGTH).coerceAtMost(text.length)
    val end = if (desiredEnd < text.length && text[desiredEnd].isLowSurrogate()) desiredEnd + 1 else desiredEnd
    val excerpt = text.substring(start, end)

    val highlights = buildList {
        for (term in terms) {
            var match = excerpt.indexOf(term, ignoreCase = true)
            while (match >= 0) {
                add(match until match + term.length)
                match = excerpt.indexOf(term, startIndex = match + term.length, ignoreCase = true)
            }
        }
    }
    return SearchSnippet(excerpt, highlights, start > 0, end < text.length)
}
