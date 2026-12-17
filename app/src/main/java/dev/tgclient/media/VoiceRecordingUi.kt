package dev.tgclient.media

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.messages.SendOptionsButton
import kotlinx.coroutines.delay

@Composable
internal fun RecordingContent(state: RecordingState, onCancel: () -> Unit, modifier: Modifier) {
    Row(
        modifier.heightIn(min = 56.dp).fillMaxWidth().padding(start = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val pulse = rememberInfiniteTransition(label = "recording pulse").animateFloat(
            initialValue = 1f, targetValue = 0.35f,
            animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "recording dot"
        )
        Box(
            Modifier.size(9.dp).graphicsLayer { alpha = pulse.value }
                .background(MaterialTheme.colorScheme.error, CircleShape)
        )
        RecordingTimer(state.startedAt)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (state.locked && !state.finishing) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.voice_record_cancel)) }
            } else if (!state.finishing) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(R.string.voice_record_slide), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        stringResource(R.string.voice_record_lock_hint), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
internal fun RecordingTimer(startedAt: Long?) {
    var seconds by remember(startedAt) { mutableIntStateOf(0) }
    LaunchedEffect(startedAt) {
        val started = startedAt ?: return@LaunchedEffect
        while (true) {
            val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0)
            seconds = (elapsed / 1000).toInt()
            delay(1000 - elapsed % 1000)
        }
    }
    Text(mediaTime(seconds), style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun NoteRecordButton(
    recorder: NoteRecorder,
    video: Boolean,
    enabled: Boolean,
    barWidthPx: Int,
    preferences: NoteRecordingPreferences?,
    whenOnline: Boolean,
    onToggle: () -> Unit
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val permissions = remember(video) {
        if (video) arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        else arrayOf(Manifest.permission.RECORD_AUDIO)
    }
    var settingsDialog by remember(video) { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    val haptics = LocalHapticFeedback.current
    val recording = recorder.state
    val description = stringResource(if (video) R.string.video_note else R.string.voice_note)
    val holdDescription = stringResource(if (video) R.string.video_record else R.string.voice_record)
    val switchDescription = stringResource(if (video) R.string.switch_to_voice else R.string.switch_to_video)
    val ready = enabled && preferences != null
    val canStart by rememberUpdatedState(ready)
    val width by rememberUpdatedState(barWidthPx)
    val toggle by rememberUpdatedState(onToggle)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val start by rememberUpdatedState<(Boolean) -> Boolean> { locked ->
        if (preferences == null) return@rememberUpdatedState false
        val missing = permissions.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            recorder.start(locked).also { if (it) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        } else {
            if (activity != null && missing.any {
                    preferences.wasRequested(it) && !activity.shouldShowRequestPermissionRationale(it)
                }
            ) {
                settingsDialog = true
            } else {
                preferences.markRequested(missing)
                launcher.launch(missing.toTypedArray())
            }
            false
        }
    }

    Box(
        Modifier.padding(bottom = 4.dp).size(48.dp)
            .onGloballyPositioned { coordinates = it }
            .pointerInput(recorder) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!canStart || recorder.state != null) return@awaitEachGesture
                    down.consume()
                    val origin = coordinates?.localToScreen(down.position) ?: Offset.Unspecified
                    val videoRecorder = recorder as? VideoNoteRecorder
                    if (videoRecorder != null && permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
                        videoRecorder.press(down.uptimeMillis)
                    }
                    try {
                        val tapped = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            waitForUpOrCancellation()?.let {
                                it.consume()
                                true
                            } ?: false
                        }
                        if (tapped != null) {
                            if (tapped) toggle()
                            return@awaitEachGesture
                        }
                        if (!canStart || !start(false)) return@awaitEachGesture
                    } finally {
                        videoRecorder?.endPress()
                    }
                    var released = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            val point = coordinates?.localToScreen(change.position) ?: Offset.Unspecified
                            val delta = if (origin != Offset.Unspecified && point != Offset.Unspecified) {
                                point - origin
                            } else change.position - down.position
                            change.consume()
                            if (delta.x < -width.coerceAtLeast(size.width * 3) / 3f) {
                                haptics.performHapticFeedback(HapticFeedbackType.Reject)
                                recorder.cancel()
                                break
                            }
                            if (delta.y < -64.dp.toPx()) {
                                haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                recorder.lock()
                                released = true
                                break
                            }
                            if (!change.pressed) {
                                released = true
                                recorder.release()
                                break
                            }
                        }
                    } finally {
                        if (!released) recorder.cancel()
                    }
                }
            }
            .then(if (recording == null && ready) Modifier.semantics {
                role = Role.Button
                contentDescription = description
                onClick(label = switchDescription) { toggle(); true }
                onLongClick(label = holdDescription) { start(true) }
            } else Modifier),
        contentAlignment = Alignment.Center
    ) {
        when {
            recording?.finishing == true -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            recording?.locked == true && !video -> SendOptionsButton(
                enabled = true, whenOnline = whenOnline, onSend = recorder::sendLocked
            )
            else -> {
                val colors = MaterialTheme.colorScheme
                Box(
                    Modifier.size(40.dp).background(
                        if (ready) colors.primary else colors.onSurface.copy(alpha = 0.12f), CircleShape
                    ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painterResource(if (video) R.drawable.ic_video_note else R.drawable.ic_mic), null,
                        tint = if (ready) colors.onPrimary else colors.onSurface.copy(alpha = 0.38f)
                    )
                }
            }
        }
    }

    if (settingsDialog) {
        AlertDialog(
            onDismissRequest = { settingsDialog = false },
            title = { Text(stringResource(if (video) R.string.video_permission_title else R.string.voice_permission_title)) },
            text = { Text(stringResource(if (video) R.string.video_permission_rationale else R.string.voice_permission_rationale)) },
            confirmButton = {
                TextButton(onClick = {
                    settingsDialog = false
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    )
                }) { Text(stringResource(R.string.voice_permission_settings)) }
            },
            dismissButton = {
                TextButton(onClick = { settingsDialog = false }) {
                    Text(stringResource(R.string.voice_permission_cancel))
                }
            }
        )
    }
}
