package dev.tgclient.media

import dev.tgclient.settings.LocalReduceMotion
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.messages.SendOptionsButton
import kotlinx.coroutines.delay

@Composable
internal fun RecordingContent(
    state: RecordingState,
    onCancel: () -> Unit,
    modifier: Modifier,
    onPause: (() -> Unit)? = null,
    pauseEnabled: Boolean = true,
    onFlip: (() -> Unit)? = null,
    microphone: VoiceMicrophone? = null,
    onMicrophone: (VoiceMicrophone) -> Unit = {}
) {
    Row(
        modifier.heightIn(min = 56.dp).fillMaxWidth().padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val pulse = if (state.pausedAt != null || LocalReduceMotion.current) null else rememberInfiniteTransition(label = "recording pulse").animateFloat(
            initialValue = 1f, targetValue = 0.35f,
            animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "recording dot"
        )
        Box(
            Modifier.padding(start = 4.dp, end = 6.dp).size(9.dp).graphicsLayer { alpha = pulse?.value ?: 1f }
                .background(MaterialTheme.colorScheme.error, CircleShape)
        )
        RecordingTimer(state)
        Spacer(Modifier.weight(1f))
        val controlsVisible = state.locked && !state.finishing
        if (controlsVisible) CancelRecordingButton(onCancel)
        if (microphone != null && !state.finishing) RecordingMicrophoneMenu(microphone, controlsVisible, onMicrophone)
        if (controlsVisible) {
            if (onPause != null) {
                val paused = state.pausedAt != null
                IconButton(onClick = onPause, enabled = pauseEnabled) {
                    Icon(
                        painterResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause),
                        stringResource(if (paused) R.string.voice_record_resume else R.string.voice_record_pause)
                    )
                }
            }
            if (onFlip != null) IconButton(onClick = onFlip) {
                Icon(painterResource(R.drawable.ic_flip_camera), stringResource(R.string.video_record_flip))
            }
        }
    }
}

@Composable
private fun CancelRecordingButton(onCancel: () -> Unit) {
    val label = stringResource(R.string.voice_record_cancel)
    if (LocalConfiguration.current.screenWidthDp < 360) {
        IconButton(onClick = onCancel) { Icon(painterResource(R.drawable.ic_close), label) }
    } else {
        TextButton(onClick = onCancel) { Text(label, maxLines = 1) }
    }
}

@Composable
private fun RecordingMicrophoneMenu(selected: VoiceMicrophone, showMenu: Boolean, onSelect: (VoiceMicrophone) -> Unit) {
    val context = LocalContext.current
    val audio = remember(context) { RecordingAudioInputs(context.getSystemService(AudioManager::class.java)) }
    val select by rememberUpdatedState(onSelect)
    val wanted by rememberUpdatedState(selected)
    var inputs by remember(audio) { mutableStateOf(audio.devices()) }
    DisposableEffect(audio) {
        val callback = audio.observe { updated ->
            if (updated.map { it.id } != inputs.map { it.id }) {
                inputs = updated
                select(wanted)
            }
        }
        if (wanted != VoiceMicrophone.Automatic) select(wanted)
        onDispose { audio.remove(callback) }
    }
    val devices = remember(inputs) {
        val values = inputs.toTypedArray()
        VoiceMicrophone.entries.filter { it.find(values) != null }
    }
    if (!showMenu || devices.size < 2) return
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_mic_input), stringResource(R.string.recording_choose_microphone))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (input in listOf(VoiceMicrophone.Automatic) + devices) DropdownMenuItem(
                text = { Text(stringResource(input.label)) },
                trailingIcon = if (input == selected) ({ Icon(painterResource(R.drawable.ic_tick), null) }) else null,
                onClick = { open = false; onSelect(input) }
            )
        }
    }
}

@Composable
internal fun RecordingTimer(state: RecordingState) {
    var seconds by remember(state.startedAt) { mutableIntStateOf(0) }
    LaunchedEffect(state.startedAt, state.pausedAt, state.pausedMillis) {
        while (true) {
            val now = state.pausedAt ?: SystemClock.uptimeMillis()
            val elapsed = (now - state.startedAt - state.pausedMillis).coerceAtLeast(0)
            seconds = (elapsed / 1000).toInt()
            if (state.pausedAt != null) break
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
    gesture: NoteRecordGesture,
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
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val recording = recorder.state
    val description = stringResource(if (video) R.string.video_note else R.string.voice_note)
    val recordAction = stringResource(if (video) R.string.accessibility_record_video else R.string.accessibility_record_voice)
    val switchDescription = stringResource(if (video) R.string.switch_to_voice else R.string.switch_to_video)
    val ready = enabled && preferences != null
    val canStart by rememberUpdatedState(ready)
    val toggle by rememberUpdatedState(onToggle)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val missingPermissions = {
        permissions.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }
    val requestPermissions by rememberUpdatedState<(List<String>) -> Unit> { missing ->
        if (preferences != null && missing.isNotEmpty()) {
            if (activity != null && missing.any {
                    preferences.wasRequested(it) && !activity.shouldShowRequestPermissionRationale(it)
                }
            ) {
                settingsDialog = true
            } else {
                preferences.markRequested(missing)
                launcher.launch(missing.toTypedArray())
            }
        }
    }

    val startAccessibleRecording = {
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            requestPermissions(missing)
            true
        } else recorder.start(SystemClock.uptimeMillis()).also { started ->
            if (started) {
                recorder.lock()
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    Box(
        Modifier.padding(bottom = 4.dp).size(48.dp)
            .onGloballyPositioned { coordinates = it }
            .pointerInput(recorder) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (!canStart || recorder.state != null) return@awaitEachGesture
                    down.consume()
                    val missing = missingPermissions()
                    val started = missing.isEmpty() && recorder.start(down.uptimeMillis)
                    val origin = coordinates?.localToScreen(down.position) ?: Offset.Unspecified
                    val center = coordinates?.localToScreen(Offset(size.width / 2f, size.height / 2f))
                        ?.takeIf { it.isSpecified } ?: origin
                    if (started) gesture.begin(center, origin, video, 1.dp.toPx())
                    var dragged = false
                    var confirmed = false
                    var released = false
                    try {
                        while (true) {
                            val event = if (confirmed) awaitPointerEvent() else {
                                val remaining = down.uptimeMillis + recordRevealMillis(dragged) - SystemClock.uptimeMillis()
                                if (remaining > 0) withTimeoutOrNull(remaining) { awaitPointerEvent() } else null
                            }
                            if (event == null) {
                                confirmed = true
                                if (started) {
                                    recorder.reveal()
                                    gesture.reveal()
                                    haptics.performHapticFeedback(
                                        if (gesture.target == null) HapticFeedbackType.TextHandleMove
                                        else HapticFeedbackType.GestureThresholdActivate
                                    )
                                } else requestPermissions(missing)
                                continue
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                            val point = coordinates?.localToScreen(change.position) ?: Offset.Unspecified
                            val finger = if (point.isSpecified) point else origin + (change.position - down.position)
                            val movement = if (finger.isSpecified && origin.isSpecified) finger - origin
                                else change.position - down.position
                            dragged = dragged || movement.getDistance() > viewConfiguration.touchSlop
                            val previous = gesture.target
                            if (started) gesture.move(finger)
                            if (gesture.visible && gesture.target != null && gesture.target != previous) {
                                haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            }
                            change.consume()
                            if (!change.pressed) {
                                released = true
                                if (isRecordModeTap(change.uptimeMillis - down.uptimeMillis, dragged)) {
                                    if (started) recorder.discard()
                                    toggle()
                                } else if (started) {
                                    when (gesture.target) {
                                        RecordTarget.Lock -> recorder.lock()
                                        RecordTarget.Cancel -> recorder.cancel()
                                        null -> recorder.release()
                                    }
                                } else if (!confirmed) {
                                    requestPermissions(missing)
                                }
                                break
                            }
                        }
                    } finally {
                        if (started) {
                            // A call or another screen has already locked and paused the recording: keep it for review.
                            if (!released && recorder.state?.locked != true) {
                                if (confirmed) recorder.cancel() else recorder.discard()
                            }
                            gesture.end()
                        }
                    }
                }
            }
            .then(if (recording == null && ready) Modifier.semantics {
                role = Role.Button
                contentDescription = description
                onClick(label = recordAction) { startAccessibleRecording() }
                customActions = listOf(
                    CustomAccessibilityAction(recordAction) { startAccessibleRecording() },
                    CustomAccessibilityAction(switchDescription) { toggle(); true }
                )
            } else Modifier),
        contentAlignment = Alignment.Center
    ) {
        when {
            recording?.finishing == true -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            recording?.locked == true -> SendOptionsButton(
                enabled = true, whenOnline = whenOnline, onSend = recorder::sendLocked
            )
            !gesture.visible -> {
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
