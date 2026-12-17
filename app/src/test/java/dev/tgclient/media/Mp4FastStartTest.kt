package dev.tgclient.media

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Mp4FastStartTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun relocatesBothOffsetWidthsAndKeepsOtherBoxesInOrder() {
        val ftyp = box("ftyp", "isom".toByteArray())
        val free = box("free", byteArrayOf(9))
        val firstMdat = box("mdat", byteArrayOf(11, 12, 13))
        val secondMdat = box("mdat", byteArrayOf(21, 22, 23))
        val firstChunk = (ftyp.size + free.size + 8).toLong()
        val secondChunk = firstChunk + firstMdat.size + movie(offsets(false, 0), offsets(true, 0, 0)).size
        val moov = movie(offsets(false, firstChunk), offsets(true, firstChunk + 1, secondChunk))
        val source = folder.newFile().apply { writeBytes(ftyp + free + firstMdat + moov + secondMdat) }
        val destination = folder.newFile()

        assertTrue(rewriteMp4FastStart(source, destination::outputStream))

        val rewrittenMoov = movie(offsets(false, firstChunk + moov.size), offsets(true, firstChunk + 1 + moov.size, secondChunk))
        assertArrayEquals(ftyp + rewrittenMoov + free + firstMdat + secondMdat, destination.readBytes())
        assertArrayEquals(ftyp + free + firstMdat + moov + secondMdat, source.readBytes())
    }

    @Test
    fun leavesAnAlreadyFastStartFileUntouched() {
        val ftyp = box("ftyp", "isom".toByteArray())
        val chunk = (ftyp.size + movie(offsets(false, 0)).size + 8).toLong()
        val content = ftyp + movie(offsets(false, chunk)) + box("mdat", byteArrayOf(1))
        val source = folder.newFile().apply { writeBytes(content) }

        assertFalse(rewriteMp4FastStart(source) { error("Opened output for a fast-start file") })
        assertArrayEquals(content, source.readBytes())
    }

    @Test
    fun widensOnlyOverflowingTablesIncludingAnOverflowCausedByAnEarlierUpgrade() {
        val ftyp = box("ftyp", "isom".toByteArray())
        val maxStcoOffset = 0xffff_ffffL
        val firstChunk = maxStcoOffset - 10
        val smallChunk = ftyp.size + 16L
        val originalMoovSize = movie(offsets(false, 0), offsets(false, 0), offsets(false, 0)).size
        val secondChunk = maxStcoOffset - originalMoovSize - 2
        val moov = movie(offsets(false, firstChunk), offsets(false, secondChunk), offsets(false, smallChunk))
        val moovStart = maxStcoOffset + 32
        val source = folder.newFile()
        RandomAccessFile(source, "rw").use {
            it.write(ftyp)
            it.writeInt(1)
            it.writeBytes("mdat")
            it.writeLong(moovStart - ftyp.size)
            it.seek(moovStart)
            it.write(moov)
        }
        val grownSize = moov.size + 8
        val expectedPrefix = ftyp + movie(
            offsets(true, firstChunk + grownSize),
            offsets(true, secondChunk + grownSize),
            offsets(false, smallChunk + grownSize)
        )
        val captured = ByteArrayOutputStream()
        val prefixOnly = object : OutputStream() {
            override fun write(value: Int) = error("Expected buffered writes")

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                val remaining = expectedPrefix.size - captured.size()
                if (remaining == 0) return
                captured.write(bytes, offset, minOf(length, remaining))
                // Stop after inspecting the rewritten moov, before copying the sparse media payload.
                if (captured.size() == expectedPrefix.size) throw PrefixCaptured()
            }
        }

        assertThrows(PrefixCaptured::class.java) { rewriteMp4FastStart(source) { prefixOnly } }
        assertArrayEquals(expectedPrefix, captured.toByteArray())
    }

    private class PrefixCaptured : IOException()

    private fun movie(vararg tables: ByteArray): ByteArray = box("moov", *tables.map {
        box("trak", box("mdia", box("minf", box("stbl", it))))
    }.toTypedArray())

    private fun offsets(wide: Boolean, vararg entries: Long): ByteArray =
        box(if (wide) "co64" else "stco", bytes {
            writeInt(0)
            writeInt(entries.size)
            for (entry in entries) {
                if (wide) writeLong(entry) else writeInt(entry.toInt())
            }
        })

    private fun box(type: String, vararg parts: ByteArray): ByteArray = bytes {
        writeInt(8 + parts.sumOf { it.size })
        writeBytes(type)
        for (part in parts) write(part)
    }

    private fun bytes(write: DataOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use(write)
        return bytes.toByteArray()
    }
}
