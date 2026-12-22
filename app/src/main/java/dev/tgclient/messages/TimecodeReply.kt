package dev.tgclient.messages

import dev.tgclient.media.PlaybackItem
import dev.tgclient.media.PlaybackPhase
import dev.tgclient.media.PlaybackState
import org.drinkless.tdlib.TdApi

internal fun formatTimecode(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = seconds / 60
    val remainder = (seconds % 60).toString().padStart(2, '0')
    return if (hours == 0L) "$minutes:$remainder"
    else "$hours:${(minutes % 60).toString().padStart(2, '0')}:$remainder"
}

internal fun timecodeText(text: String, seconds: Long?): String = when {
    seconds == null -> text
    text.isBlank() -> formatTimecode(seconds)
    else -> "${formatTimecode(seconds)} $text"
}

internal fun TdApi.FormattedText.withTimecode(seconds: Long?): TdApi.FormattedText {
    if (seconds == null) return this
    val next = timecodeText(text, seconds)
    if (text.isBlank()) return TdApi.FormattedText(next, emptyArray())
    val shift = next.length - text.length
    return TdApi.FormattedText(
        next, entities.map { TdApi.TextEntity(it.offset + shift, it.length, it.type) }.toTypedArray()
    )
}

internal fun TimecodeReply?.secondsForSend(shown: TimecodeReply?): Long? =
    shown?.takeIf { this != null && it.instance == instance }?.seconds

internal data class TimecodeReply(
    val item: PlaybackItem,
    val instance: Long,
    val seconds: Long,
    val addedReply: Boolean,
    val pauseOwner: Any? = null,
    val following: Boolean = true
) {
    fun follow(state: PlaybackState, hasText: Boolean): TimecodeReply? {
        if (!following) return this
        if (state.controls.instance != instance || state.controls.item?.key != item.key ||
            state.controls.phase == PlaybackPhase.Failed
        ) return if (hasText) copy(following = false) else null
        val seconds = state.positionMs.coerceAtLeast(0) / 1000
        val item = state.controls.item
        return if (seconds == this.seconds && item == this.item) this else copy(seconds = seconds, item = item)
    }
}

internal fun canAttachTimecode(
    firstInput: Boolean,
    composer: ComposerState,
    target: MessageRef,
    reply: MessageRef?,
    startedInScope: Boolean
): Boolean = firstInput && composer.allowed && composer.edit == null &&
    (reply == null || reply == target) && startedInScope

internal fun resolveMediaTimestamp(
    source: MessageRef,
    ownMedia: Boolean,
    reply: MessageRef?,
    seconds: Int,
    hasLoadedMedia: (MessageRef) -> Boolean
): Pair<MessageRef, Long>? {
    if (seconds < 0) return null
    val target = if (ownMedia) source else reply?.takeIf { it.chatId == source.chatId } ?: return null
    return if (hasLoadedMedia(target)) target to seconds * 1000L else null
}

internal fun TdApi.MessageContent.supportsTimecode(): Boolean = when (this) {
    is TdApi.MessageVideo -> !isSecret
    is TdApi.MessageVideoNote -> !isSecret
    is TdApi.MessageVoiceNote, is TdApi.MessageAudio -> true
    else -> false
}
