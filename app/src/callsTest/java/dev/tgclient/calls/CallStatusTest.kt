package dev.tgclient.calls

import dev.tgclient.R
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallStatusTest {
    @Test
    fun pendingUsesDirectionAndReceipt() {
        val pending = TdApi.CallStatePending(true, false)
        val connecting = status(pending, outgoing = true)
        assertEquals(CallPhase.Connecting, connecting.phase)
        assertEquals(CallPhase.Ringing, status(TdApi.CallStatePending(true, true), outgoing = true).phase)
        assertEquals(CallPhase.Incoming, status(pending).phase)
        assertEquals(CallPhase.Connecting, status(pending, previous = connecting).phase)
        assertNull(connecting.connectedAt)
    }

    @Test
    fun readyStartsTimerOnceAndExposesEmojis() {
        val exchanging = status(TdApi.CallStateExchangingKeys())
        assertEquals(CallPhase.ExchangingKeys, exchanging.phase)
        assertNull(exchanging.connectedAt)
        val emojis = arrayOf("🐈", "🍋", "🐳", "🌙")
        val ready = TdApi.CallStateReady(TdApi.CallProtocol(), emptyArray(), "", byteArrayOf(), emojis, false, false, "")
        val connected = status(ready, previous = exchanging, now = 5_000)
        assertEquals(CallPhase.Connected, connected.phase)
        assertEquals(emojis.toList(), connected.emojis)
        assertEquals(5_000L, connected.connectedAt)
        assertEquals(5_000L, status(ready, previous = connected, now = 8_000).connectedAt)
        assertEquals(3, callDuration(connected.connectedAt, 8_000))
        assertEquals(0, callDuration(connected.connectedAt, 4_000))
        assertEquals(0, callDuration(null, 8_000))
    }

    @Test
    fun endingAndErrorPreserveTheTimerOrigin() {
        val connected = CallStatus(CallPhase.Connected, R.string.call_connected, connectedAt = 1_000)
        val ending = status(TdApi.CallStateHangingUp(), previous = connected)
        assertEquals(CallPhase.Ending, ending.phase)
        assertFalse(ending.phase.terminal)
        assertEquals(connected.connectedAt, ending.connectedAt)
        val error = status(TdApi.CallStateError(TdApi.Error(500, "Remote call failure")), previous = ending)
        assertEquals(CallPhase.Error, error.phase)
        assertTrue(error.phase.terminal)
        assertEquals(connected.connectedAt, error.connectedAt)
        assertEquals(R.string.call_error, error.label)
    }

    @Test
    fun everyDiscardReasonHasAnEndedState() {
        val reasons = listOf(
            TdApi.CallDiscardReasonEmpty() to R.string.call_ended,
            TdApi.CallDiscardReasonMissed() to R.string.call_ended_missed,
            TdApi.CallDiscardReasonDeclined() to R.string.call_ended_declined,
            TdApi.CallDiscardReasonDisconnected() to R.string.call_ended_disconnected,
            TdApi.CallDiscardReasonHungUp() to R.string.call_ended_hung_up,
            TdApi.CallDiscardReasonUpgradeToGroupCall() to R.string.call_ended_group
        )
        for ((reason, label) in reasons) {
            val result = status(TdApi.CallStateDiscarded(reason, false, false, false))
            assertEquals(CallPhase.Ended, result.phase)
            assertTrue(result.phase.terminal)
            assertEquals(label, result.label)
        }
    }

    @Test
    fun silentEngineAdvertisesOnlyProtocolsItCanSpeak() {
        assertTrue(SilentCallMediaEngine.libraryVersions.isEmpty())
    }

    private fun status(
        state: TdApi.CallState,
        outgoing: Boolean = false,
        previous: CallStatus? = null,
        now: Long = 1_000
    ) = callStatus(TdApi.Call(1, 2L, 3L, outgoing, false, state), previous, now)
}
