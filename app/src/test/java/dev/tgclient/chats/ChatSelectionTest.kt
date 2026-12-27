package dev.tgclient.chats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSelectionTest {
    private val chat = ChatRow(1, "", "", "", ChatAvatar(null, "", 0), null, false, false, false, false)
    private val unreadMutedArchivedPin = chat.copy(id = 2, unread = "1", muted = true, pinned = true, archived = true)

    @Test
    fun mixedSelectionReadsUnreadChatsAndOffersMutePinAndArchive() {
        val selection = ChatSelection(listOf(chat, unreadMutedArchivedPin))
        assertEquals(2, selection.count)
        assertFalse(selection.allMuted)
        assertEquals(ChatAction.MarkRead, selection.readAction)
        assertEquals(ChatAction.Pin, selection.pinAction)
        assertEquals(ChatAction.Archive, selection.archiveAction)
    }

    @Test
    fun readMutedArchivedPinsCanBeMarkedUnreadUnmutedUnpinnedAndUnarchived() {
        val selection = ChatSelection(listOf(unreadMutedArchivedPin.copy(unread = null)))
        assertTrue(selection.allMuted)
        assertEquals(ChatAction.MarkUnread, selection.readAction)
        assertEquals(ChatAction.Unpin, selection.pinAction)
        assertEquals(ChatAction.Unarchive, selection.archiveAction)
    }

    @Test
    fun onlyPeopleCanBeBlocked() {
        val saved = chat.copy(id = 3, avatar = chat.avatar.copy(saved = true))
        assertEquals(ChatAction.Block, ChatSelection(listOf(chat, chat.copy(id = 4, blocked = true))).blockAction)
        assertEquals(ChatAction.Unblock, ChatSelection(listOf(chat.copy(blocked = true))).blockAction)
        assertNull(ChatSelection(listOf(chat, chat.copy(id = 5, leavable = true))).blockAction)
        assertNull(ChatSelection(listOf(saved)).blockAction)
    }

    @Test
    fun removalAsksBeforeDeletingForOthersAndBlocksBeforeItDeletes() {
        val person = chat.copy(deletableForAll = true)
        val group = chat.copy(id = 6, leavable = true)
        val delete = ChatRemoval(ChatSelection(listOf(person, group)), ChatAction.Delete)
        assertTrue(delete.leavesSome)
        assertFalse(delete.leaving)
        assertEquals(listOf(ChatAction.Delete), delete.actions(option = false))
        assertEquals(listOf(ChatAction.DeleteForAll), delete.actions(option = true))
        val leave = ChatRemoval(ChatSelection(listOf(group)), ChatAction.Delete)
        assertTrue(leave.leaving)
        assertEquals(listOf(ChatAction.Delete), leave.actions(option = true))
        val block = ChatRemoval(ChatSelection(listOf(person)), ChatAction.Block)
        assertEquals(listOf(ChatAction.Block), block.actions(option = false))
        assertEquals(listOf(ChatAction.Block, ChatAction.Delete), block.actions(option = true))
    }
}
