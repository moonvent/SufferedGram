package dev.tgclient.messages

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import dev.tgclient.R
import dev.tgclient.media.boostSpeed
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.PlaybackSeekButton
import dev.tgclient.media.SpeedButton
import dev.tgclient.media.rewindWhileHeld
import dev.tgclient.media.seekPositionBy
import dev.tgclient.media.tapOrHold
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class ViewerTimestampSeek(val pageId: Long, val positionMs: Long)

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun ViewerVideo(
    uri: Uri,
    stream: DataSource.Factory?,
    loop: Boolean,
    silent: Boolean,
    showControls: Boolean,
    playback: MediaPlaybackController,
    layer: Modifier,
    startPositionMs: Long,
    timestampSeek: ViewerTimestampSeek?,
    onReply: (suspend (Long?, String) -> Boolean)?,
    onError: (PlaybackException) -> Unit
) {
    val context = LocalContext.current
    val error by rememberUpdatedState(onError)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val controls by playback.controls.collectAsStateWithLifecycle()
    val player = remember(uri, stream, loop, silent) {
        ExoPlayer.Builder(context.applicationContext)
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMsForStreaming(4000, 12_000, 600, 1500)
                .build())
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                !silent && playback.pausesMusicForMedia
            )
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
                volume = if (silent) 0f else 1f
                repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            }
    }
    var boosted by remember(player) { mutableStateOf(false) }
    var boostRestorePause by remember(player) { mutableStateOf(false) }
    var rewind by remember(player) { mutableStateOf<Job?>(null) }
    var rewindRestorePlayback by remember(player) { mutableStateOf(false) }
    val holdForward: (Boolean) -> Unit = { held ->
        if (held && !boosted && rewind == null) {
            boosted = true
            boostRestorePause = !player.playWhenReady
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
            player.play()
        } else if (!held && boosted) {
            boosted = false
            if (boostRestorePause) player.pause()
        }
    }
    val holdBack: (Boolean) -> Unit = { held ->
        if (held && rewind == null && !boosted) {
            rewindRestorePlayback = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            player.pause()
            rewind = scope.launch { player.rewindWhileHeld() }
        } else if (!held && rewind != null) {
            rewind?.cancel()
            rewind = null
            if (rewindRestorePlayback && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) player.play()
        }
    }
    val latestHoldForward by rememberUpdatedState(holdForward)
    val latestHoldBack by rememberUpdatedState(holdBack)
    val speed = if (boosted) boostSpeed(controls.speed) else controls.speed
    var rendered by remember(player) { mutableStateOf(false) }
    var playing by remember(player) { mutableStateOf(true) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { rendered = true }
            override fun onEvents(player: Player, events: Player.Events) {
                duration = player.duration.coerceAtLeast(0L)
                playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            }
            override fun onPlayerError(failure: PlaybackException) { error(failure) }
        }
        playback.stop()
        player.addListener(listener)
        val item = MediaItem.fromUri(uri)
        if (stream == null) player.setMediaItem(item)
        else player.setMediaSource(ProgressiveMediaSource.Factory(stream).createMediaSource(item))
        if (startPositionMs > 0) player.seekTo(startPositionMs)
        player.playWhenReady = true
        player.prepare()
        onDispose {
            rewind?.cancel()
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player, speed) { player.setPlaybackSpeed(speed) }
    LaunchedEffect(player, timestampSeek) {
        if (timestampSeek != null) {
            player.seekTo(timestampSeek.positionMs)
            player.play()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        rewindRestorePlayback = false
        holdBack(false)
        holdForward(false)
        player.pause()
    }
    val videoGestures = if (showControls && rendered) Modifier.pointerInput(player) {
        awaitEachGesture {
            val down = awaitFirstDown()
            when {
                down.position.x < size.width * 0.3f -> tapOrHold(down, consumeTap = false) { latestHoldBack(it) }
                down.position.x > size.width * 0.7f -> tapOrHold(down, consumeTap = false) { latestHoldForward(it) }
            }
        }
    } else Modifier
    Box(Modifier.fillMaxSize()) {
        ContentFrame(
            player = player,
            modifier = layer.then(videoGestures).graphicsLayer { alpha = if (rendered) 1f else 0f },
            surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
            contentScale = ContentScale.Fit
        )
        if (!rendered) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
        if (showControls) {
            ViewerVideoControls(
                player, playing, duration, speed, playback, startPositionMs, onReply, holdBack, holdForward,
                Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}

@Composable
private fun ViewerVideoControls(
    player: Player,
    playing: Boolean,
    duration: Long,
    speed: Float,
    playback: MediaPlaybackController,
    startPositionMs: Long,
    onReply: (suspend (Long?, String) -> Boolean)?,
    holdBack: (Boolean) -> Unit,
    holdForward: (Boolean) -> Unit,
    modifier: Modifier
) {
    var position by remember(player) { mutableLongStateOf(startPositionMs) }
    var dragging by remember(player) { mutableFloatStateOf(Float.NaN) }
    var pausedForReply by remember(player) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) pausedForReply = false
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
            ) {
                position = newPosition.positionMs
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(player, playing) {
        position = player.currentPosition
        if (playing) {
            while (true) {
                delay(200)
                position = player.currentPosition
            }
        }
    }
    val seek = stringResource(R.string.media_seek)
    Column(
        modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.72f))
            .imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(horizontal = 8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val step: (Long) -> Unit = { delta ->
                val current = player.currentPosition
                val requested = seekPositionBy(current, duration, delta)
                if (requested != current) {
                    player.seekTo(requested)
                    position = player.currentPosition
                }
            }
            PlaybackSeekButton(false, duration > 0L, player, step, holdBack)
            IconButton(onClick = {
                pausedForReply = false
                if (playing) {
                    player.pause()
                    position = player.currentPosition
                } else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                    player.play()
                }
            }) {
                Icon(
                    painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                    stringResource(if (playing) R.string.viewer_pause else R.string.viewer_play), tint = Color.White
                )
            }
            PlaybackSeekButton(true, duration > 0L, player, step, holdForward)
            Slider(
                value = dragging.takeUnless(Float::isNaN) ?: (position.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    if (!dragging.isNaN()) {
                        val requested = (dragging * duration).toLong()
                        player.seekTo(requested)
                        position = player.currentPosition
                        dragging = Float.NaN
                    }
                },
                enabled = duration > 0L,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = seek }
            )
            SpeedButton(speed, playback)
        }
        if (onReply != null) {
            val seconds = remember(player) { derivedStateOf { position.coerceAtLeast(0L) / 1000 } }
            ViewerTimecodeRow(
                player, seconds = { seconds.value },
                onFirstInput = {
                    pausedForReply = player.playWhenReady && player.playbackState != Player.STATE_ENDED
                    player.pause()
                    position = player.currentPosition
                },
                onAccepted = {
                    val resume = pausedForReply && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    pausedForReply = false
                    if (resume) {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                        player.play()
                    }
                },
                onReply = onReply
            )
        }
    }
}

@Composable
private fun ViewerTimecodeRow(
    player: Player,
    seconds: () -> Long,
    onFirstInput: () -> Unit,
    onAccepted: () -> Unit,
    onReply: suspend (Long?, String) -> Boolean
) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var text by remember(player) { mutableStateOf("") }
    var attached by remember(player) { mutableStateOf(false) }
    var sending by remember(player) { mutableStateOf(false) }
    var status by remember(player) { mutableStateOf<Int?>(null) }
    LaunchedEffect(status) {
        if (status == R.string.timecode_reply_sent) {
            delay(1800)
            status = null
        }
    }
    val timestamp = seconds()
    val time = formatTimecode(timestamp)
    val style = MaterialTheme.typography.bodyMedium
    Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            status?.let {
                Text(
                    stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = Color.White, style = MaterialTheme.typography.labelSmall
                )
            }
            val label = stringResource(R.string.timecode_reply_title, time)
            if (attached && text.isNotEmpty()) {
                Text(label, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall)
            }
            BasicTextField(
                value = text,
                onValueChange = { value ->
                    if (!sending) {
                        if (!attached && value.isNotEmpty()) {
                            attached = true
                            onFirstInput()
                        }
                        text = value
                        status = null
                    }
                },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                textStyle = style.copy(color = Color.White),
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                maxLines = 4,
                decorationBox = { input ->
                    Box(Modifier.padding(vertical = 5.dp)) {
                        if (text.isEmpty()) Text(
                            if (attached) label else stringResource(R.string.timecode_reply_hint, time),
                            color = Color.White.copy(alpha = 0.8f), style = style
                        )
                        input()
                    }
                }
            )
        }
        val canSend = !sending && text.isNotBlank()
        val send: (Long?) -> Unit = { sentTimestamp ->
            sending = true
            status = null
            scope.launch {
                val sent = onReply(sentTimestamp, text)
                sending = false
                if (sent) {
                    text = ""
                    attached = false
                    status = R.string.timecode_reply_sent
                    focus.clearFocus()
                    keyboard?.hide()
                    onAccepted()
                } else status = R.string.timecode_reply_failed
            }
        }
        val color = Color.White.copy(alpha = if (canSend) 1f else 0.38f)
        if (attached) {
            IconButton(enabled = canSend, onClick = { send(timestamp) }) {
                TimecodeSendContent(timestamp, color)
            }
        }
        IconButton(enabled = canSend, onClick = { send(null) }) {
            Icon(
                painterResource(R.drawable.ic_send), stringResource(R.string.message_send), tint = color
            )
        }
    }
}
