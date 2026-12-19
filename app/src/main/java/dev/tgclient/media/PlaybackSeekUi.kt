package dev.tgclient.media

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.indication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.tgclient.R

internal const val SEEK_STEP_MS = 1000L

@Composable
internal fun PlaybackSeekButton(
    forward: Boolean,
    enabled: Boolean,
    playbackKey: Any,
    onSeek: (Long) -> Unit,
    // A hold calls this with true and, when it lifts, false; without it a hold repeats the seek.
    onHold: ((Boolean) -> Unit)? = null
) {
    val label = stringResource(if (forward) R.string.playback_seek_forward else R.string.playback_seek_back)
    val step = if (forward) SEEK_STEP_MS else -SEEK_STEP_MS
    val seek by rememberUpdatedState(onSeek)
    val interactions = remember { MutableInteractionSource() }
    val holdAction by rememberUpdatedState(onHold)
    val holds = onHold != null
    val hold = if (enabled) Modifier.pointerInput(playbackKey, step, holds) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val press = PressInteraction.Press(down.position)
            interactions.tryEmit(press)
            var released = false
            if (holds) try {
                val result = tapOrHold(down) { holdAction?.invoke(it) }
                if (result == TapOrHold.Tap) seek(step)
                released = result != TapOrHold.Moved
            } finally {
                interactions.tryEmit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
            } else try {
                seek(step)
                var interval = 400L
                while (true) {
                    val up = withTimeoutOrNull(interval) {
                        val release = waitForUpOrCancellation()
                        release?.consume()
                        release != null
                    }
                    if (up != null) {
                        released = up
                        break
                    }
                    seek(step)
                    interval = 150L
                }
            } finally {
                interactions.tryEmit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
            }
        }
    } else Modifier
    // A pill like the speed button; the touch area keeps the full 48 dp height of the row.
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.height(48.dp)
            // Handle keyboard and accessibility clicks through clickable, and touch holds below.
            .clickable(interactions, null, enabled, role = Role.Button) { seek(step) }
            .semantics { contentDescription = label }
            .then(hold),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.height(30.dp).clip(CircleShape).background(colors.secondaryContainer)
                .indication(interactions, LocalIndication.current).padding(horizontal = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            val color = colors.onSecondaryContainer
            Text(
                stringResource(if (forward) R.string.playback_seek_forward_short else R.string.playback_seek_back_short),
                Modifier.clearAndSetSemantics {}, color = if (enabled) color else color.copy(alpha = 0.38f),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun playbackSeekActions(
    controls: PlaybackControls?,
    item: PlaybackItem,
    playback: MediaPlaybackController
): Modifier {
    val instance = controls?.takeUnless { it.phase == PlaybackPhase.Failed }?.instance ?: return Modifier
    val back = stringResource(R.string.playback_seek_back)
    val forward = stringResource(R.string.playback_seek_forward)
    val seek: (Long) -> Boolean = { step ->
        val current = playback.controls.value
        current.instance == instance && current.item?.key == item.key && playback.seekBy(step)
    }
    return Modifier.semantics {
        customActions = listOf(
            CustomAccessibilityAction(back) { seek(-SEEK_STEP_MS) },
            CustomAccessibilityAction(forward) { seek(SEEK_STEP_MS) }
        )
    }
}
