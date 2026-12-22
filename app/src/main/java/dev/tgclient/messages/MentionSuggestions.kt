package dev.tgclient.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.files.FileRepository
import kotlinx.coroutines.delay
import org.drinkless.tdlib.TdApi

/** Characters typed after the @ before people are suggested. */
private const val MIN_QUERY = 3

@Immutable
internal data class MentionCandidate(
    val userId: Long, val name: String, val firstName: String, val username: String?, val avatar: ChatAvatar
)

/** The @word at the cursor: [start] is the @ itself, [end] the end of the word, [text] what is typed before the cursor. */
internal data class MentionQuery(val start: Int, val end: Int, val text: String)

/** The text with a person put in place of the query, and an entity when they have no username to write. */
internal class InsertedMention(val input: TextFieldValue, val entity: TdApi.TextEntity?)

private fun Char.isNamePart() = isLetterOrDigit() || this == '_'

internal fun TextFieldValue.mentionQuery(): MentionQuery? {
    if (!selection.collapsed) return null
    val cursor = selection.start
    var start = cursor
    while (start > 0 && text[start - 1].isNamePart()) start--
    if (cursor - start < MIN_QUERY || start == 0 || text[start - 1] != '@') return null
    val at = start - 1
    // An e-mail address is not a mention.
    if (at > 0 && (text[at - 1].isNamePart() || text[at - 1] == '@')) return null
    var end = cursor
    while (end < text.length && text[end].isNamePart()) end++
    return MentionQuery(at, end, text.substring(start, cursor))
}

internal fun TextFieldValue.withMention(query: MentionQuery, person: MentionCandidate): InsertedMention {
    val shown = person.username?.let { "@$it" } ?: person.firstName
    val rest = text.substring(query.end)
    val space = if (rest.firstOrNull()?.isWhitespace() == true) "" else " "
    val entity = if (person.username != null) null
        else TdApi.TextEntity(query.start, shown.length, TdApi.TextEntityTypeMentionName(person.userId))
    return InsertedMention(
        TextFieldValue(text.substring(0, query.start) + shown + space + rest, TextRange(query.start + shown.length + 1)),
        entity
    )
}

internal fun TdApi.FormattedText.withEntity(entity: TdApi.TextEntity?): TdApi.FormattedText =
    if (entity == null) this else TdApi.FormattedText(
        text, (entities + entity).sortedWith(compareBy<TdApi.TextEntity> { it.offset }.thenByDescending { it.length }).toTypedArray()
    )

/** Members of the chat whose name or username fits the @word being typed. */
@Composable
internal fun MentionSuggestions(
    input: TextFieldValue, session: MessageSession, files: FileRepository, onPick: (InsertedMention) -> Unit
) {
    val query = remember(input.text, input.selection) { input.mentionQuery() } ?: return
    // The previous list stays until the next one arrives, so it does not blink between letters.
    var people by remember(session) { mutableStateOf(emptyList<MentionCandidate>()) }
    val list = rememberLazyListState()
    LaunchedEffect(session, query.text) {
        delay(120)
        people = session.mentionCandidates(query.text)
        list.scrollToItem(0)
    }
    if (people.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 232.dp).background(colors.surfaceContainer), list) {
        items(people, key = MentionCandidate::userId) { person ->
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(input.withMention(query, person)) }
                    .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Avatar(person.avatar, files, 36.dp)
                Column {
                    Text(
                        person.name, style = MaterialTheme.typography.labelLarge, color = colors.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    person.username?.let {
                        Text(
                            "@$it", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
