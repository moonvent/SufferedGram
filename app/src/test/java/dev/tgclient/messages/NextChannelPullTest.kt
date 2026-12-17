package dev.tgclient.messages

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.ChatRow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class NextChannelPullTest {
    private var ticks = 0
    private var opens = 0
    private val channel = ChatRow(
        id = 1L, title = "News", preview = "", time = "", avatar = ChatAvatar(null, "N", 0),
        unread = null, muted = false, pinned = false, draft = false, archived = false
    )
    private val pull = NextChannelPull(192f, { true }, { channel }, { ticks++ }, { opens++ })

    @Test
    fun onlyAFullPullOpensOnRelease() = runBlocking {
        pull.begin()
        drag(96f)
        pull.onPreFling(Velocity(0f, -3000f))
        pull.release()
        assertEquals(0, ticks)
        assertEquals(0, opens)

        pull.begin()
        drag(200f)
        pull.onPreFling(Velocity.Zero)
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

        pull.begin()
        drag(200f)
        pull.reset()
        pull.release()
        assertEquals(0, opens)
    }

    private fun drag(distance: Float) {
        pull.onPostScroll(Offset.Zero, Offset(0f, -distance), NestedScrollSource.UserInput)
    }
}
