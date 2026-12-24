package dev.tgclient.chats

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFoldersTest {
    private val name = TdApi.FormattedText("Work", emptyArray())

    @Test
    fun nothingIsLostBetweenLoadingAndSaving() {
        val draft = FolderDraft(name, false, "Work", 3, true, listOf(1), listOf(2, 3), listOf(4), FolderFilter.entries.toSet())
        val loaded = FolderDraft.from(draft.toTd())
        assertEquals("Work", loaded.name.text)
        assertTrue(draft == loaded.copy(name = name))
    }

    @Test
    fun choosingChatsKeepsPinsAndClearsExclusions() {
        val draft = FolderDraft(name, pinned = listOf(1, 2), included = listOf(3), excluded = listOf(4, 5))
        val next = draft.withChats(listOf(4, 2, 3))
        assertEquals(listOf(2L), next.pinned)
        assertEquals(listOf(4L, 3L), next.included)
        assertEquals(listOf(5L), next.excluded)
        assertEquals(listOf(1L, 2L, 3L, 9L), draft.plus(listOf(3, 9)).chats)
    }

    @Test
    fun aFolderThatFillsItselfExcludesWhatIsTakenOut() {
        val plain = FolderDraft(name, included = listOf(1, 2))
        assertEquals(emptyList<Long>(), plain.minus(listOf(1)).excluded)
        val byType = plain.with(FolderFilter.Groups, true)
        assertEquals(listOf(1L), byType.minus(listOf(1)).excluded)
        assertEquals(listOf(2L), byType.minus(listOf(1)).chats)
    }

    @Test
    fun aFolderNeedsANameAndContent() {
        assertFalse(FolderDraft(name).valid)
        assertFalse(FolderDraft(name).with(FolderFilter.NoMuted, true).valid)
        assertTrue(FolderDraft(name).with(FolderFilter.Bots, true).valid)
        val filled = FolderDraft(name, included = listOf(1))
        assertTrue(filled.valid)
        assertFalse(filled.named("  ").valid)
        assertTrue(filled.named("👍".repeat(FolderNameLimit)).valid)
        assertFalse(filled.named("a".repeat(FolderNameLimit + 1)).valid)
    }
}
