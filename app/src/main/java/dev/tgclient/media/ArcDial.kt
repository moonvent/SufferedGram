package dev.tgclient.media

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A scale for [ArcDial]: values from [min] to [max] in [step]s, a longer tick every [majorEvery] steps.
 * [degreesPerStep] sets how far apart the ticks are on the arc, [dragPerStep] how far the finger moves per step,
 * [label] names a major tick.
 */
@Immutable
internal class DialScale(
    val min: Float,
    val max: Float,
    val step: Float,
    val majorEvery: Int,
    val degreesPerStep: Float,
    val dragPerStep: Dp = 9.dp,
    val label: (Float) -> String
) {
    val steps = ((max - min) / step).roundToInt()

    fun index(value: Float) = ((value - min) / step).roundToInt().coerceIn(0, steps)
    fun value(index: Int) = min + index.coerceIn(0, steps) * step
}

private val dialWidth = 156.dp
private val dialHeight = 300.dp
private val dialGap = 14.dp

/** Kept free at the window's top and bottom when the finger's room is measured. */
private val edgeMargin = 24.dp

/** A step never gets shorter than this, even when the window's edge is close. */
private val minDragPerStep = 7.dp

private enum class Press { Tap, Moved, Held }

/** How far past the halfway point between two steps the finger must go, in steps, before the value changes. */
private const val HYSTERESIS = 0.25f

/**
 * How far, in px, the finger moves per step when [steps] steps must fit into [room]: [wanted] if they do, else
 * less, down to [least].
 */
internal fun dragPerStep(wanted: Float, least: Float, room: Float, steps: Int): Float =
    if (steps <= 0) wanted else (room / steps).coerceIn(minOf(least, wanted), wanted)

/**
 * Tap runs [onTap]; holding opens a dial (iPhone camera zoom style): the finger then drags the arc, down for
 * more and up for less, [onChange] gets the value under the mark and [onRelease] the final one. [anchor] is the button's
 * bounds in the window, [windowHeight] the window's height: near an edge the steps get shorter, so that the end of
 * the scale stays within reach.
 */
internal fun Modifier.holdForDial(
    scale: DialScale,
    windowHeight: Int,
    anchor: () -> IntRect,
    current: () -> Float,
    onTap: () -> Unit,
    onOpen: (Float) -> Unit,
    onChange: (Float) -> Unit,
    onRelease: (Float) -> Unit
): Modifier = pointerInput(scale, windowHeight) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val press = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            var result: Press? = null
            while (result == null) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                result = when {
                    change == null -> Press.Moved
                    !change.pressed -> {
                        change.consume()
                        Press.Tap
                    }
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop -> Press.Moved
                    else -> null
                }
            }
            result
        } ?: Press.Held
        when (press) {
            Press.Tap -> onTap()
            Press.Moved -> Unit
            Press.Held -> {
                val start = scale.index(current())
                var index = start
                val wanted = scale.dragPerStep.toPx()
                val least = minDragPerStep.toPx()
                val fingerY = anchor().top + down.position.y
                val stepUp = dragPerStep(wanted, least, fingerY - edgeMargin.toPx(), start)
                val stepDown = dragPerStep(wanted, least, windowHeight - edgeMargin.toPx() - fingerY, scale.steps - start)
                // The finger's own travel, summed from per-event deltas: the button may resize and move under it
                // when its label changes ("1x" to "1.25x"), and positions relative to the button would then
                // jump although the finger stays still.
                var travel = 0f
                onOpen(scale.value(index))
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        // Compose reports zero movement after the change is consumed.
                        val delta = change.positionChange().y
                        change.consume()
                        if (!change.pressed) break
                        travel += delta
                        // The arc follows the finger: dragging down brings the bigger values above under the mark.
                        val position = start + travel / (if (travel < 0) stepUp else stepDown)
                        // Hysteresis: a step changes only once the finger is well past the halfway point, so a finger
                        // resting near a boundary does not flicker between two values.
                        if (abs(position - index) < 0.5f + HYSTERESIS) continue
                        val next = position.roundToInt().coerceIn(0, scale.steps)
                        if (next != index) {
                            index = next
                            onChange(scale.value(index))
                        }
                    }
                } finally {
                    onRelease(scale.value(index))
                }
            }
        }
    }
}

/**
 * The dial itself, a half disc beside the composable it is placed in, whose bounds in the window are [anchor], on
 * the side with more room: the finger moves up and down over the button and never covers it. Bigger values are higher.
 */
@Composable
internal fun ArcDial(anchor: IntRect, scale: DialScale, value: Float, title: String) {
    // Where the button was when the dial opened: the button resizes with its label, the dial stays put.
    @Suppress("NAME_SHADOWING") val anchor = remember { anchor }
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val index = scale.index(value)
    val lastIndex = remember { intArrayOf(index) }
    if (lastIndex[0] != index) {
        lastIndex[0] = index
        haptics.performHapticFeedback(
            if (index % scale.majorEvery == 0) HapticFeedbackType.SegmentTick else HapticFeedbackType.SegmentFrequentTick
        )
    }
    val gap = with(density) { dialGap.roundToPx() }
    val onLeft = anchor.center.x * 2 >= LocalWindowInfo.current.containerSize.width
    val position = remember(onLeft, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize
            ): IntOffset {
                val x = if (onLeft) anchor.left - gap - popupContentSize.width else anchor.right + gap
                val y = anchor.center.y - popupContentSize.height / 2
                return IntOffset(
                    x.coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width)),
                    y.coerceIn(0, maxOf(0, windowSize.height - popupContentSize.height))
                )
            }
        }
    }
    val accent = MaterialTheme.colorScheme.primaryContainer
    val measurer = rememberTextMeasurer()
    val current by rememberUpdatedState(value)
    Popup(popupPositionProvider = position, properties = PopupProperties(focusable = false, clippingEnabled = false)) {
        Canvas(Modifier.size(dialWidth, dialHeight)) {
            val radius = minOf(size.width, size.height / 2) - 2.dp.toPx()
            // The flat side faces the button, the arc bulges away from it.
            val center = Offset(if (onLeft) size.width else 0f, size.height / 2)
            val out = if (onLeft) -1f else 1f
            fun point(degrees: Float, distance: Float): Offset {
                val angle = Math.toRadians(degrees.toDouble())
                return Offset(center.x + out * distance * cos(angle).toFloat(), center.y - distance * sin(angle).toFloat())
            }
            drawArc(
                Color.Black.copy(alpha = 0.72f), if (onLeft) 90f else 270f, 180f, true,
                Offset(center.x - radius, center.y - radius), Size(radius * 2, radius * 2)
            )
            val currentIndex = scale.index(current)
            for (i in 0..scale.steps) {
                val degrees = (i - currentIndex) * scale.degreesPerStep
                if (abs(degrees) > 84f) continue
                val fade = 1f - abs(degrees) / 96f
                val major = i % scale.majorEvery == 0 || i == scale.steps
                val inner = radius - (if (major) 18.dp else 10.dp).toPx()
                drawLine(
                    Color.White.copy(alpha = (if (major) 0.95f else 0.55f) * fade),
                    point(degrees, inner), point(degrees, radius - 4.dp.toPx()),
                    strokeWidth = (if (major) 2.dp else 1.dp).toPx(), cap = StrokeCap.Round
                )
                // The value under the mark is already written large.
                if (major && i != currentIndex) {
                    val text = measurer.measure(scale.label(scale.value(i)), TextStyle(color = Color.White.copy(alpha = fade), fontSize = 12.sp))
                    val at = point(degrees, radius - 36.dp.toPx())
                    drawText(text, topLeft = Offset(at.x - text.size.width / 2, at.y - text.size.height / 2))
                }
            }
            // The fixed mark at the middle of the arc, and the value beside it.
            val tip = point(0f, radius - 2.dp.toPx())
            val mark = Path().apply {
                moveTo(tip.x - out * 10.dp.toPx(), tip.y)
                lineTo(tip.x, tip.y - 6.dp.toPx())
                lineTo(tip.x, tip.y + 6.dp.toPx())
                close()
            }
            drawPath(mark, accent)
            val room = Constraints(maxWidth = 88.dp.roundToPx())
            val big = measurer.measure(
                scale.label(current), TextStyle(color = accent, fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1, softWrap = false
            )
            val name = measurer.measure(
                title, TextStyle(color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, textAlign = TextAlign.Center),
                overflow = TextOverflow.Ellipsis, maxLines = 2, constraints = room
            )
            val textX = center.x + out * 54.dp.toPx()
            val textY = center.y - big.size.height / 2
            drawText(big, topLeft = Offset(textX - big.size.width / 2, textY))
            drawText(name, topLeft = Offset(textX - name.size.width / 2, textY + big.size.height))
        }
    }
}
