package dev.tgclient.media

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * Stops a video note of this chat when the person taps into the message input to type.
 *
 * Only a tap that brings the keyboard up counts: while the keyboard is already open, playback goes on
 * until the first letter, where the timecode reply takes over as before.
 */
@Stable
internal class InputPlaybackPause(private val chatId: Long, private val playback: MediaPlaybackController) {
    val interactions = MutableInteractionSource()
    private var focused = false

    fun focusChanged(isFocused: Boolean) {
        if (isFocused && !focused) pause()
        focused = isFocused
    }

    fun pause() {
        val controls = playback.controls.value
        val key = controls.item?.key ?: return
        if (key.kind == PlaybackKind.VideoNote && key.chatId == chatId) playback.pauseForInput(controls.instance)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberInputPlaybackPause(chatId: Long, playback: MediaPlaybackController): InputPlaybackPause {
    val pause = remember(chatId, playback) { InputPlaybackPause(chatId, playback) }
    val keyboardOpen by rememberUpdatedState(WindowInsets.isImeVisible)
    LaunchedEffect(pause) {
        // A focused field whose keyboard was hidden gets no focus change on the next tap.
        pause.interactions.interactions.collect { if (it is PressInteraction.Press && !keyboardOpen) pause.pause() }
    }
    return pause
}
