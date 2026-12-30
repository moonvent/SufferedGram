package dev.tgclient.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallSoundTest {
    @Test
    fun incomingRingsUntilItIsAnsweredSilencedOrOver() {
        val incoming = call(CallPhase.Incoming)
        assertEquals(CallSound.Ring, callSound(listOf(incoming)))
        assertNull(callSound(listOf(incoming), silenced = incoming.token))
        assertEquals(CallSound.Ring, callSound(listOf(incoming), silenced = "an earlier call"))
        assertNull(callSound(listOf(call(CallPhase.Connecting, accepted = true))))
        assertNull(callSound(listOf(call(CallPhase.Ending))))
        assertNull(callSound(listOf(call(CallPhase.Ended))))
        assertNull(callSound(emptyList()))
    }

    @Test
    fun callerHearsRingbackOnlyWhileTheOtherSideRings() {
        assertNull(callSound(listOf(call(CallPhase.Connecting, outgoing = true))))
        assertEquals(CallSound.Ringback, callSound(listOf(call(CallPhase.Ringing, outgoing = true))))
        assertNull(callSound(listOf(call(CallPhase.Connected, outgoing = true))))
    }

    @Test
    fun routeStaysOpenUntilTheConversationStarts() {
        assertEquals(CallSound.Silence, callSound(listOf(call(CallPhase.Connecting, outgoing = true, hasAudio = true))))
        assertEquals(CallSound.Silence, callSound(listOf(call(CallPhase.ExchangingKeys, accepted = true, hasAudio = true))))
        assertNull(callSound(listOf(call(CallPhase.Connected, accepted = true, hasAudio = true, connectedAt = 1L))))
        assertNull(callSound(listOf(call(CallPhase.Ending, accepted = true, hasAudio = true))))
    }

    @Test
    fun secondCallDoesNotRingIntoAConversation() {
        val calls = listOf(call(CallPhase.Connected, accepted = true), call(CallPhase.Incoming))
        assertEquals(CallSound.Buzz, callSound(calls))
        assertNull(callSound(calls, silenced = calls[1].token))
    }

    private fun call(
        phase: CallPhase, outgoing: Boolean = false, accepted: Boolean = false, hasAudio: Boolean = false, connectedAt: Long? = null
    ) = CurrentCall(1L, outgoing, CallStatus(phase, 0, connectedAt), accepted = accepted, hasAudio = hasAudio)
}
