package dev.tgclient.messages

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp

@Composable
internal fun Modifier.swipeToReply(row: MessageRow, reply: ((MessageRow) -> Unit)?): Modifier {
    if (reply == null || row.deleted || row.kind == MessageKind.Service) return this
    val current = rememberUpdatedState(row)
    val distance = remember(row.id) { mutableFloatStateOf(0f) }
    return pointerInput(row.id, reply) {
        val threshold = 56.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var rejected = false
            val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                if (over >= 0f) rejected = true
                if (!rejected) {
                    change.consume()
                    distance.floatValue = -over
                }
            } ?: return@awaitEachGesture
            try {
                val released = horizontalDrag(start.id) { change ->
                    distance.floatValue = (distance.floatValue - change.positionChange().x).coerceIn(0f, threshold * 1.4f)
                    change.consume()
                }
                if (released && distance.floatValue >= threshold) reply(current.value)
            } finally {
                distance.floatValue = 0f
            }
        }
    }.graphicsLayer { translationX = -distance.floatValue }
}
