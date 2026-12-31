package dev.tgclient.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import dev.tgclient.ui.AccessibleDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.previewText
import dev.tgclient.files.FileRepository

@Composable
internal fun EditMessageComposer(session: MessageSession, state: ComposerState, edit: MessageEdit, files: FileRepository) {
    var text by remember(edit) { mutableStateOf(edit.original) }
    var input by remember(edit) { mutableStateOf(TextFieldValue(edit.original.text, TextRange(edit.original.text.length))) }
    val fieldTouched = remember { mutableStateOf(false) }
    val context = LocalContext.current
    val previous = remember(edit, context) { edit.original.previewText(context) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surface).navigationBarsPadding().imePadding()) {
        AccessibleDivider(color = colors.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_edit_hand), null, Modifier.padding(end = 6.dp), tint = colors.primary)
                    Text(stringResource(R.string.message_editing), color = colors.primary)
                }
                if (previous.isNotBlank()) {
                    Text(previous, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = { session.cancelEdit() }, enabled = !state.sending) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.message_edit_cancel))
            }
        }
        if (!state.sending) MentionSuggestions(input, session, files) {
            text = text.replacingText(it.input.text).withEntity(it.entity)
            input = it.input
        }
        if (!state.sending) EmojiSuggestions(input, session) {
            text = text.replacingText(it.text)
            input = it
        }
        if (state.editError) {
            Text(stringResource(R.string.message_edit_error), Modifier.padding(horizontal = 16.dp), color = colors.error)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.Bottom) {
            TextField(
                value = input,
                onValueChange = { next ->
                    val start = minOf(input.selection.min, next.selection.min)
                    val removed = (input.text.length - next.text.length).coerceAtLeast(0)
                    val end = maxOf(input.selection.max, start + removed)
                    text = text.replacingText(next.text, start, end)
                    input = next
                },
                modifier = Modifier.weight(1f).trackTouch(fieldTouched),
                enabled = !state.sending, maxLines = 6, visualTransformation = rememberFormattingPreview(text),
                placeholder = { Text(stringResource(R.string.message_compose)) },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = colors.surface,
                    unfocusedContainerColor = colors.surface,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                )
            )
            IconButton(
                onClick = { session.applyEdit(edit, text) },
                enabled = !state.sending && (edit.caption || text.text.isNotBlank())
            ) {
                Icon(painterResource(R.drawable.ic_send), stringResource(R.string.message_send))
            }
        }
        FormattingRow(text, input, enabled = !state.sending, fieldTouched) { change -> text = change(text) }
    }
}
