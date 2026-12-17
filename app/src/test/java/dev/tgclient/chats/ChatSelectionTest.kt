package dev.tgclient.chats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
