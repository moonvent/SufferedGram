package dev.tgclient.media

import android.Manifest
import android.content.Context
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
import androidx.compose.material3.FilledIconButton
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.tgclient.R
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
        var seconds by remember(state.startedAt) { mutableIntStateOf(0) }
        LaunchedEffect(state.startedAt) {
            val started = state.startedAt ?: return@LaunchedEffect
            while (true) {
                val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0)
                seconds = (elapsed / 1000).toInt()
                delay(1000 - elapsed % 1000)
            }
        }
        Text(mediaTime(seconds), style = MaterialTheme.typography.bodyMedium)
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
internal fun VoiceRecordButton(recorder: VoiceRecorder, enabled: Boolean, barWidthPx: Int) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val permission = Manifest.permission.RECORD_AUDIO
    val preferences = remember(context) { context.getSharedPreferences("voice_recording", Context.MODE_PRIVATE) }
    var permissionDialog by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val haptics = LocalHapticFeedback.current
    val recording = recorder.state
    val description = stringResource(R.string.voice_record)
    val canStart by rememberUpdatedState(enabled)
    val width by rememberUpdatedState(barWidthPx)
    val coordinates = remember { mutableStateOf<LayoutCoordinates?>(null) }
    val start by rememberUpdatedState<(Boolean) -> Boolean> { locked ->
        if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            recorder.start(locked).also { if (it) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        } else {
            permissionDialog = true
            false
        }
    }

    Box(
        Modifier.padding(bottom = 4.dp).size(48.dp)
            .onGloballyPositioned { coordinates.value = it }
            .pointerInput(recorder) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!canStart || recorder.state != null) return@awaitEachGesture
                    down.consume()
                    if (!start(false)) return@awaitEachGesture
                    val origin = coordinates.value?.localToScreen(down.position) ?: Offset.Unspecified
                    var released = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            val point = coordinates.value?.localToScreen(change.position) ?: Offset.Unspecified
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
            .then(if (recording == null && enabled) Modifier.semantics {
                role = Role.Button
                contentDescription = description
                onClick { start(true); true }
            } else Modifier),
        contentAlignment = Alignment.Center
    ) {
        when {
            recording?.finishing == true -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            recording?.locked == true -> FilledIconButton(onClick = recorder::sendLocked) {
                Icon(painterResource(R.drawable.ic_send), stringResource(R.string.voice_record_send))
            }
            else -> {
                val colors = MaterialTheme.colorScheme
                Box(
                    Modifier.size(40.dp).background(
                        if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.12f), CircleShape
                    ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painterResource(R.drawable.ic_mic), null,
                        tint = if (enabled) colors.onPrimary else colors.onSurface.copy(alpha = 0.38f)
                    )
                }
            }
        }
    }

    if (permissionDialog) {
        val openSettings = activity != null && preferences.getBoolean("asked_for_microphone", false) &&
            !activity.shouldShowRequestPermissionRationale(permission)
        AlertDialog(
            onDismissRequest = { permissionDialog = false },
            title = { Text(stringResource(R.string.voice_permission_title)) },
            text = { Text(stringResource(R.string.voice_permission_rationale)) },
            confirmButton = {
                TextButton(onClick = {
                    permissionDialog = false
                    if (openSettings) {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        )
                    } else {
                        preferences.edit().putBoolean("asked_for_microphone", true).apply()
                        permissionLauncher.launch(permission)
                    }
                }) {
                    Text(stringResource(if (openSettings) R.string.voice_permission_settings else R.string.voice_permission_allow))
                }
            },
            dismissButton = {
                TextButton(onClick = { permissionDialog = false }) {
                    Text(stringResource(R.string.voice_permission_cancel))
                }
            }
        )
    }
}
