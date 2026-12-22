package dev.tgclient.messages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import kotlin.math.abs
import org.drinkless.tdlib.TdApi

/** A fragment of the original message. [position] is where its sender saw it, in UTF-16 units of the plain text. */
@Immutable
internal data class QuoteRange(val text: String, val position: Int)

/** The quoted fragment to mark in the message a reply led to. */
@Immutable
internal data class QuoteHighlight(val messageId: Long, val quote: QuoteRange)

internal val LocalQuoteHighlight = compositionLocalOf<QuoteHighlight?> { null }

internal data class QuoteSource(val messageId: Long, val text: TdApi.FormattedText, val maxLength: Int)

private fun TdApi.TextEntityType.allowedInQuote() = when (this) {
    is TdApi.TextEntityTypeBold, is TdApi.TextEntityTypeItalic, is TdApi.TextEntityTypeUnderline,
    is TdApi.TextEntityTypeStrikethrough, is TdApi.TextEntityTypeSpoiler, is TdApi.TextEntityTypeCustomEmoji,
    is TdApi.TextEntityTypeDateTime -> true
    else -> false
}

/** The part [start] until [end] of a message as TDLib wants it: trimmed, with only the formatting a quote may keep. */
internal fun textQuote(source: TdApi.FormattedText, start: Int, end: Int): TdApi.InputTextQuote? {
    val raw = source.text
    var left = minOf(start, end).coerceIn(0, raw.length)
    var right = maxOf(start, end).coerceIn(0, raw.length)
    while (left < right && raw[left].isWhitespace()) left++
    while (right > left && raw[right - 1].isWhitespace()) right--
    if (left == right) return null
    val entities = source.entities.orEmpty().mapNotNull { entity ->
        if (!entity.type.allowedInQuote()) return@mapNotNull null
        val from = maxOf(entity.offset, left)
        val to = minOf(entity.offset + entity.length, right)
        // Half of a custom emoji or a date is not one.
        val whole = from == entity.offset && to == entity.offset + entity.length
        val divisible = entity.type !is TdApi.TextEntityTypeCustomEmoji && entity.type !is TdApi.TextEntityTypeDateTime
        if (from < to && (whole || divisible)) TdApi.TextEntity(from - left, to - from, entity.type) else null
    }
    return TdApi.InputTextQuote(TdApi.FormattedText(raw.substring(left, right), entities.toTypedArray()), emptyArray(), left)
}

/** Where the quote is in the shown text; of several matches, the one nearest to the position its sender saw. */
internal fun findQuote(text: String, quote: QuoteRange): IntRange? {
    if (quote.text.isEmpty()) return null
    var best = -1
    var index = text.indexOf(quote.text)
    while (index >= 0) {
        if (best < 0 || abs(index - quote.position) < abs(best - quote.position)) best = index
        index = text.indexOf(quote.text, index + 1)
    }
    return if (best < 0) null else best until best + quote.text.length
}

@Composable
internal fun AnnotatedString.withQuoteMark(quote: QuoteRange?): AnnotatedString {
    if (quote == null) return this
    val mark = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)
    return remember(this, quote, mark) {
        val range = findQuote(text, quote) ?: return@remember this
        AnnotatedString.Builder(this).apply {
            addStyle(SpanStyle(background = mark), range.first, range.last + 1)
        }.toAnnotatedString()
    }
}

@Composable
internal fun QuotePicker(source: QuoteSource, onDismiss: () -> Unit, onQuote: (TdApi.InputTextQuote) -> Unit) {
    var value by remember(source) { mutableStateOf(TextFieldValue(source.text.text)) }
    val quote = remember(source, value.selection) { textQuote(source.text, value.selection.start, value.selection.end) }
    val tooLong = quote != null && quote.text.text.length > source.maxLength
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.quote_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (tooLong) stringResource(R.string.quote_too_long, source.maxLength) else stringResource(R.string.quote_hint),
                    color = if (tooLong) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
                BasicTextField(
                    value = value,
                    // Read-only: keep the text and take only the selection.
                    onValueChange = { value = value.copy(selection = it.selection) },
                    readOnly = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { quote?.let(onQuote) }, enabled = quote != null && !tooLong) {
                Text(stringResource(R.string.quote_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = { value = value.copy(selection = TextRange(0, value.text.length)) }) {
                Text(stringResource(R.string.quote_select_all))
            }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.message_actions_cancel)) }
        }
    )
}
