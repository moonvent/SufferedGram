package dev.tgclient.media

import dev.tgclient.settings.LocalReduceMotion
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.pow

/** Dragging a finger over the whole circle zooms this much. */
private const val DRAG_ZOOM = 4f

/** The next step of the zoom button. Below 1× a phone with several back cameras switches to the wide one by itself. */
internal fun nextZoom(current: Float, widest: Float): Float = when {
    current < 0.95f -> 1f
    current < 1.95f -> 2f
    else -> minOf(widest, 1f)
}

@Composable
internal fun zoomLabel(ratio: Float): String {
    val format = remember { NumberFormat.getInstance().apply { maximumFractionDigits = 1 } }
    return stringResource(R.string.video_note_zoom_ratio, format.format(ratio))
}

/** How far a zoom made with fingers has gone back at [progress]. Equal steps in time change the picture by equal ratios. */
internal fun zoomOnTheWayBack(from: Float, target: Float, progress: Float): Float {
    if (progress >= 1f) return target
    val eased = 1f - (1f - progress.coerceAtLeast(0f)).pow(2)
    return from * (target / from).pow(eased)
}

/**
 * Pinching the circle or dragging one finger up and down zooms, so it also works while the other hand holds the button.
 * The zoom goes back when the fingers lift. The button's zoom stays.
 */
@Composable
private fun VideoZoomControl(recorder: VideoNoteRecorder) {
    val zoom = recorder.zoom ?: return
    val range = recorder.zoomRange?.takeIf { it.upper > it.lower } ?: return
    val label = zoomLabel(zoom)
    val description = stringResource(R.string.video_note_zoom)
    Box(
        Modifier.fillMaxSize().pointerInput(recorder) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var dragged = 0f
                var zooming = false
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            // Otherwise the end of a drag that began on the button would also press it.
                            if (zooming) event.changes.forEach { it.consume() }
                            break
                        }
                        val factor = if (pressed.size > 1) {
                            zooming = true
                            event.calculateZoom()
                        } else {
                            val movement = pressed.single().positionChange().y
                            dragged += movement
                            val started = zooming
                            zooming = zooming || abs(dragged) > viewConfiguration.touchSlop
                            if (started) DRAG_ZOOM.pow(-movement / size.height) else 1f
                        }
                        if (zooming) {
                            if (factor != 1f) recorder.zoomBy(factor)
                            event.changes.forEach { it.consume() }
                        }
                    }
                } finally {
                    if (zooming) recorder.endZoomGesture()
                }
            }
        }.semantics {
            contentDescription = description
            stateDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(zoom, range.lower..range.upper)
            setProgress { recorder.zoomTo(it); true }
        },
        contentAlignment = Alignment.BottomCenter
    ) {
        Box(
            Modifier.padding(bottom = 4.dp).size(48.dp).clip(CircleShape)
                .clickable { recorder.zoomTo(nextZoom(zoom, range.lower)) },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier.size(36.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun VideoRecordingPreview(recorder: VideoNoteRecorder, modifier: Modifier = Modifier) {
    val state = recorder.state
    val visible = state != null && !state.cancelled
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    BoxWithConstraints(
        modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
            // Measure the camera view even when its footer is closed. It can bind on finger-down.
            val content = measurable.measure(constraints.copy(minHeight = 0))
            layout(content.width, if (visible) content.height else 0) { content.placeRelative(0, 0) }
        },
        contentAlignment = Alignment.Center
    ) {
        // The keyboard matters only during a recording: reading it always would recompose with each frame of its animation.
        val keyboard = if (visible) with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() } else 0.dp
        val diameter = minOf(540.dp, maxWidth - 20.dp, (screenHeight - keyboard) * 0.55f)
        Box(
            Modifier.padding(vertical = 4.dp).size(diameter)
                .onGloballyPositioned { recorder.previewPosition = it }.clip(CircleShape),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { context ->
                    PreviewView(context).apply {
                        isEnabled = false
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        recorder.attach(this)
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = recorder::detach
            )
            if (visible) VideoPreviewPlaceholder(recorder)
            if (visible && state?.finishing == false) VideoZoomControl(recorder)
            if (state?.finishing == true && visible) {
                CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun VideoPreviewPlaceholder(recorder: VideoNoteRecorder) {
    val streaming = recorder.streaming
    val reduceMotion = LocalReduceMotion.current
    val opacity = animateFloatAsState(
        targetValue = if (streaming) 0f else 1f,
        animationSpec = if (streaming && !reduceMotion) tween(180) else snap(),
        label = "video preview fade"
    )
    val faded by remember(opacity, streaming) { derivedStateOf { opacity.value == 0f && streaming } }
    if (faded) return
    val frame by recorder.lastFrame.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = opacity.value }.background(Color(0xFF17191E))) {
        val last = frame
        if (last != null) {
            Image(
                remember(last) { last.asImageBitmap() }, contentDescription = null,
                modifier = Modifier.fillMaxSize().blur(14.dp),
                contentScale = ContentScale.Crop
            )
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.38f)))
        } else {
            val pulse = if (reduceMotion) null else rememberInfiniteTransition(label = "video preview pulse").animateFloat(
                initialValue = 0.45f, targetValue = 0.8f,
                animationSpec = infiniteRepeatable(tween(1000), RepeatMode.Reverse),
                label = "video preview gradient"
            )
            val gradient = remember { Brush.linearGradient(listOf(Color(0xFF383B45), Color(0xFF1E2026))) }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = pulse?.value ?: 1f }.background(gradient))
        }
    }
}
