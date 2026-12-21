package dev.tgclient.media

import dev.tgclient.settings.LocalSpokenFeedback
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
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
import dev.tgclient.ui.AccessibleDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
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
import androidx.compose.ui.res.pluralStringResource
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
import kotlin.math.abs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun MiniPlayer(
    playback: MediaPlaybackController,
    videoNotes: Boolean? = null,
    onOpenMessage: (chatId: Long, messageId: Long) -> Unit
) {
    val controls by playback.controls.collectAsStateWithLifecycle()
    val item = controls.item ?: return
    if (videoNotes != null && videoNotes != (item.key.kind == PlaybackKind.VideoNote)) return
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
            val instance = controls.instance
            val seek: (Long) -> Unit = { if (playback.controls.value.instance == instance) playback.seekBy(it) }
            val seekEnabled = controls.phase != PlaybackPhase.Failed
            Spacer(Modifier.width(4.dp))
            PlaybackSeekButton(false, seekEnabled, instance, seek) { held ->
                if (held) playback.startRewind(instance) else playback.endRewind()
            }
            Box(
                Modifier.size(width = 40.dp, height = 48.dp).clickable(role = Role.Button, onClick = playback::toggle),
                contentAlignment = Alignment.Center
            ) { PlaybackIcon(controls) }
            PlaybackSeekButton(true, seekEnabled, instance, seek) { held ->
                if (held) playback.startBoost(instance) else playback.endBoost()
            }
            Spacer(Modifier.width(8.dp))
            val source by playback.source.collectAsStateWithLifecycle()
            Text(
                playbackTitle(item, source?.takeIf { it.chatId == item.key.chatId }?.title),
                Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge
            )
            if (item.key.kind == PlaybackKind.VideoNote && controls.phase != PlaybackPhase.Failed) {
                IconButton(onClick = { playback.openFullscreen(null) }) {
                    Icon(painterResource(R.drawable.ic_fullscreen), stringResource(R.string.video_note_fullscreen))
                }
            }
            VolumeButton()
            SpeedButton(controls.shownSpeed, playback)
            IconButton(onClick = playback::stop) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.media_close))
            }
        }
        if (controls.started) {
            val position = playback.state.collectAsStateWithLifecycle()
            val spoken = if (LocalSpokenFeedback.current) spokenPlaybackPosition(item, position) else null
            Box(Modifier.padding(horizontal = 16.dp)) {
                SoundProgress(null, {
                    val current = position.value
                    if (current.controls.item?.key == item.key && current.durationMs > 0) {
                        (current.positionMs.toFloat() / current.durationMs).coerceIn(0f, 1f)
                    } else 0f
                }, spoken) { playback.seekCurrent(item, it) }
            }
        }
        AccessibleDivider()
    }
}

/** The chat the message comes from, and its sender when that is someone else, as in "Team chat · Alex". */
@Composable
private fun playbackTitle(item: PlaybackItem, chat: String?): String {
    val sender = item.sender.takeIf { it.isNotBlank() }
    return when {
        chat == null -> sender ?: stringResource(
            when (item.key.kind) {
                PlaybackKind.VideoNote -> R.string.video_note
                PlaybackKind.Voice -> R.string.voice_note
                PlaybackKind.Audio -> R.string.audio
            }
        )
        sender == null || sender == chat -> chat
        else -> stringResource(R.string.media_source_sender, chat, sender)
    }
}

@Composable
internal fun AudioPlayButton(item: PlaybackItem, playback: MediaPlaybackController, queue: () -> List<PlaybackItem>) {
    val itemControls = remember(playback, item.key) {
        playback.controls.map { it.takeIf { state -> state.item?.key == item.key } }.distinctUntilChanged()
    }
    val controls by itemControls.collectAsStateWithLifecycle(playback.controls.value.takeIf { it.item?.key == item.key })
    val current = controls
    IconButton(
        onClick = {
            if (playback.controls.value.item?.key == item.key) playback.toggle()
            else playback.play(item, queue())
        },
        modifier = playbackSeekActions(current, item, playback)
    ) { PlaybackIcon(current) }
}

@Composable
internal fun SoundBubble(
    item: PlaybackItem,
    waveform: VoiceSamples?,
    unlistened: Boolean,
    width: Dp,
    playback: MediaPlaybackController,
    voiceQueue: () -> List<PlaybackItem>,
    onLongClick: (() -> Unit)?,
    onDoubleClick: (() -> Unit)?,
    title: String? = null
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
                onLongClickLabel = stringResource(R.string.message_select),
                onDoubleClick = onDoubleClick,
                onClick = {
                    if (playback.controls.value.item?.key == item.key) playback.toggle()
                    else playback.play(item, voiceQueue())
                }
            ).then(playbackSeekActions(current, item, playback)),
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(40.dp).background(accent, CircleShape), contentAlignment = Alignment.Center) {
                PlaybackIcon(current, color = MaterialTheme.colorScheme.onPrimary)
            }
        }
        Column(Modifier.weight(1f)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val position = if (current == null) null else playback.state.collectAsStateWithLifecycle()
            val drawFraction: () -> Float = {
                val state = position?.value
                if (state == null || state.controls.item?.key != item.key || state.durationMs <= 0) 0f
                else (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
            }
            val spokenPosition = if (LocalSpokenFeedback.current) spokenPlaybackPosition(item, position) else null
            SoundProgress(waveform, drawFraction, spokenPosition) { playback.seek(item, voiceQueue(), it) }
            Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                val seconds by remember(position, item.key, item.durationMs) {
                    derivedStateOf {
                        val state = position?.value
                        val time = if (state?.controls?.playing == true && state.controls.item?.key == item.key) {
                            state.positionMs
                        } else item.durationMs
                        (time / 1000).toInt()
                    }
                }
                Text(
                    mediaTime(seconds), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (unlistened && current?.started != true) {
                    val unlistened = stringResource(R.string.voice_unlistened)
                    Box(
                        Modifier.padding(start = 6.dp).size(6.dp).background(accent, CircleShape)
                            .semantics { contentDescription = unlistened }
                    )
                }
                if (current != null) {
                    Box(Modifier.weight(1f))
                    SpeedButton(current.shownSpeed, playback)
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
                controls.item?.key?.kind == PlaybackKind.Audio -> R.string.rich_audio_downloading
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
private fun SoundProgress(
    samples: VoiceSamples?, position: () -> Float, spokenPosition: String?, onSeek: (Float) -> Unit
) {
    val seek by rememberUpdatedState(onSeek)
    val playedPosition by rememberUpdatedState(position)
    val dragPosition = remember { mutableFloatStateOf(Float.NaN) }
    val description = stringResource(if (samples == null) R.string.rich_audio_seek else R.string.voice_seek)
    val accent = MaterialTheme.colorScheme.primary
    val dimmed = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val accessibilityPosition by remember {
        derivedStateOf { (playedPosition() * 20).toInt() / 20f }
    }
    Canvas(
        Modifier.fillMaxWidth().height(if (samples == null) 18.dp else 30.dp)
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(accessibilityPosition, 0f..1f)
                if (spokenPosition != null) stateDescription = spokenPosition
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
                val bars = samples?.resample(count)
                val heightScale = (size.height - stroke) / 62f
                onDrawBehind {
                    val fraction = dragPosition.floatValue.takeUnless(Float::isNaN) ?: playedPosition()
                    if (bars == null) {
                        val start = Offset(0f, center.y)
                        drawLine(dimmed, start, Offset(size.width, center.y), stroke, StrokeCap.Round)
                        if (fraction > 0) drawLine(accent, start, Offset(fraction * size.width, center.y), stroke, StrokeCap.Round)
                    } else {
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
            }
    ) {}
}

@Composable
internal fun spokenPlaybackPosition(item: PlaybackItem, position: State<PlaybackState>?): String {
    val elapsed by remember(item.key, position) {
        derivedStateOf {
            val state = position?.value?.takeIf { it.controls.item?.key == item.key }
            ((state?.positionMs ?: 0L) / 1000).toInt()
        }
    }
    return stringResource(
        R.string.accessibility_playback_position, mediaTime(elapsed), mediaTime((item.durationMs / 1000).toInt())
    )
}

@Composable
internal fun mediaTime(seconds: Int): String =
    if (seconds < 3600) stringResource(R.string.message_duration, seconds / 60, seconds % 60)
    else stringResource(R.string.message_duration_hours, seconds / 3600, seconds / 60 % 60, seconds % 60)

@Composable
internal fun spokenMediaTime(seconds: Long): String {
    val hours = (seconds / 3600).toInt()
    val minutes = (seconds / 60 % 60).toInt()
    val remainder = (seconds % 60).toInt()
    val hourText = if (hours > 0) pluralStringResource(R.plurals.timecode_hours, hours, hours) else null
    val minuteText = if (minutes > 0) pluralStringResource(R.plurals.timecode_minutes, minutes, minutes) else null
    val secondText = if (remainder > 0 || hours == 0 && minutes == 0) {
        pluralStringResource(R.plurals.timecode_seconds, remainder, remainder)
    } else null
    val larger = if (hourText != null && minuteText != null) {
        stringResource(R.string.timecode_reply_spoken_parts, hourText, minuteText)
    } else hourText ?: minuteText
    return if (larger != null && secondText != null) {
        stringResource(R.string.timecode_reply_spoken_parts, larger, secondText)
    } else larger ?: secondText.orEmpty()
}
