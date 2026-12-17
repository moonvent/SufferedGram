package dev.tgclient.messages

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatRow
import dev.tgclient.files.FileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class NextChannelPull(
    private val threshold: Float,
    private val scope: CoroutineScope,
    private val canPull: () -> Boolean,
    private val nextChannel: () -> ChatRow?,
    private val tick: () -> Unit,
    private val open: (ChatRow) -> Unit
) : NestedScrollConnection {
    var visible by mutableStateOf(false)
        private set
    var target by mutableStateOf<ChatRow?>(null)
        private set
    private var distance by mutableFloatStateOf(0f)
    // Keep the returning footer visible while a new gesture counts from zero.
    private var returningDistance by mutableFloatStateOf(0f)
    private var touching = false
    private var ticked = false
    private var returnJob: Job? = null
    val progress get() = (if (distance > 0f) distance else returningDistance) / threshold
    val revealOffset: Float
        get() {
            val fraction = maxOf(distance, returningDistance) / threshold
            // Increase resistance toward the threshold, where the feed has moved half the drag distance.
            return threshold * fraction * (0.75f - 0.25f * fraction)
        }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (!touching || distance == 0f || source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
        val consumed = minOf(distance, available.y)
        distance -= consumed
        hideHintIfClosed()
        return Offset(0f, consumed)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (!touching || source != NestedScrollSource.UserInput || available.y >= 0f || !canPull()) return Offset.Zero
        if (distance == 0f) {
            target = nextChannel()
            visible = true
        }
        distance = (distance - available.y).coerceAtMost(threshold)
        if (distance == threshold && target != null && !ticked) {
            ticked = true
            tick()
        }
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity =
        if (visible) Velocity(0f, available.y) else Velocity.Zero

    fun begin() {
        touching = true
    }

    fun release() {
        val channel = target.takeIf { touching && distance == threshold && canPull() }
        cancel()
        if (channel != null) open(channel)
    }

    fun cancel() {
        if (!touching) return
        touching = false
        ticked = false
        if (distance == 0f) return
        returnJob?.cancel()
        returningDistance = maxOf(distance, returningDistance)
        distance = 0f
        returnJob = scope.launch {
            animate(returningDistance, 0f, animationSpec = spring(visibilityThreshold = 0.5f)) { value, _ ->
                returningDistance = value
            }
            hideHintIfClosed()
        }
    }

    private fun hideHintIfClosed() {
        if (distance == 0f && returningDistance == 0f) {
            visible = false
            target = null
        }
    }
}

internal fun Modifier.trackChannelPull(pull: NextChannelPull): Modifier = pointerInput(pull) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.type != PointerType.Touch) return@awaitEachGesture
        pull.begin()
        try {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull() ?: break
                if (!change.pressed) {
                    if (change.changedToUp()) pull.release()
                    break
                }
            }
        } finally {
            pull.cancel()
        }
    }
}

@Composable
internal fun NextChannelHint(pull: NextChannelPull, files: FileRepository, modifier: Modifier) {
    if (!pull.visible) return
    val target = pull.target
    val accent = MaterialTheme.colorScheme.primary
    Surface(modifier, shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, shadowElevation = 2.dp) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            if (target != null) Avatar(target.avatar, files, 32.dp)
            Text(
                if (target == null) stringResource(R.string.no_unread_channels)
                else stringResource(R.string.next_unread_channel, target.title),
                Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (target != null) Canvas(Modifier.size(22.dp)) {
                val stroke = 2.5.dp.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(accent.copy(alpha = 0.18f), -90f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
                drawArc(accent, -90f, pull.progress * 360f, false, Offset(inset, inset), arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
    }
}
