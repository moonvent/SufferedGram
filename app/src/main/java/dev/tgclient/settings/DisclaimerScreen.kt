package dev.tgclient.settings

import android.text.Annotation
import android.text.Spanned
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.profile.ProfileTopBar
import kotlin.math.roundToInt

private val ContentPadding = 20.dp
private val ItemSpacing = 16.dp
private const val RevealDurationMillis = 200

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DisclaimerScreen(
    onAccept: () -> Unit,
    onClose: () -> Unit,
    onBack: (() -> Unit)? = null
) {
    val title = stringResource(R.string.disclaimer_first_title)
    var unlocked by rememberSaveable { mutableStateOf(false) }
    var showAccept by remember { mutableStateOf(unlocked) }
    val scroll = rememberScrollState()
    val reduceMotion = LocalReduceMotion.current

    fun unlock() {
        unlocked = true
    }

    LaunchedEffect(unlocked) {
        if (!unlocked || showAccept) return@LaunchedEffect
        // Bring the top into view so the button can animate on screen.
        try {
            if (reduceMotion) scroll.scrollTo(0)
            else if (scroll.value != 0) scroll.animateScrollTo(0, tween(RevealDurationMillis))
        } finally {
            showAccept = true
        }
    }

    Scaffold(topBar = {
        if (onBack == null) TopAppBar(title = { Text(title, Modifier.semantics { heading() }) })
        else ProfileTopBar(title, onBack)
    }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(scroll).padding(vertical = ContentPadding)
        ) {
            AnimatedVisibility(
                visible = showAccept,
                enter = if (reduceMotion) EnterTransition.None else {
                    fadeIn(tween(RevealDurationMillis)) +
                        expandVertically(tween(RevealDurationMillis), expandFrom = Alignment.Top)
                }
            ) {
                Button(
                    onClick = onAccept,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = ContentPadding).padding(bottom = ItemSpacing)
                ) {
                    Text(stringResource(R.string.disclaimer_accept), textAlign = TextAlign.Center)
                }
            }
            DisclaimerBody(onUnlock = if (unlocked) null else ::unlock)
            TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth().padding(horizontal = ContentPadding)) {
                Text(stringResource(R.string.disclaimer_close))
            }
        }
    }
}

// Read again from Settings: the text and a way back, with nothing to accept or decline.
@Composable
internal fun DisclaimerReviewScreen(onBack: () -> Unit) {
    Scaffold(topBar = { ProfileTopBar(stringResource(R.string.disclaimer_title), onBack) }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(vertical = ContentPadding)
        ) {
            DisclaimerBody(onUnlock = null)
            TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth().padding(horizontal = ContentPadding)) {
                Text(stringResource(R.string.disclaimer_close))
            }
        }
    }
}

@Composable
private fun DisclaimerBody(onUnlock: (() -> Unit)?) {
    Text(
        stringResource(R.string.disclaimer_body),
        Modifier.fillMaxWidth().padding(horizontal = ContentPadding).padding(bottom = ItemSpacing),
        style = MaterialTheme.typography.bodyLarge
    )
    if (onUnlock != null) UnlockSentence(onUnlock)
}

@Composable
private fun UnlockSentence(onUnlock: (() -> Unit)?) {
    val resource = LocalResources.current.getText(R.string.disclaimer_unlock)
    val body = resource.toString()
    val unlockRange = remember(resource) {
        (resource as? Spanned)?.let { text ->
            text.getSpans(0, text.length, Annotation::class.java)
                .firstOrNull { it.key == "action" && it.value == "unlock" }
                ?.let { text.getSpanStart(it) until text.getSpanEnd(it) }
                ?.takeUnless { it.isEmpty() }
        }
    }
    val style = MaterialTheme.typography.bodyLarge
    val textPadding = Modifier.fillMaxWidth().padding(horizontal = ContentPadding).padding(bottom = ItemSpacing)
    if (unlockRange == null || onUnlock == null) {
        Text(body, modifier = textPadding, style = style)
        return
    }

    var bounds by remember(body, unlockRange) { mutableStateOf(emptyList<Rect>()) }
    Box(Modifier.fillMaxWidth()) {
        val actionLabel = stringResource(R.string.accessibility_disclaimer_unlock)
        Text(
            body,
            modifier = textPadding.semantics {
                customActions = listOf(CustomAccessibilityAction(actionLabel) {
                    onUnlock()
                    true
                })
            },
            style = style,
            onTextLayout = { bounds = it.hitBounds(unlockRange) }
        )
        // Include the space beside and below the text in the padded hit targets.
        Box(Modifier.matchParentSize()) {
            val density = LocalDensity.current
            val textOffset = with(density) { Offset(ContentPadding.toPx(), 0f) }
            val padding = with(density) { 12.dp.toPx() }
            bounds.forEach { rect ->
                val hit = rect.translate(textOffset).inflate(padding)
                Box(
                    Modifier.absoluteOffset { IntOffset(hit.left.roundToInt(), hit.top.roundToInt()) }
                        .size(with(density) { hit.width.toDp() }, with(density) { hit.height.toDp() })
                        .clearAndSetSemantics {}
                        .clickable(interactionSource = null, indication = null, onClick = onUnlock)
                )
            }
        }
    }
}

private fun TextLayoutResult.hitBounds(range: IntRange): List<Rect> {
    val firstLine = getLineForOffset(range.first)
    val lastLine = getLineForOffset(range.last)
    return (firstLine..lastLine).mapNotNull { line ->
        val start = maxOf(range.first, getLineStart(line))
        val end = minOf(range.last + 1, getLineEnd(line, visibleEnd = true))
        if (start < end) getPathForRange(start, end).getBounds() else null
    }
}
