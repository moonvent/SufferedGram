package dev.tgclient.media

import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.tgclient.R
import dev.tgclient.messages.SendOptionsButton

@Composable
internal fun VideoRecordingOverlay(recorder: VideoNoteRecorder, whenOnline: Boolean, modifier: Modifier = Modifier) {
    val state = recorder.state ?: return
    val owner = LocalLifecycleOwner.current
    BackHandler(onBack = recorder::cancel)
    BoxWithConstraints(
        modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center
    ) {
        val diameter = minOf(maxWidth * 0.75f, (maxHeight - 124.dp).coerceAtLeast(1.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(diameter)
                    .clip(CircleShape).background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    factory = { context ->
                        PreviewView(context).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                            recorder.attach(this, owner)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                if (state.startedAt == null || state.finishing) {
                    CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 2.dp)
                }
            }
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
