package dev.tgclient.calls

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.chatInitials
import dev.tgclient.chats.singleLine
import kotlinx.coroutines.delay

@Composable
internal fun StartCallAction(controller: CallController?, userId: Long, onLaunch: () -> Unit = {}) {
    if (controller == null) return
    val start = rememberMicrophonePermission(userId.toString()) {
        controller.start(userId)
        onLaunch()
    }
    IconButton(onClick = start) {
        Icon(painterResource(R.drawable.ic_call_phone), stringResource(R.string.call_start))
    }
}

@Composable
internal fun rememberMicrophonePermission(requestKey: String, onGranted: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val permission = Manifest.permission.RECORD_AUDIO
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val requested = pending
        pending = null
        if (requested == requestKey) {
            if (allowed) onGranted()
            else Toast.makeText(context, R.string.call_microphone_required, Toast.LENGTH_LONG).show()
        }
    }
    return {
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
            onGranted()
        } else if (pending == null) {
            pending = requestKey
            launcher.launch(permission)
        }
    }
}

@Composable
internal fun CallScreen(entry: AccountCall, onAccept: () -> Unit) {
    val call = entry.call
    val controller = entry.controller
    val context = LocalContext.current
    val fallback = stringResource(R.string.call_unknown_peer)
    val title = singleLine(call.peer?.name.orEmpty()).ifBlank { fallback }
    val avatar = remember(title, call.peer?.photoId, call.userId) {
        ChatAvatar(call.peer?.photoId, chatInitials(context, title), Math.floorMod(call.userId.hashCode(), 8))
    }
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Avatar(avatar, controller.files, 116.dp)
                    Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                    entry.accountName?.let {
                        Text(
                            stringResource(R.string.call_account, it),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                    val status = call.status
                    Text(
                        stringResource(status.label),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (status.phase == CallPhase.Error) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    if (status.phase == CallPhase.Connected || status.phase == CallPhase.Reconnecting) {
                        status.connectedAt?.let { ConnectedTimer(it) }
                    }
                    if (status.emojis.isNotEmpty() && !status.phase.terminal) {
                        Text(status.emojis.joinToString(" "), style = MaterialTheme.typography.headlineSmall)
                    }
                    if (!call.hasAudio && status.phase == CallPhase.Connected) {
                        Text(stringResource(R.string.call_audio_unavailable), textAlign = TextAlign.Center)
                    }
                    if (call.incoming) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            EndCallButton(R.string.call_decline) { controller.decline(call.token) }
                            Button(onClick = onAccept) { Text(stringResource(R.string.call_accept)) }
                        }
                    } else if (call.ongoing && status.phase != CallPhase.Ending) {
                        if (call.hasAudio) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            FilterChip(
                                selected = call.muted, onClick = { controller.toggleMute(call.token) },
                                label = { Text(stringResource(R.string.call_mute)) }
                            )
                            FilterChip(
                                selected = call.speaker, onClick = { controller.toggleSpeaker(call.token) },
                                label = { Text(stringResource(R.string.call_speaker)) }
                            )
                        }
                        EndCallButton(R.string.call_hang_up) { controller.hangUp(call.token) }
                    }
                }
            }
        }
    }
}

@Composable
private fun EndCallButton(@StringRes label: Int, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError
        )
    ) {
        Text(stringResource(label))
    }
}

@Composable
private fun ConnectedTimer(start: Long) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var now by remember(start) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(start, lifecycle) {
        if (!lifecycle.isAtLeast(Lifecycle.State.STARTED)) return@LaunchedEffect
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1_000 - (now - start).coerceAtLeast(0L) % 1_000)
        }
    }
    Text(DateUtils.formatElapsedTime(callDuration(start, now).toLong()))
}
