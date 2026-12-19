package dev.tgclient.files

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OriginalFileStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val released = mutableListOf<String>()
    private val first = OriginalFile("content://provider/one", 10)
    private val second = OriginalFile("content://provider/two", 20)

    private fun store(limit: Int = 2) = OriginalFileStore(
        folder.root, { it != "content://provider/temporary" }, released::add, limit
    )

    @Test
    fun publishesOnlyAfterSendAndSurvivesRestart() {
        val store = store()
        store.stage("slot", "upload", first)
        assertNull(store.lookup("slot", "remote"))

        val reopened = store()
        reopened.finish("slot", "upload", "remote")
        assertEquals(first, store().lookup("slot", "remote"))
        assertNull(store().lookup("slot_a2", "remote"))
        assertEquals(emptyList<String>(), released)
    }

    @Test
    fun evictsOldestAndReleasesOnlyUnsharedGrants() {
        val store = store()
        store.stage("slot_a2", "other", first)
        store.finish("slot_a2", "other", "other-id")
        store.stage("slot", "one", first)
        store.finish("slot", "one", "first")
        store.stage("slot", "two", second)
        store.finish("slot", "two", "second")
        store.stage("slot", "three", second)
        store.finish("slot", "three", "third")

        assertNull(store.lookup("slot", "first"))
        assertEquals(second, store.lookup("slot", "second"))
        assertEquals(second, store.lookup("slot", "third"))
        assertEquals(emptyList<String>(), released)

        store.wipe("slot_a2")
        assertEquals(listOf(first.uri), released)
        store.wipe("slot")
        assertEquals(listOf(first.uri, second.uri), released)
        assertNull(store().lookup("slot", "third"))
    }

    @Test
    fun releasesAnEvictedGrantWhenNoSendStillReferencesIt() {
        val store = store(limit = 1)
        store.stage("slot", "one", first)
        store.finish("slot", "one", "first")
        store.stage("slot", "two", second)
        store.finish("slot", "two", "second")
        assertNull(store.lookup("slot", "first"))
        assertEquals(second, store.lookup("slot", "second"))
        assertEquals(listOf(first.uri), released)
    }

    @Test
    fun dropsAbandonedAndInvalidSourcesAndIgnoresTemporaryGrants() {
        val store = store()
        store.stage("slot", "abandoned", first)
        store.prunePending("slot", emptySet())
        store.stage("slot", "upload", second)
        store.finish("slot", "upload", "remote")
        assertEquals(second.uri, store.resolve("slot", "remote") { second.size })
        assertNull(store.resolve("slot", "remote") { second.size + 1 })
        assertNull(store.lookup("slot", "remote"))

        store.stage("slot", "temporary", OriginalFile("content://provider/temporary", 30))
        store.finish("slot", "temporary", "temporary-id")
        assertNull(store.lookup("slot", "temporary-id"))
        assertEquals(listOf(first.uri, second.uri), released)
    }

    @Test
    fun keepsPublishedOriginalWhenAnotherSendFailsThenReleasesItOnReplacement() {
        val store = store()
        store.stage("slot", "sent", first)
        store.finish("slot", "sent", "remote")
        store.stage("slot", "cancelled", first)
        store.finish("slot", "cancelled", null)

        assertEquals(first, store.lookup("slot", "remote"))
        assertEquals(emptyList<String>(), released)

        store.stage("slot", "replacement", second)
        store.finish("slot", "replacement", "remote")
        assertEquals(second, store.lookup("slot", "remote"))
        assertEquals(listOf(first.uri), released)
    }

    @Test
    fun prefersLocalThenOriginalThenAllowsDownload() = runBlocking {
        assertEquals("/cache/file", preferredMediaSource({ "/cache/file" }) { error("Original checked") })
        val store = store()
        store.stage("slot", "upload", first)
        store.finish("slot", "upload", "remote")
        assertEquals(first.uri, preferredMediaSource({ null }) { store.resolve("slot", "remote") { first.size } })
        val source = preferredMediaSource({ null }) { store.resolve("slot", "remote") { null } } ?: "download"
        assertEquals("download", source)
        assertEquals(listOf(first.uri), released)

        var local: String? = null
        assertEquals("/cache/finished", preferredMediaSource({ local }) {
            local = "/cache/finished"
            null
        })
    }
}
