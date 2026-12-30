package dev.tgclient.calls

import android.Manifest
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.os.SystemClock
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    val activity = LocalActivity.current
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
            // The question would wait behind the lock screen.
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            if (activity != null && keyguard.isKeyguardLocked) keyguard.requestDismissKeyguard(activity, null)
            launcher.launch(permission)
        }
    }
}

@Composable
internal fun CallScreen(entry: AccountCall, onAccept: () -> Unit, onMinimize: () -> Unit) {
    val call = entry.call
    val controller = entry.controller
    val context = LocalContext.current
    val title = peerTitle(call)
    val avatar = remember(title, call.peer?.photoId, call.userId) {
        ChatAvatar(call.peer?.photoId, chatInitials(context, title), Math.floorMod(call.userId.hashCode(), 8))
    }
    val view = LocalView.current
    DisposableEffect(view, call.incoming) {
        view.keepScreenOn = call.incoming
        onDispose { view.keepScreenOn = false }
    }
    BackHandler(onBack = onMinimize)
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            IconButton(onClick = onMinimize, Modifier.align(Alignment.TopStart).padding(4.dp)) {
                Icon(painterResource(R.drawable.ic_down), stringResource(R.string.call_minimize))
            }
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

@Composable
private fun peerTitle(call: CurrentCall): String {
    val fallback = stringResource(R.string.call_unknown_peer)
    return singleLine(call.peer?.name.orEmpty()).ifBlank { fallback }
}

/** The minimized call at the top of the app. A tap opens its screen. */
@Composable
internal fun CallBar(entry: AccountCall, onOpen: () -> Unit) {
    val call = entry.call
    val status = call.status
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(onClickLabel = stringResource(R.string.call_open), role = Role.Button, onClick = onOpen)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(painterResource(R.drawable.ic_call_phone), null, Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(peerTitle(call), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val connectedAt = status.connectedAt
                CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodySmall) {
                    if (status.phase == CallPhase.Connected && connectedAt != null) ConnectedTimer(connectedAt)
                    else Text(stringResource(status.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (call.incoming) {
                IconButton(onClick = { entry.controller.decline(call.token) }) { HangUpIcon(R.string.call_decline) }
            } else if (call.ongoing && status.phase != CallPhase.Ending) {
                IconButton(onClick = { entry.controller.hangUp(call.token) }) { HangUpIcon(R.string.call_hang_up) }
            }
        }
    }
}

@Composable
private fun HangUpIcon(@StringRes label: Int) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(36.dp).background(colors.error, CircleShape), contentAlignment = Alignment.Center) {
        // The same handset, lying down.
        Icon(painterResource(R.drawable.ic_call_phone), stringResource(label), Modifier.size(20.dp).rotate(135f), tint = colors.onError)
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
