package dev.tgclient.messages

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import dev.tgclient.R
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.SpeedButton
import kotlinx.coroutines.delay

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
    onError: () -> Unit
) {
    val context = LocalContext.current
    val error by rememberUpdatedState(onError)
    val controls by playback.controls.collectAsStateWithLifecycle()
    val player = remember(uri, stream, loop, silent) {
        ExoPlayer.Builder(context.applicationContext)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                !silent
            )
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
                volume = if (silent) 0f else 1f
                repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            }
    }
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
            override fun onPlayerError(failure: PlaybackException) { error() }
        }
        playback.stop()
        player.addListener(listener)
        val item = MediaItem.fromUri(uri)
        if (stream == null) player.setMediaItem(item)
        else player.setMediaSource(ProgressiveMediaSource.Factory(stream).createMediaSource(item))
        player.playWhenReady = true
        player.prepare()
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player, controls.speed) { player.setPlaybackSpeed(controls.speed) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    Box(Modifier.fillMaxSize()) {
        ContentFrame(
            player = player,
            modifier = layer.graphicsLayer { alpha = if (rendered) 1f else 0f },
            surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
            contentScale = ContentScale.Fit
        )
        if (!rendered) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
        if (showControls) {
            ViewerVideoControls(player, playing, duration, controls.speed, playback, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun ViewerVideoControls(
    player: Player, playing: Boolean, duration: Long, speed: Float, playback: MediaPlaybackController, modifier: Modifier
) {
    var position by remember(player) { mutableLongStateOf(0L) }
    var dragging by remember(player) { mutableFloatStateOf(Float.NaN) }
    LaunchedEffect(player, playing) {
        position = player.currentPosition
        if (playing) {
            while (true) {
                delay(200)
                position = player.currentPosition
            }
        }
    }
    val seekDescription = stringResource(R.string.media_seek)
    Row(
        modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.72f))
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = {
            if (playing) player.pause() else {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.play()
            }
        }) {
            Icon(
                painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                stringResource(if (playing) R.string.viewer_pause else R.string.viewer_play), tint = Color.White
            )
        }
        Slider(
            value = dragging.takeUnless(Float::isNaN) ?: (position.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f),
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                if (!dragging.isNaN()) {
                    position = (dragging * duration).toLong()
                    player.seekTo(position)
                    dragging = Float.NaN
                }
            },
            enabled = duration > 0L,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = seekDescription }
        )
        SpeedButton(speed, playback)
    }
}
