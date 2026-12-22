package dev.tgclient.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import kotlin.math.abs

private val mention = Regex("(?<![\\w@])@[A-Za-z]\\w{3,31}")

/** Where the part of [text] past [limit] begins, or null when all of it fits. Telegram counts code points, not UTF-16 units. */
internal fun overflowStart(text: String, limit: Int): Int? =
    if (text.codePointCount(0, text.length) <= limit) null else text.offsetByCodePoints(0, limit)

/** A text field that lets the text grow past its limit and shows in red what will not fit, so that nothing typed is lost. */
@Composable
internal fun LimitedTextField(
    value: String, onChange: (String) -> Unit, limit: Int, label: String, modifier: Modifier = Modifier,
    enabled: Boolean = true, hint: String? = null, singleLine: Boolean = false, maxLines: Int = if (singleLine) 1 else 6
) {
    val colors = MaterialTheme.colorScheme
    val left = limit - value.codePointCount(0, value.length)
    val marks = remember(limit, colors) { LimitMarks(limit, colors.primary, colors.error, colors.errorContainer) }
    OutlinedTextField(
        value, onChange, modifier.fillMaxWidth(), enabled = enabled, singleLine = singleLine, maxLines = maxLines,
        label = { Text(label) }, isError = left < 0, visualTransformation = marks,
        supportingText = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(hint.orEmpty(), Modifier.weight(1f), color = colors.onSurfaceVariant)
                val spoken = pluralStringResource(
                    if (left < 0) R.plurals.text_over_limit else R.plurals.text_left, abs(left), abs(left)
                )
                Text(
                    if (left < 0) "−" + (-left).grouped() else left.grouped(),
                    Modifier.semantics { contentDescription = spoken },
                    color = if (left < 0) colors.error else colors.onSurfaceVariant,
                    fontWeight = if (left < 0) FontWeight.Bold else null
                )
            }
        },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
    )
}

/** Colours @usernames as the links they become, and everything past the limit as an error. */
private class LimitMarks(
    private val limit: Int, private val link: Color, private val error: Color, private val errorBackground: Color
) : VisualTransformation {
    override fun filter(text: androidx.compose.ui.text.AnnotatedString): TransformedText = TransformedText(
        buildAnnotatedString {
            append(text)
            for (match in mention.findAll(text.text)) addStyle(SpanStyle(link), match.range.first, match.range.last + 1)
            overflowStart(text.text, limit)?.let { addStyle(SpanStyle(error, background = errorBackground), it, text.length) }
        },
        OffsetMapping.Identity
    )
}
