package dev.tgclient.settings

import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.settings.LocalSpokenFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import android.text.Annotation
import android.text.Spanned
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.profile.ProfileTopBar
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DisclaimerScreen(
    onAccept: () -> Unit,
    onClose: () -> Unit,
    onBack: (() -> Unit)? = null
) {
    val title = stringResource(R.string.disclaimer_title)
    var unlocked by rememberSaveable { mutableStateOf(false) }
    var shakeRequest by remember { mutableIntStateOf(0) }
    val shake = remember { Animatable(0f) }
    val reduceMotion = LocalReduceMotion.current
    LaunchedEffect(shakeRequest, reduceMotion) {
        if (shakeRequest == 0 || reduceMotion) {
            shake.snapTo(0f)
            return@LaunchedEffect
        }
        shake.snapTo(0f)
        shake.animateTo(0f, keyframes {
            durationMillis = 260
            -7f at 45
            7f at 105
            -4f at 165
            3f at 210
        })
    }

    Scaffold(topBar = {
        if (onBack == null) TopAppBar(title = { Text(title, Modifier.semantics { heading() }) })
        else ProfileTopBar(title, onBack)
    }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CompositionLocalProvider(LocalRippleConfiguration provides null) {
                Button(
                    onClick = { if (unlocked) onAccept() else shakeRequest++ },
                    modifier = Modifier.fillMaxWidth().graphicsLayer { translationX = shake.value.dp.toPx() }
                ) {
                    Text(stringResource(R.string.disclaimer_accept), textAlign = TextAlign.Center)
                }
            }
            DisclaimerBody(onUnlock = { unlocked = true })
            TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.disclaimer_close))
            }
        }
    }
}

@Composable
private fun DisclaimerBody(onUnlock: () -> Unit) {
    val resource = LocalResources.current.getText(R.string.disclaimer_body)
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
    if (unlockRange == null) {
        Text(body, style = style)
        return
    }

    var bounds by remember(body, unlockRange) { mutableStateOf(emptyList<Rect>()) }
    Box(Modifier.fillMaxWidth()) {
        val actionLabel = stringResource(R.string.accessibility_disclaimer_unlock)
        val accessible = if (LocalSpokenFeedback.current) Modifier.semantics {
            customActions = listOf(CustomAccessibilityAction(actionLabel) { onUnlock(); true })
        } else Modifier
        Text(body, modifier = accessible, style = style, onTextLayout = { bounds = it.hitBounds(unlockRange) })
        // Keep the text untouched. An invisible click target covers each line of the annotated range.
        Box(Modifier.matchParentSize()) {
            val density = LocalDensity.current
            bounds.forEach { rect ->
                val padding = with(density) { 8.dp.toPx() }
                val hit = rect.inflate(padding)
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
