package dev.tgclient.messages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * What the composer is about to send. It belongs to the screen of the chat, because the composer goes away while messages
 * are selected, and must neither lose the photos nor offer something shared a second time when it comes back.
 */
@Stable
internal class ComposerStaging(
    includeShared: MutableState<Boolean>, sharedAsMedia: MutableState<Boolean?>,
    sharedText: MutableState<Boolean>, sharedTextEdited: MutableState<Boolean>
) {
    var picked by mutableStateOf<StagedAttachments?>(null)
    /** The shared files are still waiting. */
    var includeShared by includeShared
    var sharedAsMedia by sharedAsMedia
    /** The input field still holds the shared text, perhaps changed by the user. */
    var sharedText by sharedText
    /** The changed text is in the chat's draft. */
    var sharedTextEdited by sharedTextEdited

    /** Text of the message on its way, and how many had been accepted before it. */
    var submitted: String? = null
        private set
    private var acceptedBefore = 0

    fun submit(text: String, state: ComposerState) {
        submitted = text
        acceptedBefore = state.accepted
    }

    /** The text of the message that has been accepted since [submit], once. */
    fun takeAccepted(state: ComposerState): String? =
        if (state.accepted == acceptedBefore) null else submitted.also { submitted = null }

    fun finishSharing() {
        includeShared = false
        sharedText = false
    }
}

@Composable
internal fun rememberComposerStaging(session: MessageSession): ComposerStaging {
    val includeShared = rememberSaveable { mutableStateOf(true) }
    val sharedAsMedia = rememberSaveable { mutableStateOf<Boolean?>(null) }
    val sharedText = rememberSaveable { mutableStateOf(true) }
    val sharedTextEdited = rememberSaveable { mutableStateOf(false) }
    val staging = remember(session) { ComposerStaging(includeShared, sharedAsMedia, sharedText, sharedTextEdited) }
    DisposableEffect(staging) {
        // While sending, the session still needs the files and removes them itself.
        onDispose { if (!session.composer.value.sending) staging.picked?.deleteCaptures() }
    }
    return staging
}
