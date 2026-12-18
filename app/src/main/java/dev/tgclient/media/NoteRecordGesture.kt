package dev.tgclient.media

import dev.tgclient.settings.LocalReduceMotion
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.tgclient.R
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class RecordTarget(val offsetDp: Offset) {
    Lock(Offset(0f, -86f)),
    Cancel(Offset(-108f, 0f))
}

private const val recordTargetSize = 72
private const val recordCancelAnimationMillis = 180
private const val recordUiMillis = 120L
private const val recordTapMillis = 150L

internal fun recordRevealMillis(dragged: Boolean) = if (dragged) recordUiMillis else recordTapMillis

internal fun isRecordModeTap(elapsedMillis: Long, dragged: Boolean) =
    !dragged && elapsedMillis < recordTapMillis

internal class NoteRecordGesture {
    var tracking by mutableStateOf(false)
        private set
    var visible by mutableStateOf(false)
        private set
    var center by mutableStateOf(Offset.Zero)
        private set
    var finger by mutableStateOf(Offset.Zero)
        private set
    var video by mutableStateOf(false)
        private set
    private var density = 1f

    var target by mutableStateOf<RecordTarget?>(null)
        private set

    fun begin(center: Offset, finger: Offset, video: Boolean, density: Float) {
        if (!center.isSpecified || !finger.isSpecified) return
        this.density = density
        this.center = center
        this.video = video
        target = null
        tracking = true
        move(finger)
    }

    fun reveal() {
        visible = tracking
    }

    fun move(finger: Offset) {
        if (!tracking || !finger.isSpecified) return
        this.finger = finger
        val current = target
        if (current != null && forwardDistance(current) >= threshold(current)) return
        target = RecordTarget.entries.firstOrNull { directionProgress(it) >= 1f }
    }

    fun end() {
        visible = false
        tracking = false
        target = null
    }

    fun progress(target: RecordTarget): Float = directionProgress(target).coerceIn(0f, 0.9f)

    private fun directionProgress(target: RecordTarget): Float {
        val cross = if (target == RecordTarget.Lock) finger.x - center.x else finger.y - center.y
        val forward = forwardDistance(target)
        return if (forward > abs(cross)) forward / threshold(target) else 0f
    }

    private fun forwardDistance(target: RecordTarget): Float =
        if (target == RecordTarget.Lock) center.y - finger.y else center.x - finger.x

    private fun threshold(target: RecordTarget): Float =
        (target.offsetDp.getDistance() - recordTargetSize / 2f) * density
}

@Composable
internal fun NoteRecordGestureOverlay(gesture: NoteRecordGesture) {
    val density = LocalDensity.current
    var screenOrigin by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { screenOrigin = it.localToScreen(Offset.Zero) }) {
        if (gesture.visible) {
            for (target in RecordTarget.entries) {
                val half = with(density) { (recordTargetSize / 2).dp.toPx() }
                val displacement = with(density) { target.offsetDp * 1.dp.toPx() }
                RecordTargetZone(
                    target, gesture,
                    Modifier.offset { (gesture.center + displacement - screenOrigin).topLeft(half) }
                )
            }
            val scale = remember { Animatable(1f) }
            val reduced = LocalReduceMotion.current
            LaunchedEffect(scale, reduced) {
                if (reduced) scale.snapTo(1.5f)
                else scale.animateTo(1.5f, spring(dampingRatio = 0.8f, stiffness = 900f))
            }
            val half = with(density) { 20.dp.toPx() }
            Box(
                Modifier.offset { (gesture.finger - screenOrigin).topLeft(half) }
                    .size(40.dp).graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                    }.background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(if (gesture.video) R.drawable.ic_video_note else R.drawable.ic_mic),
                    null, tint = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
    }
}

private fun Offset.topLeft(half: Float): IntOffset =
    if (isSpecified) IntOffset((x - half).roundToInt(), (y - half).roundToInt()) else IntOffset.Zero

@Composable
private fun RecordTargetZone(target: RecordTarget, gesture: NoteRecordGesture, modifier: Modifier) {
    val lock = target == RecordTarget.Lock
    val armed by remember(target, gesture) { derivedStateOf { gesture.target == target } }
    val shape = RoundedCornerShape(15.dp)
    val colors = MaterialTheme.colorScheme
    val fill = if (lock) colors.primary else colors.error
    val foreground = if (!armed) colors.onSurface else if (lock) colors.onPrimary else colors.onError
    Column(
        modifier.zIndex(if (armed) 1f else 0f).size(recordTargetSize.dp).clip(shape).background(colors.surfaceContainerHigh)
            .drawBehind {
                drawRect(fill.copy(alpha = if (armed) 1f else gesture.progress(target) * 0.55f))
            }.border(1.dp, if (armed) fill else colors.outline, shape),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            painterResource(if (lock) R.drawable.ic_down else R.drawable.ic_back),
            null, Modifier.size(14.dp).rotate(if (lock) 180f else 0f), tint = foreground
        )
        Icon(
            painterResource(if (lock) R.drawable.ic_record_lock else R.drawable.ic_archive_trash),
            null, Modifier.size(21.dp), tint = foreground
        )
        Text(
            stringResource(if (lock) R.string.record_target_lock else R.string.record_target_cancel),
            style = MaterialTheme.typography.labelSmall, color = foreground
        )
    }
}

@Composable
internal fun RecordingChipExit(
    cancelled: RecordingState?,
    modifier: Modifier = Modifier,
    animation: State<Float> = rememberRecordingChipExit(cancelled),
    content: @Composable (RecordingState) -> Unit
) {
    val visible by remember(animation) { derivedStateOf { animation.value < 1f } }
    if (cancelled != null && visible) {
        Box(modifier.graphicsLayer {
            translationX = -size.width * animation.value
            alpha = 1f - animation.value
        }) { content(cancelled) }
    }
}

@Composable
internal fun rememberRecordingChipExit(cancelled: RecordingState?): State<Float> {
    val animation = remember(cancelled) { Animatable(if (cancelled == null) 1f else 0f) }
    val reduced = LocalReduceMotion.current
    LaunchedEffect(cancelled, reduced) {
        if (cancelled != null) animation.animateTo(1f, if (reduced) snap() else tween(recordCancelAnimationMillis))
    }
    return animation.asState()
}
