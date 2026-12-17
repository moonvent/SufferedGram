package dev.tgclient.media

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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.messages.SendOptionsButton

@Composable
internal fun VideoRecordingOverlay(recorder: VideoNoteRecorder, whenOnline: Boolean) {
    val previewRequest = recorder.previewRequest ?: return
    val state = recorder.state
    val visible = state != null
    BackHandler(enabled = visible, onBack = recorder::cancel)
    val scrim = if (visible) {
        Modifier.background(Color.Black.copy(alpha = 0.72f)).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
        }
    } else Modifier
    BoxWithConstraints(
        // Keep rendering behind the chat scaffold while the hold is pending and during the linger.
        Modifier.fillMaxSize().zIndex(if (visible) 0f else -1f).then(scrim)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center
    ) {
        val diameter = minOf(maxWidth * 0.75f, (maxHeight - 124.dp).coerceAtLeast(1.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(diameter).onGloballyPositioned { recorder.previewPosition = it }.clip(CircleShape),
                contentAlignment = Alignment.Center
            ) {
                key(previewRequest) {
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
                }
                if (visible) VideoPreviewPlaceholder(recorder)
                if (state?.finishing == true) {
                    CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 2.dp)
                }
            }
            Box(Modifier.heightIn(min = 96.dp), contentAlignment = Alignment.TopCenter) {
                if (state != null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Surface(shape = CircleShape) {
                            Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) { RecordingTimer(state.startedAt) }
                        }
                        if (state.locked && !state.finishing) {
                            Surface(shape = CircleShape) {
                                Row(
                                    Modifier.padding(horizontal = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(onClick = recorder::cancel) { Text(stringResource(R.string.voice_record_cancel)) }
                                    if (recorder.canFlip) {
                                        TextButton(onClick = recorder::flip) { Text(stringResource(R.string.video_record_flip)) }
                                    }
                                    SendOptionsButton(enabled = true, whenOnline = whenOnline, onSend = recorder::sendLocked)
                                }
                            }
                        } else if (!state.finishing) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.voice_record_slide), color = Color.White, style = MaterialTheme.typography.labelLarge)
                                Text(stringResource(R.string.voice_record_lock_hint), color = Color.White, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoPreviewPlaceholder(recorder: VideoNoteRecorder) {
    val streaming = recorder.streaming
    val opacity = animateFloatAsState(
        targetValue = if (streaming) 0f else 1f,
        animationSpec = if (streaming) tween(180) else snap(),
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
            val pulse = rememberInfiniteTransition(label = "video preview pulse").animateFloat(
                initialValue = 0.45f, targetValue = 0.8f,
                animationSpec = infiniteRepeatable(tween(1000), RepeatMode.Reverse),
                label = "video preview gradient"
            )
            val gradient = remember { Brush.linearGradient(listOf(Color(0xFF383B45), Color(0xFF1E2026))) }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = pulse.value }.background(gradient))
        }
    }
}
