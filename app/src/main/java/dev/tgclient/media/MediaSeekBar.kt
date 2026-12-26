package dev.tgclient.media

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

private val trackHeight = 16.dp
private val thumbHeight = 32.dp
private val thumbWidth = 4.dp
private val thumbGap = 6.dp

/** Where a finger at [x] is on a bar of [width] whose thumb keeps [inset] from both ends. */
internal fun seekFraction(x: Float, width: Float, inset: Float): Float =
    ((x - inset) / (width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)

/**
 * The line of the player bar, videos and audio files. It looks like Material's slider, but only redraws while playing.
 * Voice messages show [VoiceSeekBar] in a chat. Seeks when the finger lifts.
 */
@Composable
internal fun MediaSeekBar(
    description: String,
    position: () -> Float,
    modifier: Modifier = Modifier.fillMaxWidth(),
    height: Dp = thumbHeight,
    enabled: Boolean = true,
    spokenPosition: String? = null,
    inactive: Color = MaterialTheme.colorScheme.secondaryContainer,
    onSeek: (Float) -> Unit
) {
    val active = MaterialTheme.colorScheme.primary
    SeekArea(description, position, modifier.height(height), enabled, spokenPosition, thumbWidth / 2, onSeek) { playedPosition ->
        val path = Path()
        val thumb = thumbWidth.toPx()
        val outer = trackHeight.toPx() / 2
        val inner = 2.dp.toPx()
        val gap = thumb / 2 + thumbGap.toPx()
        val tall = minOf(size.height, thumbHeight.toPx())
        onDrawBehind {
            val x = thumb / 2 + playedPosition() * (size.width - thumb)
            drawPath(path.track(this, 0f, x - gap, outer, inner), active)
            drawPath(path.track(this, x + gap, size.width, inner, outer), inactive)
            val end = Offset(size.width - outer, center.y)
            if (end.x > x + gap + inner) drawCircle(active, 2.dp.toPx(), end)
            drawRoundRect(active, Offset(x - thumb / 2, center.y - tall / 2), Size(thumb, tall), CornerRadius(thumb / 2))
        }
    }
}

/** A voice message's waveform, which is also where it seeks. */
@Composable
internal fun VoiceSeekBar(
    samples: VoiceSamples, description: String, position: () -> Float, spokenPosition: String?, onSeek: (Float) -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val dimmed = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    SeekArea(
        description, position, Modifier.fillMaxWidth().height(30.dp), true, spokenPosition, 0.dp, onSeek
    ) { playedPosition ->
        val stroke = 2.5.dp.toPx()
        val count = (size.width / (stroke + 2.dp.toPx())).toInt().coerceAtLeast(1)
        val step = size.width / count
        val bars = samples.resample(count)
        val heightScale = (size.height - stroke) / 62f
        onDrawBehind {
            val played = playedPosition() * size.width
            for (index in bars.indices) {
                val x = (index + 0.5f) * step
                val height = bars[index] * heightScale
                drawLine(
                    if (x <= played) accent else dimmed,
                    Offset(x, center.y - height), Offset(x, center.y + height), stroke, StrokeCap.Round
                )
            }
        }
    }
}

/** Where a finger or an accessibility service seeks. [draw] gets the position to show: the finger's while it drags. */
@Composable
private fun SeekArea(
    description: String,
    position: () -> Float,
    modifier: Modifier,
    enabled: Boolean,
    spokenPosition: String?,
    edge: Dp,
    onSeek: (Float) -> Unit,
    draw: CacheDrawScope.(() -> Float) -> DrawResult
) {
    val seek by rememberUpdatedState(onSeek)
    val playedPosition by rememberUpdatedState(position)
    val dragPosition = remember { mutableFloatStateOf(Float.NaN) }
    val shownPosition = remember { { dragPosition.floatValue.takeUnless(Float::isNaN) ?: playedPosition() } }
    val accessibilityPosition by remember { derivedStateOf { (playedPosition() * 20).toInt() / 20f } }
    Spacer(
        modifier
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(accessibilityPosition, 0f..1f)
                if (spokenPosition != null) stateDescription = spokenPosition
                if (enabled) setProgress {
                    seek(it.coerceIn(0f, 1f))
                    true
                } else disabled()
            }
            .then(if (!enabled) Modifier else Modifier.pointerInput(Unit) {
                val inset = edge.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    var dragging = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            val fraction = seekFraction(change.position.x, size.width.toFloat(), inset)
                            if (!change.pressed) {
                                if (dragging || (change.position.x in 0f..size.width.toFloat() &&
                                        change.position.y in 0f..size.height.toFloat())) {
                                    change.consume()
                                    seek(fraction)
                                }
                                break
                            }
                            val delta = change.position - down.position
                            if (!dragging && abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) break
                            if (dragging || abs(delta.x) > viewConfiguration.touchSlop) {
                                dragging = true
                                change.consume()
                                dragPosition.floatValue = fraction
                            }
                        }
                    } finally {
                        dragPosition.floatValue = Float.NaN
                    }
                }
            })
            .drawWithCache { draw(shownPosition) }
    )
}

private fun Path.track(scope: DrawScope, left: Float, right: Float, leftCorner: Float, rightCorner: Float): Path {
    reset()
    if (right <= left) return this
    val half = with(scope) { trackHeight.toPx() } / 2
    val start = CornerRadius(minOf(leftCorner, right - left))
    val end = CornerRadius(minOf(rightCorner, right - left))
    addRoundRect(RoundRect(left, scope.center.y - half, right, scope.center.y + half, start, end, end, start))
    return this
}
