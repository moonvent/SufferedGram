package dev.tgclient.messages

import dev.tgclient.ui.rememberKeyboardDismissal
import dev.tgclient.settings.LocalReduceMotion
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun ChatSwipeBack(enabled: Boolean, onBack: () -> Unit, content: @Composable () -> Unit) {
    var offset by remember { mutableFloatStateOf(0f) }
    val currentBack by rememberUpdatedState(onBack)
    val canSwipe by rememberUpdatedState(enabled)
    val reduceMotion by rememberUpdatedState(LocalReduceMotion.current)
    val scope = rememberCoroutineScope()
    val hideKeyboard by rememberUpdatedState(rememberKeyboardDismissal())
    val settling = remember { SwipeSettlement() }
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            val flingSpeed = 850.dp.toPx()
            val minimumFlingDistance = 24.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (!canSwipe || settling.closing) return@awaitEachGesture
                settling.job?.cancel()
                val start = offset
                val width = size.width.toFloat().coerceAtLeast(1f)
                val velocity = VelocityTracker()
                velocity.addPosition(down.uptimeMillis, down.position)
                var dragging = false
                var close = false
                var releaseSpeed = 0f
                while (canSwipe) {
                    // Children handle the event first, including code scrolling and media seeking.
                    val event = awaitPointerEvent()
                    if (event.changes.size != 1) break
                    val change = event.changes.single()
                    if (change.id != down.id || change.isConsumed) break
                    val delta = change.position - down.position
                    velocity.addPosition(change.uptimeMillis, change.position)
                    if (!change.pressed) {
                        if (dragging) {
                            val speed = velocity.calculateVelocity()
                            releaseSpeed = speed.x
                            close = shouldFinishChatSwipe(offset, width, speed, minimumFlingDistance, flingSpeed)
                            change.consume()
                        }
                        break
                    }
                    if (!dragging) {
                        if (abs(delta.x) <= viewConfiguration.touchSlop &&
                            abs(delta.y) <= viewConfiguration.touchSlop) continue
                        if (delta.x <= abs(delta.y) * 1.2f) break
                        dragging = true
                        hideKeyboard()
                    }
                    offset = (start + delta.x).coerceIn(0f, width)
                    change.consume()
                }
                if (offset > 0) {
                    settling.closing = close
                    settling.job = scope.launch {
                        animate(
                            initialValue = offset,
                            targetValue = if (close) width else 0f,
                            initialVelocity = releaseSpeed.coerceIn(-width * 5, width * 5),
                            animationSpec = if (reduceMotion) snap() else spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        ) { value, _ -> offset = value.coerceIn(0f, width) }
                        if (close) currentBack()
                    }
                }
            }
        }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (offset > 0f) {
                val remaining = 1f - (offset / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
                drawRect(Color.Black.copy(alpha = 0.30f * remaining))
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { translationX = offset }) { content() }
    }
}

internal fun shouldFinishChatSwipe(
    offset: Float,
    width: Float,
    velocity: Velocity,
    minimumFlingDistance: Float,
    flingSpeed: Float
): Boolean = offset >= width / 3 || offset >= minimumFlingDistance &&
    velocity.x >= flingSpeed && velocity.x > abs(velocity.y)

private class SwipeSettlement {
    var job: Job? = null
    var closing = false
}
