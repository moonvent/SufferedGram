package dev.tgclient.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewTest {
    private val a = WhatsNewItem(1, 11, 21)
    private val b = WhatsNewItem(2, 12, 22)
    private val c = WhatsNewItem(3, 13, 23)
    private val notes = listOf(ReleaseNotes(3, listOf(c)), ReleaseNotes(2, listOf(b)), ReleaseNotes(1, listOf(a)))

    @Test
    fun freshInstallShowsNothing() {
        assertTrue(pendingNotes(seen = null, updated = false, notes = notes).isEmpty())
    }

    @Test
    fun updateFromBeforeTheScreenShowsOnlyTheNewestNotes() {
        assertEquals(listOf(c), pendingNotes(seen = null, updated = true, notes = notes))
    }

    @Test
    fun showsEveryReleaseSinceTheLastSeenNewestFirst() {
        assertEquals(listOf(c, b), pendingNotes(seen = 1, updated = true, notes = notes))
        assertEquals(listOf(c, b), pendingNotes(seen = 1, updated = false, notes = notes))
    }

    @Test
    fun nothingOnceTheNewestWasSeen() {
        assertTrue(pendingNotes(seen = 3, updated = true, notes = notes).isEmpty())
    }

    @Test
    fun shippedNotesHaveGrowingUniqueIds() {
        val ids = releaseNotes.map { it.id }
        assertEquals(ids.sortedDescending(), ids)
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(releaseNotes.all { it.items.isNotEmpty() })
    }
}
