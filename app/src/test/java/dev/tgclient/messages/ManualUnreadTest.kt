package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualUnreadTest {
    @Test
    fun onlyAnImmediateSendInAMarkedChatClearsTheMark() {
        val message = TdApi.Message()
        assertTrue(shouldClearManualUnreadAfterSend(true, message))
        assertFalse(shouldClearManualUnreadAfterSend(false, message))
        assertFalse(shouldClearManualUnreadAfterSend(null, message))
        message.schedulingState = TdApi.MessageSchedulingStateSendAtDate(1_800_000_000, 0)
        assertFalse(shouldClearManualUnreadAfterSend(true, message))
    }
}
