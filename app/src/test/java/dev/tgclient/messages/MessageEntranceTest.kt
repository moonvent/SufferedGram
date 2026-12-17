package dev.tgclient.messages

import androidx.compose.ui.geometry.Rect
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageEntranceTest {
    private val origin = MessageEntranceOrigin(MessageEntranceKind.VideoNote, Rect(20f, 20f, 300f, 300f))
    private val pending = PendingMessageEntrance(9, origin)

    @Test
    fun matchesOnlyTheLocalOutgoingPendingSend() {
        val message = TdApi.Message().apply {
            id = 31
            isOutgoing = true
            sendingState = TdApi.MessageSendingStatePending(3)
        }
        assertNull(pending.match(message, 1000))

        message.sendingState = TdApi.MessageSendingStatePending(9)
        message.isOutgoing = false
        assertNull(pending.match(message, 1000))

        message.isOutgoing = true
        message.schedulingState = TdApi.MessageSchedulingStateSendAtDate(2000, 0)
        assertNull(pending.match(message, 1000))

        message.schedulingState = null
        val entrance = checkNotNull(pending.match(message, 1000))
        assertEquals(31L, entrance.pendingId)
        assertEquals(origin, entrance.origin)

        message.sendingState = null
        assertNull(pending.match(message, 1000))
    }

    @Test
    fun claimsAnEntranceOnceAndSkipsRowsPlacedLate() {
        val entrance = MessageEntrance(31, origin, 1000)
        assertTrue(entrance.claim(1016))
        assertFalse(entrance.claim(1032))
        assertFalse(MessageEntrance(32, origin, 1000).claim(1600))
    }
}
