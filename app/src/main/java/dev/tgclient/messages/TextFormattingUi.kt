package dev.tgclient.messages

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.MutableState
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import org.drinkless.tdlib.TdApi

/** The address as it is sent, or null while it cannot be one. */
internal fun linkAddress(value: String): String? {
    val input = value.trim()
    if (input.startsWith("tg://", ignoreCase = true)) return input.takeIf { it.length > 5 && it.none(Char::isWhitespace) }
    return browserUrl(input)?.takeIf { '.' in it.substringAfter("://").substringBefore('/').substringBefore('?').trim('.') }
}

/** Shows the formats in the text field while the message is being written. */
@Composable
internal fun rememberFormattingPreview(content: TdApi.FormattedText): VisualTransformation {
    val colors = MaterialTheme.colorScheme
    return remember(content, colors) {
        if (content.entities.isEmpty()) VisualTransformation.None
        else FormattingPreview(content, colors.primary, colors.onSurface.copy(alpha = 0.12f))
    }
}

private class FormattingPreview(
    private val content: TdApi.FormattedText, private val accent: Color, private val shade: Color
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        // The field can be a letter ahead of the draft.
        val current = content.replacingText(text.text)
        val spans = current.entities.mapNotNull { entity ->
            val style = style(entity.type) ?: return@mapNotNull null
            val start = entity.offset.coerceIn(0, text.length)
            AnnotatedString.Range(style, start, (start + entity.length).coerceAtMost(text.length))
        }
        return TransformedText(AnnotatedString(text.text, spans), OffsetMapping.Identity)
    }

    private fun style(type: TdApi.TextEntityType): SpanStyle? = when (type) {
        is TdApi.TextEntityTypeBold -> SpanStyle(fontWeight = FontWeight.Bold)
        is TdApi.TextEntityTypeItalic -> SpanStyle(fontStyle = FontStyle.Italic)
        is TdApi.TextEntityTypeUnderline -> SpanStyle(textDecoration = TextDecoration.Underline)
        is TdApi.TextEntityTypeStrikethrough -> SpanStyle(textDecoration = TextDecoration.LineThrough)
        is TdApi.TextEntityTypeSpoiler -> SpanStyle(background = shade)
        is TdApi.TextEntityTypeCode, is TdApi.TextEntityTypePre, is TdApi.TextEntityTypePreCode ->
            SpanStyle(fontFamily = FontFamily.Monospace, background = shade)
        is TdApi.TextEntityTypeBlockQuote, is TdApi.TextEntityTypeExpandableBlockQuote -> SpanStyle(background = accent.copy(alpha = 0.14f))
        is TdApi.TextEntityTypeTextUrl -> SpanStyle(color = accent, textDecoration = TextDecoration.Underline)
        is TdApi.TextEntityTypeMentionName -> SpanStyle(color = accent)
        else -> null
    }
}

/** Whether a finger is on the text field. The formats wait for it to go: the field moving under it would change the selection. */
internal fun Modifier.trackTouch(touched: MutableState<Boolean>) = pointerInput(touched) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        touched.value = true
        try {
            do { val event = awaitPointerEvent(PointerEventPass.Final) } while (event.changes.any { it.pressed })
        } finally {
            touched.value = false
        }
    }
}

/** The formats for the selected words. Under the text: Android's own menu covers what is above it. */
@Composable
internal fun FormattingRow(
    content: TdApi.FormattedText, input: TextFieldValue, enabled: Boolean, touched: State<Boolean>,
    change: ((TdApi.FormattedText) -> TdApi.FormattedText) -> Unit
) {
    // The dialog keeps its own range: the field can drop the selection when it loses the focus.
    var linking by remember { mutableStateOf<TextRange?>(null) }
    val current = remember(content, input.text) { content.replacingText(input.text) }
    val start = input.selection.min
    val end = input.selection.max
    val wanted = enabled && current.formatSpan(start, end) != null
    var shown by remember { mutableStateOf(false) }
    if (!touched.value) SideEffect { shown = wanted }
    if (shown) Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)
    ) {
        val linked = current.linkIn(start, end) != null
        IconToggleButton(linked, { linking = input.selection }) {
            Icon(painterResource(R.drawable.ic_profile_link), stringResource(R.string.format_link))
        }
        for (format in TextFormat.entries) {
            val label = stringResource(format.label)
            IconToggleButton(
                current.hasFormat(format, start, end), { change { it.toggleFormat(format, start, end) } },
                Modifier.semantics { contentDescription = label }, colors = IconButtonDefaults.iconToggleButtonColors()
            ) {
                val icon = format.icon
                if (icon != null) Icon(painterResource(icon), null)
                else Text(format.letter, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge.merge(format.style))
            }
        }
        IconButton({ change { it.clearFormat(start, end) } }, enabled = current.hasAnyFormat(start, end)) {
            Icon(painterResource(R.drawable.ic_format_clear), stringResource(R.string.format_clear))
        }
    }
    linking?.let { range ->
        LinkDialog(current.linkIn(range.min, range.max), onDismiss = { linking = null }) { url ->
            linking = null
            change { it.withLink(url, range.min, range.max) }
        }
    }
}

@Composable
private fun LinkDialog(existing: String?, onDismiss: () -> Unit, onDone: (String?) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(existing.orEmpty(), TextRange(0, existing.orEmpty().length))) }
    val address = linkAddress(value.text)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.format_link)) },
        text = {
            Column {
                OutlinedTextField(
                    value, { value = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                    label = { Text(stringResource(R.string.format_link_address)) },
                    isError = value.text.isNotBlank() && address == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { address?.let(onDone) })
                )
            }
        },
        confirmButton = {
            TextButton({ onDone(address) }, enabled = address != null) { Text(stringResource(R.string.format_link_save)) }
        },
        dismissButton = {
            Row {
                if (existing != null) TextButton({ onDone(null) }) { Text(stringResource(R.string.format_link_remove)) }
                TextButton(onDismiss) { Text(stringResource(R.string.external_link_cancel)) }
            }
        }
    )
}

private val TextFormat.label get() = when (this) {
    TextFormat.Bold -> R.string.format_bold
    TextFormat.Italic -> R.string.format_italic
    TextFormat.Underline -> R.string.format_underline
    TextFormat.Strikethrough -> R.string.format_strikethrough
    TextFormat.Spoiler -> R.string.format_spoiler
    TextFormat.Code -> R.string.format_code
    TextFormat.Quote -> R.string.format_quote
}

private val TextFormat.icon get() = when (this) {
    TextFormat.Spoiler -> R.drawable.ic_format_spoiler
    TextFormat.Code -> R.drawable.ic_format_code
    TextFormat.Quote -> R.drawable.ic_format_quote
    else -> null
}

private val TextFormat.letter get() = when (this) {
    TextFormat.Bold -> "B"
    TextFormat.Italic -> "I"
    TextFormat.Underline -> "U"
    else -> "S"
}

private val TextFormat.style get() = when (this) {
    TextFormat.Bold -> SpanStyle(fontWeight = FontWeight.Bold)
    TextFormat.Italic -> SpanStyle(fontStyle = FontStyle.Italic, fontFamily = FontFamily.Serif)
    TextFormat.Underline -> SpanStyle(textDecoration = TextDecoration.Underline)
    else -> SpanStyle(textDecoration = TextDecoration.LineThrough)
}
