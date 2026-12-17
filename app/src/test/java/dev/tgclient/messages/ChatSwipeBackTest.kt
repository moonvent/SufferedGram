package dev.tgclient.messages

import androidx.compose.ui.unit.Velocity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSwipeBackTest {
    @Test
    fun aDragClosesTheChatAtOneThirdOfTheScreen() {
        assertFalse(shouldFinishChatSwipe(299f, 900f, Velocity.Zero, 24f, 850f))
        assertTrue(shouldFinishChatSwipe(300f, 900f, Velocity.Zero, 24f, 850f))
    }

    @Test
    fun aFlingMustBeFastRightwardAndTravelFarEnough() {
        assertTrue(shouldFinishChatSwipe(30f, 900f, Velocity(950f, 450f), 24f, 850f))
        assertFalse(shouldFinishChatSwipe(30f, 900f, Velocity(950f, 980f), 24f, 850f))
        assertFalse(shouldFinishChatSwipe(30f, 900f, Velocity(-950f, 0f), 24f, 850f))
        assertFalse(shouldFinishChatSwipe(20f, 900f, Velocity(950f, 0f), 24f, 850f))
    }
}
