package dev.tgclient.media

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.messages.VoiceContent
import kotlin.math.abs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun MiniPlayer(
    playback: MediaPlaybackController,
    onOpenMessage: (chatId: Long, messageId: Long) -> Unit
) {
    val controls by playback.controls.collectAsStateWithLifecycle()
    val item = controls.item ?: return
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)) {
        val openMessage = stringResource(R.string.media_open_message)
        Row(
            Modifier.fillMaxWidth().height(48.dp)
                .clickable(onClickLabel = openMessage) {
                    playback.controls.value.item?.key?.let { onOpenMessage(it.chatId, it.messageId) }
                }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = playback::toggle) { PlaybackIcon(controls) }
            Text(
                if (item.key.kind == PlaybackKind.VideoNote) stringResource(R.string.video_note) else item.sender,
                Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge
            )
            SpeedButton(controls.speed, playback::cycleSpeed)
            IconButton(onClick = playback::stop) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.media_close))
            }
        }
        HorizontalDivider()
    }
}

@Composable
internal fun VoiceBubble(
    item: PlaybackItem,
    voice: VoiceContent,
    outgoing: Boolean,
    width: Dp,
    playback: MediaPlaybackController,
    voiceQueue: () -> List<PlaybackItem>,
    onLongClick: (() -> Unit)?,
    onDoubleClick: (() -> Unit)?
) {
    val itemControls = remember(playback, item.key) {
        playback.controls.map { it.takeIf { state -> state.item?.key == item.key } }.distinctUntilChanged()
    }
    val controls by itemControls.collectAsStateWithLifecycle(
        playback.controls.value.takeIf { it.item?.key == item.key }
    )
    val current = controls
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier.width(minOf(280.dp, width)),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                role = Role.Button,
                onLongClick = onLongClick,
                onLongClickLabel = stringResource(R.string.message_actions),
                onDoubleClick = onDoubleClick,
                onClick = {
                    if (playback.controls.value.item?.key == item.key) playback.toggle()
                    else playback.play(item, voiceQueue())
                }
            ),
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(40.dp).background(accent, CircleShape), contentAlignment = Alignment.Center) {
                PlaybackIcon(current, color = MaterialTheme.colorScheme.onPrimary)
            }
        }
        Column(Modifier.weight(1f)) {
            val position = if (current == null) null else playback.state.collectAsStateWithLifecycle()
            val drawFraction: () -> Float = {
                val state = position?.value
                if (state == null || state.controls.item?.key != item.key || state.durationMs <= 0) 0f
                else (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
            }
            Waveform(voice.waveform, drawFraction) { playback.seek(item, voiceQueue(), it) }
            Row(Modifier.height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                val seconds by remember(position, item.key, voice.durationMs) {
                    derivedStateOf {
                        val state = position?.value
                        val time = if (state?.controls?.playing == true && state.controls.item?.key == item.key) {
                            state.positionMs
                        } else voice.durationMs
                        (time / 1000).toInt()
                    }
                }
                Text(
                    mediaTime(seconds), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!outgoing && !voice.listened && current?.started != true) {
                    val unlistened = stringResource(R.string.voice_unlistened)
                    Box(
                        Modifier.padding(start = 6.dp).size(6.dp).background(accent, CircleShape)
                            .semantics { contentDescription = unlistened }
                    )
                }
                if (current != null) {
                    Box(Modifier.weight(1f))
                    SpeedButton(current.speed, playback::cycleSpeed)
                }
            }
        }
    }
}

@Composable
internal fun PlaybackIcon(
    controls: PlaybackControls?, video: Boolean = false, color: Color = LocalContentColor.current
) {
    val loading = controls?.playRequested == true &&
        (controls.phase == PlaybackPhase.Downloading || controls.phase == PlaybackPhase.Buffering)
    if (loading) {
        val percent = controls.downloadPercent
        val description = stringResource(
            when {
                controls.phase != PlaybackPhase.Downloading -> R.string.media_buffering
                video || controls.item?.key?.kind == PlaybackKind.VideoNote -> R.string.video_downloading
                else -> R.string.voice_downloading
            }
        )
        Box(
            Modifier.size(24.dp).semantics { contentDescription = description },
            contentAlignment = Alignment.Center
        ) {
            if (percent == null) CircularProgressIndicator(Modifier.size(24.dp), color = color, strokeWidth = 2.dp)
            else CircularProgressIndicator({ percent / 100f }, Modifier.size(24.dp), color = color, strokeWidth = 2.dp)
            Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.media_pause), Modifier.size(12.dp), tint = color)
        }
    } else {
        val pause = controls?.playRequested == true
        val description = when {
            pause -> R.string.media_pause
            controls?.phase == PlaybackPhase.Failed -> R.string.media_retry
            else -> R.string.media_play
        }
        Icon(
            painterResource(if (pause) R.drawable.ic_pause else R.drawable.ic_play),
            stringResource(description), tint = color
        )
    }
}

@Composable
internal fun SpeedButton(speed: Float, onClick: () -> Unit) {
    val label = stringResource(when (speed) {
        1.5f -> R.string.media_speed_normal_plus
        2f -> R.string.media_speed_double
        else -> R.string.media_speed_normal
    })
    val description = stringResource(R.string.media_speed_change, label)
    FilledTonalButton(
        onClick,
        Modifier.height(30.dp).semantics { contentDescription = description },
        contentPadding = PaddingValues(horizontal = 10.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun Waveform(samples: VoiceSamples, position: () -> Float, onSeek: (Float) -> Unit) {
    val seek by rememberUpdatedState(onSeek)
    val playedPosition by rememberUpdatedState(position)
    val dragPosition = remember { mutableFloatStateOf(Float.NaN) }
    val description = stringResource(R.string.voice_seek)
    val accent = MaterialTheme.colorScheme.primary
    val dimmed = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val accessibilityPosition by remember {
        derivedStateOf { (playedPosition() * 20).toInt() / 20f }
    }
    Canvas(
        Modifier.fillMaxWidth().height(30.dp)
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(accessibilityPosition, 0f..1f)
                setProgress {
                    seek(it.coerceIn(0f, 1f))
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    var dragging = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            val fraction = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            if (!change.pressed) {
                                if (dragging || (change.position.x in 0f..size.width.toFloat() &&
                                        change.position.y in 0f..size.height.toFloat())) {
                                    change.consume()
                                    seek(fraction)
                                }
                                break
                            }
                            val delta = change.position - down.position
                            if (!dragging && abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) break
                            if (dragging || abs(delta.x) > viewConfiguration.touchSlop) {
                                dragging = true
                                change.consume()
                                dragPosition.floatValue = fraction
                            }
                        }
                    } finally {
                        dragPosition.floatValue = Float.NaN
                    }
                }
            }
            .drawWithCache {
                val stroke = 2.5.dp.toPx()
                val count = (size.width / (stroke + 2.dp.toPx())).toInt().coerceAtLeast(1)
                val step = size.width / count
                val bars = samples.resample(count)
                val heightScale = (size.height - stroke) / 62f
                onDrawBehind {
                    val fraction = dragPosition.floatValue.takeUnless(Float::isNaN) ?: playedPosition()
                    for (index in bars.indices) {
                        val x = (index + 0.5f) * step
                        val height = bars[index] * heightScale
                        drawLine(
                            if (x <= fraction * size.width) accent else dimmed,
                            Offset(x, center.y - height), Offset(x, center.y + height), stroke, StrokeCap.Round
                        )
                    }
                }
            }
    ) {}
}

@Composable
internal fun mediaTime(seconds: Int): String =
    if (seconds < 3600) stringResource(R.string.message_duration, seconds / 60, seconds % 60)
    else stringResource(R.string.message_duration_hours, seconds / 3600, seconds / 60 % 60, seconds % 60)
