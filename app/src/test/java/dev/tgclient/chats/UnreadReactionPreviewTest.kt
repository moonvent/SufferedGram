package dev.tgclient.chats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnreadReactionPreviewTest {
    @Test
    fun badgeNeedsPositiveReactionCount() {
        assertFalse(hasUnreadReactions(-1))
        assertFalse(hasUnreadReactions(0))
        assertTrue(hasUnreadReactions(1))
    }

    @Test
    fun choosesKnownNewerReactionWithNoDraft() {
        val preview = "Alex reacted to: Hello"
        assertEquals(preview, unreadReactionPreview(1, 2001L, 2, hasDraft = false, preview))
        assertNull(unreadReactionPreview(0, 2001L, 2, hasDraft = false, preview))
        assertNull(unreadReactionPreview(1, null, 2, hasDraft = false, preview))
        assertNull(unreadReactionPreview(1, 2000L, 2, hasDraft = false, preview))
        assertNull(unreadReactionPreview(1, 1999L, 2, hasDraft = false, preview))
        assertNull(unreadReactionPreview(1, 2001L, 2, hasDraft = true, preview))
        assertNull(unreadReactionPreview(1, 2001L, 2, hasDraft = false, preview = null))
    }
}
