package dev.tgclient.media

import dev.tgclient.settings.LocalSpokenFeedback
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import dev.tgclient.settings.LocalReduceMotion
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.messages.MessageImage
import dev.tgclient.messages.VideoNoteContent
import kotlin.math.atan2
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun VideoNoteBubble(
    item: PlaybackItem,
    note: VideoNoteContent,
    outgoing: Boolean,
    availableWidth: Dp,
    files: FileRepository,
    playback: MediaPlaybackController,
    queue: () -> List<PlaybackItem>,
    onLongClick: (() -> Unit)?,
    onDoubleClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    // In channels the circle takes the full width of a post instead of a fixed size.
    fill: Boolean = false
) {
    val flow = remember(playback, item.key) {
        playback.controls.map { it.takeIf { state -> state.item?.key == item.key } }.distinctUntilChanged()
    }
    val controls by flow.collectAsStateWithLifecycle(playback.controls.value.takeIf { it.item?.key == item.key })
    val current = controls
    val expanded = current?.phase == PlaybackPhase.Ready || current?.phase == PlaybackPhase.Buffering
    val maxDiameter = if (fill) availableWidth else minOf(260.dp, availableWidth)
    var fullscreen by remember(item.key) { mutableStateOf(false) }
    if (fullscreen && !expanded) fullscreen = false
    val diameter = animateDpAsState(
        if (expanded || fill) maxDiameter else minOf(220.dp, availableWidth),
        animationSpec = if (LocalReduceMotion.current) snap() else spring(),
        label = "video note size"
    )
    val action = stringResource(
        when {
            current?.phase == PlaybackPhase.Failed -> R.string.media_retry
            current?.playRequested == true -> R.string.media_pause
            else -> R.string.media_play
        }
    )
    Box(
        modifier.layout { measurable, constraints ->
            // Read the animation during measurement so it does not recompose the bubble each frame.
            val size = diameter.value.roundToPx()
            val width = constraints.constrainWidth(size)
            val height = constraints.constrainHeight(size)
            val content = measurable.measure(Constraints.fixed(width, height))
            layout(content.width, content.height) { content.placeRelative(0, 0) }
        }.clip(CircleShape).combinedClickable(
            onClickLabel = action, role = Role.Button, onLongClick = onLongClick, onDoubleClick = onDoubleClick,
            onClick = {
                if (playback.controls.value.item?.key == item.key) playback.toggle()
                else playback.play(item, queue())
            }
        ).then(playbackSeekActions(current, item, playback)),
        contentAlignment = Alignment.Center
    ) {
        MessageImage(note.thumbnail, maxDiameter, files, circle = true, modifier = Modifier.matchParentSize())
        if (expanded) {
            val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
            // One surface at a time: the full-screen view takes the player while it is open.
            if (lifecycle == Lifecycle.State.RESUMED && !fullscreen) VideoNoteSurface(playback)
            VideoNoteProgress(playback, item, queue)
            Box(Modifier.align(Alignment.TopCenter).padding(top = 20.dp)) {
                SpeedButton(current.speed, playback)
            }
            Box(
                Modifier.align(Alignment.CenterEnd).padding(end = 24.dp).size(36.dp)
                    .clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.video_note_fullscreen)) {
                        fullscreen = true
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(R.drawable.ic_fullscreen), stringResource(R.string.video_note_fullscreen),
                    Modifier.size(22.dp), tint = Color.White
                )
            }
        }
        if (fullscreen) VideoNoteFullscreen(item, note, outgoing, files, playback, queue) { fullscreen = false }
        if (!expanded || current.phase == PlaybackPhase.Buffering) {
            Box(
                Modifier.size(42.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape),
                contentAlignment = Alignment.Center
            ) { PlaybackIcon(current, video = true, color = Color.White) }
        }
        VideoNoteBadge(
            item, playback, expanded, !outgoing && !note.viewed && current?.started != true,
            Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)
        )
    }
}

@Composable
private fun VideoNoteFullscreen(
    item: PlaybackItem,
    note: VideoNoteContent,
    outgoing: Boolean,
    files: FileRepository,
    playback: MediaPlaybackController,
    queue: () -> List<PlaybackItem>,
    onClose: () -> Unit
) {
    val controls by playback.controls.collectAsStateWithLifecycle()
    val current = controls.takeIf { it.item?.key == item.key }
    if (current == null) {
        // The queue moved on to another message or playback stopped.
        LaunchedEffect(Unit) { onClose() }
        return
    }
    val action = stringResource(if (current.playRequested) R.string.media_pause else R.string.media_play)
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.94f))
                .clickable(interactionSource = null, indication = null, onClick = onClose),
            contentAlignment = Alignment.Center
        ) {
            val diameter = minOf(maxWidth, maxHeight) - 24.dp
            Box(
                Modifier.size(diameter).clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = action, onClick = playback::toggle)
                    .then(playbackSeekActions(current, item, playback)),
                contentAlignment = Alignment.Center
            ) {
                MessageImage(note.thumbnail, diameter, files, circle = true, modifier = Modifier.matchParentSize())
                val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
                if (lifecycle == Lifecycle.State.RESUMED) VideoNoteSurface(playback)
                VideoNoteProgress(playback, item, queue)
                Box(Modifier.align(Alignment.TopCenter).padding(top = 28.dp)) {
                    SpeedButton(current.speed, playback)
                }
                if (!current.playRequested || current.phase == PlaybackPhase.Buffering) {
                    Box(
                        Modifier.size(56.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) { PlaybackIcon(current, video = true, color = Color.White) }
                }
                VideoNoteBadge(
                    item, playback, true, !outgoing && !note.viewed && !current.started,
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                )
            }
            Box(
                Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp)
                    .size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.video_note_fullscreen_close), tint = Color.White)
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoNoteSurface(playback: MediaPlaybackController) {
    val player = remember(playback) { playback.videoPlayer() }
    var rendered by remember(player) { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { rendered = true }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    PlayerSurface(
        player = player,
        surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (rendered) 1f else 0f }
    )
}

@Composable
private fun VideoNoteBadge(
    item: PlaybackItem,
    playback: MediaPlaybackController,
    active: Boolean,
    unviewed: Boolean,
    modifier: Modifier
) {
    val position = if (active) playback.state.collectAsStateWithLifecycle() else null
    val seconds by remember(position, item) {
        derivedStateOf {
            val state = position?.value?.takeIf { it.controls.item?.key == item.key }
            ((state?.let { it.durationMs - it.positionMs } ?: item.durationMs).coerceAtLeast(0) / 1000).toInt()
        }
    }
    Row(
        modifier.background(Color.Black.copy(alpha = 0.65f), CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(mediaTime(seconds), color = Color.White, style = MaterialTheme.typography.labelSmall)
        if (unviewed) {
            val description = stringResource(R.string.video_unviewed)
            Box(Modifier.size(6.dp).background(Color.White, CircleShape).semantics { contentDescription = description })
        }
    }
}

@Composable
private fun VideoNoteProgress(playback: MediaPlaybackController, item: PlaybackItem, queue: () -> List<PlaybackItem>) {
    val position = playback.state.collectAsStateWithLifecycle()
    val onSeek by rememberUpdatedState<(Float) -> Unit> { playback.seek(item, queue(), it) }
    val description = stringResource(R.string.video_seek)
    val spokenPosition = if (LocalSpokenFeedback.current) spokenPlaybackPosition(item, position) else null
    val accessibilityPosition by remember(position, item.key) {
        derivedStateOf { (position.value.fractionFor(item) * 20).toInt() / 20f }
    }
    Canvas(
        Modifier.fillMaxSize()
            .pointerInput(item.key) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    if ((down.position - center).getDistance() < size.width / 2f - 15.dp.toPx()) return@awaitEachGesture
                    fun seek(point: Offset) {
                        val delta = point - center
                        val turns = atan2(delta.x, -delta.y) / (2 * Math.PI)
                        onSeek(((turns + 1) % 1).toFloat())
                    }
                    down.consume()
                    seek(down.position)
                    do {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        change.consume()
                        if (change.position != change.previousPosition) seek(change.position)
                    } while (change.pressed)
                }
            }
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(accessibilityPosition, 0f..1f)
                if (spokenPosition != null) stateDescription = spokenPosition
                setProgress { onSeek(it.coerceIn(0f, 1f)); true }
            }
    ) {
        val fraction = position.value.fractionFor(item)
        val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        val inset = 4.dp.toPx()
        val topLeft = Offset(inset, inset)
        val bounds = Size(size.width - 2 * inset, size.height - 2 * inset)
        drawArc(Color.Black.copy(alpha = 0.55f), -90f, 360f, false, topLeft, bounds, style = stroke)
        drawArc(Color.White, -90f, 360f * fraction, false, topLeft, bounds, style = stroke)
    }
}

private fun PlaybackState.fractionFor(item: PlaybackItem): Float =
    if (controls.item?.key == item.key && durationMs > 0) {
        (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else 0f
