package dev.tgclient.messages

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.ChatRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NextChannelPullTest {
    private var ticks = 0
    private var opens = 0
    private val channel = ChatRow(
        id = 1L, title = "News", preview = "", time = "", avatar = ChatAvatar(null, "N", 0),
        unread = null, muted = false, pinned = false, draft = false, archived = false
    )
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(Dispatchers.Unconfined + frames)
    private val pull = NextChannelPull(192f, scope, { true }, { channel }, { ticks++ }, { opens++ })

    @After
    fun cancelAnimations() {
        scope.cancel()
    }

    @Test
    fun onlyAFullPullOpensOnRelease() = runBlocking {
        pull.begin()
        drag(96f)
        pull.onPreFling(Velocity(0f, -3000f))
        pull.release()
        assertEquals(0, ticks)
        assertEquals(0, opens)

        pull.begin()
        drag(96f)
        assertEquals(0, ticks)
        drag(96f)
        pull.onPreFling(Velocity.Zero)
        assertEquals(96f, pull.revealOffset)
        pull.onPreScroll(Offset(0f, 20f), NestedScrollSource.UserInput)
        drag(20f)
        assertEquals(1, ticks)
        assertEquals(0, opens)
        pull.release()
        assertEquals(1, opens)
    }

    @Test
    fun reversingUnderTheThresholdOrCancellingDisarmsThePull() {
        pull.begin()
        drag(200f)
        pull.onPreScroll(Offset(0f, 20f), NestedScrollSource.UserInput)
        pull.release()
        assertEquals(0, opens)
        finishReturn()

        pull.begin()
        drag(200f)
        pull.cancel()
        pull.begin()
        pull.release()
        assertEquals(0, opens)
    }

    @Test
    fun footerFollowsAResistedPullAndReturnsWithItsTarget() {
        pull.begin()
        drag(96f)
        assertEquals(60f, pull.revealOffset)
        pull.release()
        assertEquals(60f, pull.revealOffset)
        assertEquals(channel, pull.target)

        frames.sendFrame(0)
        frames.sendFrame(100_000_000)
        assertTrue(pull.revealOffset in 0f..<60f)
        assertTrue(pull.visible)
        frames.sendFrame(1_000_000_000)
        assertEquals(0f, pull.revealOffset)
        assertFalse(pull.visible)
    }

    private fun finishReturn() {
        frames.sendFrame(0)
        frames.sendFrame(1_000_000_000)
    }

    private fun drag(distance: Float) {
        pull.onPostScroll(Offset.Zero, Offset(0f, -distance), NestedScrollSource.UserInput)
    }
}
