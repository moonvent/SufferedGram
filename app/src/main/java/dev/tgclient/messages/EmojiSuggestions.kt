package dev.tgclient.messages

import android.content.Context
import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.drinkless.tdlib.TdApi

/** Letters typed after the colon before emoji are suggested. One is too few: ":D" and ":P" are complete as they are. */
private const val MIN_QUERY = 2
private const val MAX_KEYWORDS = 12
private const val MAX_EMOJI = 60

/** The :word at the cursor: [start] is the colon itself, [end] the end of the word, [text] what is typed before the cursor. */
internal data class EmojiQuery(val start: Int, val end: Int, val text: String)

private fun Char.isKeywordPart() = isLetterOrDigit() || this == '_'

internal fun TextFieldValue.emojiQuery(): EmojiQuery? {
    if (!selection.collapsed) return null
    val cursor = selection.start
    var start = cursor
    while (start > 0 && text[start - 1].isKeywordPart()) start--
    if (cursor - start < MIN_QUERY || start == 0 || text[start - 1] != ':') return null
    val colon = start - 1
    // The colon may follow a word directly, but "12:30" and "a::b" are not requests for an emoji.
    if (colon > 0 && (text[colon - 1].isDigit() || text[colon - 1] == ':')) return null
    var end = cursor
    while (end < text.length && text[end].isKeywordPart()) end++
    return EmojiQuery(colon, end, text.substring(start, cursor))
}

internal fun TextFieldValue.withEmoji(query: EmojiQuery, emoji: String) =
    TextFieldValue(text.replaceRange(query.start, query.end, emoji), TextRange(query.start + emoji.length))

/** Keywords in the order their emoji are shown: the closest to what is typed first. */
internal fun closestKeywords(found: List<String>): List<String> =
    found.distinct().sortedWith(compareBy(String::length).thenBy { it }).take(MAX_KEYWORDS)

/** Emoji whose keywords start with [query]. The keywords come from Telegram's server once per language, then from the local database. */
internal suspend fun TdClient.emojiFor(query: String, languages: Array<String>): List<String> = try {
    // SearchEmojis returns the emoji of a keyword sorted by code. GetKeywordEmojis keeps the server's order, the usual ones first.
    val found = send(TdApi.SearchEmojis(query.replace('_', ' '), languages)).emojiKeywords.map { it.keyword }
    coroutineScope {
        closestKeywords(found).map { async { send(TdApi.GetKeywordEmojis(it, languages)).emojis.asList() } }.awaitAll()
    }.flatten().map(::colorful).distinct().take(MAX_EMOJI)
} catch (_: TdException) {
    // Suggestions are optional: without a network the keywords of a new language are not there yet.
    emptyList()
}

/** Characters such as ❤ are drawn as plain text signs unless a variation selector follows. */
private fun colorful(emoji: String): String {
    val first = emoji.codePointAt(0)
    val single = Character.charCount(first) == emoji.length
    return if (single && !UCharacter.hasBinaryProperty(first, UProperty.EMOJI_PRESENTATION)) emoji + '\ufe0f' else emoji
}

/** English always works, whatever the keyboard is set to. */
private fun Context.keywordLanguages(): Array<String> {
    val keyboard = getSystemService(InputMethodManager::class.java)?.currentInputMethodSubtype?.languageTag
    // "zz" is a keyboard without a language.
    return setOfNotNull("en", keyboard?.takeUnless { it.isBlank() || it.startsWith("zz") }).toTypedArray()
}

/** Emoji for the :word being typed. */
@Composable
internal fun EmojiSuggestions(input: TextFieldValue, session: MessageSession, onPick: (TextFieldValue) -> Unit) {
    val query = remember(input.text, input.selection) { input.emojiQuery() } ?: return
    val context = LocalContext.current
    // The previous row stays until the next one arrives, so it does not blink between letters.
    var emoji by remember(session) { mutableStateOf(emptyList<String>()) }
    val row = rememberLazyListState()
    LaunchedEffect(session, query.text) {
        delay(80)
        emoji = session.emojiFor(query.text, context.keywordLanguages())
        row.scrollToItem(0)
    }
    if (emoji.isEmpty()) return
    LazyRow(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer), row,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
    ) {
        items(emoji, key = { it }) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { onPick(input.withEmoji(query, it)) },
                contentAlignment = Alignment.Center
            ) {
                Text(it, fontSize = 28.sp, maxLines = 1)
            }
        }
    }
}
