package dev.tgclient.settings

import java.text.Normalizer
import java.util.Locale

internal data class SettingsSearchText(
    val title: String,
    val summary: String?,
    val keywords: String
)

internal data class SettingsMatch(
    val title: List<IntRange> = emptyList(),
    val summary: List<IntRange> = emptyList()
)

private val wordPattern = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}\\p{M}]*")
private val marks = Regex("\\p{M}+")
private val letterWithMarks = Regex("\\P{M}\\p{M}*")

private fun foldForSearch(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(marks, "")

internal fun settingsSearchTerms(query: String): Set<String> =
    wordPattern.findAll(foldForSearch(query)).map { it.value }.toSet()

internal fun SettingsSearchText.match(terms: Set<String>): SettingsMatch? {
    if (terms.isEmpty()) return SettingsMatch()
    val remaining = terms.toMutableSet()

    fun highlights(text: String): List<IntRange> = buildList {
        for (word in wordPattern.findAll(text)) {
            val folded = foldForSearch(word.value)
            val matching = terms.filter { folded.startsWith(it) }
            val longest = matching.maxOfOrNull { it.length } ?: continue
            remaining.removeAll(matching)
            var length = 0
            // Keep highlight boundaries in the original text, including any combining marks.
            for (letter in letterWithMarks.findAll(word.value)) {
                length += foldForSearch(letter.value).length
                if (length >= longest) {
                    add(word.range.first..(word.range.first + letter.range.last))
                    break
                }
            }
        }
    }

    val titleHighlights = highlights(title)
    val summaryHighlights = summary?.let(::highlights).orEmpty()
    if (remaining.isNotEmpty()) {
        val keywordTerms = settingsSearchTerms(keywords)
        remaining.removeAll { term -> keywordTerms.any { it.startsWith(term) } }
    }
    return if (remaining.isEmpty()) SettingsMatch(titleHighlights, summaryHighlights) else null
}
