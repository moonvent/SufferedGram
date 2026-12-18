package dev.tgclient.archive

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveEncryptionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun archiveIsReplacedOnlyWhenAllTableCountsMatch() {
        val source = folder.newFile("archive.db").apply { writeText("original rows") }
        val candidate = folder.newFile("archive.db.encrypting").apply { writeText("encrypted export") }
        val counts = mapOf("messages" to 10L, "versions" to 4L, "empty" to 0L)
        val replace = { candidate.copyTo(source, overwrite = true); Unit }
        for (different in listOf(
            counts + ("versions" to 3L),
            counts - "empty",
            counts + ("unexpected" to 0L)
        )) {
            assertThrows(IOException::class.java) { publishVerifiedArchive(counts, different, replace) }
            assertEquals("original rows", source.readText())
        }
        publishVerifiedArchive(counts, counts, replace)
        assertEquals("encrypted export", source.readText())
    }

    @Test
    fun recognizesPlainHeaderWithoutTreatingMissingOrTruncatedFilesAsPlain() {
        val source = folder.newFile("archive.db")
        assertFalse(File(source.parentFile, "missing.db").hasPlainHeader())
        source.writeText("SQLite format")
        assertFalse(source.hasPlainHeader())
        source.writeText("SQLite format 3\u0000data")
        assertTrue(source.hasPlainHeader())
    }
}
