package dev.tgclient.calls

import androidx.annotation.StringRes
import dev.tgclient.R
import org.drinkless.tdlib.TdApi

internal enum class CallPhase {
    Incoming, Connecting, Ringing, ExchangingKeys, Connected, Reconnecting, Ending, Ended, Error;

    val terminal get() = this == Ended || this == Error
}

internal data class CallStatus(
    val phase: CallPhase,
    @StringRes val label: Int,
    val connectedAt: Long? = null,
    val emojis: List<String> = emptyList()
)

internal fun callStatus(
    call: TdApi.Call,
    previous: CallStatus?,
    now: Long,
    hasAudio: Boolean = false
): CallStatus {
    val connectedAt = previous?.connectedAt
    val state = call.state
    return when (state) {
        is TdApi.CallStatePending -> when {
            !call.isOutgoing && previous?.phase != CallPhase.Connecting ->
                CallStatus(CallPhase.Incoming, R.string.call_incoming)
            call.isOutgoing && state.isReceived -> CallStatus(CallPhase.Ringing, R.string.call_ringing)
            else -> CallStatus(CallPhase.Connecting, R.string.call_connecting)
        }
        is TdApi.CallStateExchangingKeys -> CallStatus(CallPhase.ExchangingKeys, R.string.call_exchanging_keys)
        is TdApi.CallStateReady -> {
            val emojis = state.emojis.orEmpty().toList()
            when {
                !hasAudio -> CallStatus(CallPhase.Connected, R.string.call_connected, connectedAt ?: now, emojis)
                previous?.connectedAt != null -> previous.copy(emojis = emojis)
                else -> CallStatus(CallPhase.Connecting, R.string.call_connecting, emojis = emojis)
            }
        }
        is TdApi.CallStateHangingUp -> CallStatus(CallPhase.Ending, R.string.call_ending, connectedAt)
        is TdApi.CallStateDiscarded -> CallStatus(CallPhase.Ended, discardLabel(state.reason), connectedAt)
        is TdApi.CallStateError -> CallStatus(CallPhase.Error, R.string.call_error, connectedAt)
        else -> CallStatus(CallPhase.Error, R.string.call_error, connectedAt)
    }
}

private fun discardLabel(reason: TdApi.CallDiscardReason?): Int = when (reason) {
    is TdApi.CallDiscardReasonMissed -> R.string.call_ended_missed
    is TdApi.CallDiscardReasonDeclined -> R.string.call_ended_declined
    is TdApi.CallDiscardReasonDisconnected -> R.string.call_ended_disconnected
    is TdApi.CallDiscardReasonHungUp -> R.string.call_ended_hung_up
    is TdApi.CallDiscardReasonUpgradeToGroupCall -> R.string.call_ended_group
    else -> R.string.call_ended
}

internal fun callDuration(start: Long?, now: Long): Int =
    if (start == null) 0 else ((now - start).coerceAtLeast(0L) / 1_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
