package dev.tgclient.messages

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.ChatFolderPage
import dev.tgclient.chats.ChatListId
import dev.tgclient.chats.ChatListState
import dev.tgclient.chats.ChatRow
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NextChannelPullTest {
    private var ticks = 0
    private val opens = mutableListOf<Long>()
    private val releases = mutableListOf<String>()
    private var eligible = true
    private var atEnd = true
    private val channel = ChatRow(
        id = 1L, title = "News", preview = "", time = "", avatar = ChatAvatar(null, "N", 0),
        unread = null, muted = false, pinned = false, draft = false, archived = false, unreadChannel = true
    )
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(Dispatchers.Unconfined + frames)
    private val lists = MutableStateFlow(ChatListState())
    private val pull = NextChannelPull(
        192f, scope, lists, chatId = 2L,
        canPull = { eligible }, atEnd = { atEnd }, tick = { ticks++ },
        open = { opens += it.id }, log = { releases += it }
    )

    init {
        publish(channel)
    }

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
        assertTrue(opens.isEmpty())

        pull.begin()
        drag(96f)
        assertEquals(0, ticks)
        drag(96f)
        pull.onPreFling(Velocity.Zero)
        assertEquals(96f, pull.revealOffset)
        pull.onPreScroll(Offset(0f, 20f), NestedScrollSource.UserInput)
        drag(20f)
        assertEquals(1, ticks)
        assertTrue(opens.isEmpty())
        pull.release()
        assertEquals(listOf(channel.id), opens)
    }

    @Test
    fun reversingUnderTheThresholdOrCancellingDisarmsThePull() {
        pull.begin()
        drag(200f)
        pull.onPreScroll(Offset(0f, 20f), NestedScrollSource.UserInput)
        pull.release()
        assertTrue(opens.isEmpty())
        finishReturn()

        pull.begin()
        drag(200f)
        pull.cancel()
        pull.begin()
        pull.release()
        assertTrue(opens.isEmpty())
    }

    @Test
    fun footerFollowsAResistedPullAndReturnsWithItsTarget() {
        pull.begin()
        drag(96f)
        assertEquals(60f, pull.revealOffset)
        pull.release()
        assertEquals(60f, pull.revealOffset)
        assertEquals(NextChannelTarget.Ready(channel), pull.target)

        frames.sendFrame(0)
        frames.sendFrame(100_000_000)
        assertTrue(pull.revealOffset in 0f..<60f)
        assertTrue(pull.visible)
        frames.sendFrame(1_000_000_000)
        assertEquals(0f, pull.revealOffset)
        assertFalse(pull.visible)
    }

    @Test
    fun fullPullWaitsForTheCurrentFolderAndASecondTouchCancelsTheWait() {
        publish(loading = true)
        pull.begin()
        drag(192f)
        assertEquals(NextChannelTarget.Unavailable.Loading, pull.target)
        pull.release()
        assertTrue(opens.isEmpty())
        assertEquals(0, ticks)
        assertEquals("Waiting for folder", releases.last())
        publish(channel)
        assertEquals(listOf(channel.id), opens)

        publish(loading = true)
        pull.begin()
        drag(192f)
        pull.release()
        pull.begin()
        publish(channel)
        pull.release()
        assertEquals(listOf(channel.id), opens)
    }

    @Test
    fun releaseUsesTheLatestUnreadChannelsInTheSameFolder() {
        val replacement = channel.copy(id = 3, title = "Other")
        pull.begin()
        drag(192f)
        publish(channel.copy(unreadChannel = false), replacement)
        pull.release()
        assertEquals(listOf(replacement.id), opens)
        assertEquals(1, ticks)

        pull.begin()
        drag(192f)
        publish(channel, folder = ChatListId.Archive)
        pull.release()
        assertEquals(listOf(replacement.id), opens)
        assertEquals("Folder changed", releases.last())
    }

    @Test
    fun noUnreadChannelNeverArmsOrOpens() {
        publish(channel.copy(id = 2), channel.copy(unreadChannel = false))
        pull.begin()
        drag(192f)
        assertEquals(NextChannelTarget.Unavailable.Empty, pull.target)
        pull.release()
        assertEquals(0, ticks)
        assertTrue(opens.isEmpty())
        assertEquals("No more unread channels", releases.last())
    }

    @Test
    fun flingDoesNotArmAndNewRowsDoNotDisarmAnActiveDrag() = runBlocking {
        pull.begin()
        pull.onPostScroll(Offset.Zero, Offset(0f, -300f), NestedScrollSource.SideEffect)
        pull.release()
        assertEquals(0, ticks)
        assertTrue(opens.isEmpty())

        pull.begin()
        atEnd = false
        drag(300f)
        assertFalse(pull.visible)
        atEnd = true
        drag(100f)
        atEnd = false
        pull.onPreScroll(Offset(0f, -92f), NestedScrollSource.UserInput)
        pull.release()
        assertEquals(Velocity(0f, -3000f), pull.onPreFling(Velocity(0f, -3000f)))
        assertEquals(listOf(channel.id), opens)
    }

    @Test
    fun leavingTheEligibleFeedDisarmsAFullPull() {
        pull.begin()
        drag(192f)
        eligible = false
        pull.release()
        assertTrue(opens.isEmpty())
        assertEquals("Feed unavailable", releases.last())
    }

    private fun publish(
        vararg rows: ChatRow,
        loading: Boolean = false,
        folder: ChatListId = ChatListId.Main
    ) {
        lists.value = ChatListState(
            selected = folder,
            pages = persistentMapOf(folder to ChatFolderPage(rows = persistentListOf(*rows), loading = loading))
        )
    }

    private fun finishReturn() {
        frames.sendFrame(0)
        frames.sendFrame(1_000_000_000)
    }

    private fun drag(distance: Float) {
        val delta = Offset(0f, -distance)
        val consumed = pull.onPreScroll(delta, NestedScrollSource.UserInput)
        pull.onPostScroll(consumed, delta - consumed, NestedScrollSource.UserInput)
    }
}
