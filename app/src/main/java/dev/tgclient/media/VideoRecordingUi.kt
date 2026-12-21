package dev.tgclient.media

import dev.tgclient.settings.LocalReduceMotion
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun VideoRecordingPreview(recorder: VideoNoteRecorder, modifier: Modifier = Modifier) {
    val state = recorder.state
    val visible = state != null && !state.cancelled
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    BackHandler(enabled = visible, onBack = recorder::cancel)
    BoxWithConstraints(
        modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
            // Measure the camera view even when its footer is closed. It can bind on finger-down.
            val content = measurable.measure(constraints.copy(minHeight = 0))
            layout(content.width, if (visible) content.height else 0) { content.placeRelative(0, 0) }
        },
        contentAlignment = Alignment.Center
    ) {
        val diameter = minOf(260.dp, maxWidth * 0.75f, screenHeight * 0.45f)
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
