package dev.tgclient.media

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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

private const val SEEK_STEP_MS = 1000L

@Composable
internal fun PlaybackSeekButton(
    forward: Boolean,
    enabled: Boolean,
    playbackKey: Any,
    onSeek: (Long) -> Unit,
    color: Color = LocalContentColor.current
) {
    val label = stringResource(if (forward) R.string.playback_seek_forward else R.string.playback_seek_back)
    val step = if (forward) SEEK_STEP_MS else -SEEK_STEP_MS
    val seek by rememberUpdatedState(onSeek)
    val interactions = remember { MutableInteractionSource() }
    val hold = if (enabled) Modifier.pointerInput(playbackKey, step) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val press = PressInteraction.Press(down.position)
            interactions.tryEmit(press)
            var released = false
            try {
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
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            // Handle keyboard and accessibility clicks through clickable, and touch holds below.
            .clickable(interactions, LocalIndication.current, enabled, role = Role.Button) { seek(step) }
            .semantics { contentDescription = label }
            .then(hold),
        contentAlignment = Alignment.Center
    ) {
        Text(
            stringResource(if (forward) R.string.playback_seek_forward_short else R.string.playback_seek_back_short),
            Modifier.clearAndSetSemantics {}, color = color.copy(alpha = if (enabled) color.alpha else color.alpha * 0.38f),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1
        )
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
