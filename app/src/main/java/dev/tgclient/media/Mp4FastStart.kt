package dev.tgclient.media

import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

private const val UINT32_MAX = 0xffff_ffffL
private const val COPY_BUFFER_SIZE = 128 * 1024

// Returns false without opening the output if the movie metadata is already before the media.
internal fun rewriteMp4FastStart(source: File, openOutput: () -> OutputStream): Boolean =
    RandomAccessFile(source, "r").use { input ->
        val length = input.length()
        var fileType: Mp4Box? = null
        var moov: Mp4Box? = null
        var firstMdat: Mp4Box? = null
        var hasSegmentIndex = false
        var position = 0L
        while (position < length) {
            val box = input.readBox(position, length)
            when (box.type) {
                "ftyp" -> if (fileType == null) fileType = box
                "moov" -> {
                    checkMp4(moov == null)
                    moov = box
                }
                "mdat" -> if (firstMdat == null) firstMdat = box
                "moof", "sidx" -> hasSegmentIndex = true
            }
            position = box.end
        }

        val movie = moov ?: throw IOException("MP4 has no movie metadata")
        val mediaStart = firstMdat?.start ?: throw IOException("MP4 has no media data")
        if (movie.start < mediaStart) return@use false
        // Fragment and segment indexes use additional offset schemes.
        checkMp4(!hasSegmentIndex)
        val insertion = fileType?.end?.takeIf { it <= mediaStart } ?: 0L

        val bytes = ByteArray(COPY_BUFFER_SIZE)
        val root = input.readMovieBox(movie, 0)
        val tables = root.chunkTables().filter { it.box.type == "stco" }.toList()
        var relocatedSize: Long
        do {
            relocatedSize = root.outputSize
            val offsets = ChunkOffsets(insertion, movie, relocatedSize)
            var grew = false
            if (length > UINT32_MAX - relocatedSize) {
                for (table in tables) {
                    if (!table.wide && input.needsWideOffsets(table, offsets, bytes)) {
                        table.wide = true
                        grew = true
                    }
                }
            }
        } while (grew)

        val offsets = ChunkOffsets(insertion, movie, relocatedSize)
        DataOutputStream(openOutput().buffered(COPY_BUFFER_SIZE)).use { output ->
            input.copyRange(output, 0, insertion, bytes)
            input.writeMovieBox(output, root, offsets, bytes)
            input.copyRange(output, insertion, movie.start, bytes)
            input.copyRange(output, movie.end, length, bytes)
        }
        true
    }

private data class Mp4Box(val start: Long, val end: Long, val type: String, val headerSize: Int) {
    val bodyStart get() = start + headerSize
    val size get() = end - start
    val bodySize get() = end - bodyStart
}

private fun RandomAccessFile.readBox(start: Long, limit: Long): Mp4Box {
    checkMp4(limit - start >= 8)
    seek(start)
    val size32 = readInt().toLong() and UINT32_MAX
    val type = ByteArray(4).also(::readFully).toString(Charsets.ISO_8859_1)
    val headerSize = if (size32 == 1L) 16 else 8
    val size = when (size32) {
        0L -> limit - start
        1L -> {
            checkMp4(limit - start >= headerSize)
            readLong()
        }
        else -> size32
    }
    checkMp4(size in headerSize.toLong()..(limit - start))
    return Mp4Box(start, start + size, type, headerSize)
}

private class MovieBox(
    val box: Mp4Box,
    val children: List<MovieBox>? = null,
    val count: Long = 0,
    val entrySize: Int = 0
) {
    var wide = box.type == "co64"

    val outputBodySize: Long
        get() = children?.sumOf { it.outputSize }
            ?: box.bodySize + if (wide && entrySize == 4) count * 4 else 0
    val outputHeaderSize: Int
        get() = if (box.headerSize == 16 || outputBodySize > UINT32_MAX - 8) 16 else 8
    val outputSize: Long
        get() = if (children == null && entrySize == 0) box.size else outputBodySize + outputHeaderSize

    fun chunkTables(): Sequence<MovieBox> = when {
        children != null -> children.asSequence().flatMap { it.chunkTables() }
        entrySize != 0 -> sequenceOf(this)
        else -> emptySequence()
    }
}

private val MOVIE_CONTAINERS = listOf("moov", "trak", "mdia", "minf", "stbl")

private fun RandomAccessFile.readMovieBox(box: Mp4Box, depth: Int): MovieBox {
    val container = MOVIE_CONTAINERS.getOrNull(depth)
    if (box.type == container) return MovieBox(box, buildList {
        var position = box.bodyStart
        while (position < box.end) {
            val child = readBox(position, box.end)
            if (depth == 0 && child.type == "cmov") throw IOException("Compressed MP4 movie metadata is unsupported")
            add(readMovieBox(child, depth + 1))
            position = child.end
        }
    })
    if (container == null && (box.type == "stco" || box.type == "co64")) {
        checkMp4(box.bodySize >= 8)
        seek(box.bodyStart + 4)
        val count = readInt().toLong() and UINT32_MAX
        val entrySize = if (box.type == "co64") 8 else 4
        checkMp4(count * entrySize <= box.bodySize - 8)
        return MovieBox(box, count = count, entrySize = entrySize)
    }
    return MovieBox(box)
}

private class ChunkOffsets(val insertion: Long, val originalMovie: Mp4Box, val relocatedSize: Long) {
    fun relocate(offset: Long): Long {
        checkMp4(offset >= 0)
        return when {
            offset < insertion -> offset
            offset < originalMovie.start -> Math.addExact(offset, relocatedSize)
            // Media after the old moov only moves by the amount that moov grew.
            offset >= originalMovie.end -> Math.addExact(offset, relocatedSize - originalMovie.size)
            else -> throw IOException("MP4 chunk points into movie metadata")
        }
    }
}

private fun RandomAccessFile.needsWideOffsets(table: MovieBox, offsets: ChunkOffsets, bytes: ByteArray): Boolean {
    forEachChunkOffset(table, bytes) { offset ->
        if (offsets.relocate(offset) > UINT32_MAX) return true
    }
    return false
}

private inline fun RandomAccessFile.forEachChunkOffset(table: MovieBox, bytes: ByteArray, action: (Long) -> Unit) {
    seek(table.box.bodyStart + 8)
    val buffer = ByteBuffer.wrap(bytes)
    var remaining = table.count
    while (remaining > 0) {
        val count = minOf(remaining, (bytes.size / table.entrySize).toLong()).toInt()
        readFully(bytes, 0, count * table.entrySize)
        buffer.clear()
        repeat(count) {
            action(if (table.entrySize == 4) buffer.int.toLong() and UINT32_MAX else buffer.long)
        }
        remaining -= count
    }
}

private fun RandomAccessFile.writeMovieBox(
    output: DataOutputStream, movie: MovieBox, offsets: ChunkOffsets, bytes: ByteArray
) {
    val box = movie.box
    if (movie.children == null && movie.entrySize == 0) {
        copyRange(output, box.start, box.end, bytes)
        return
    }

    val extended = movie.outputHeaderSize == 16
    output.writeInt(if (extended) 1 else movie.outputSize.toInt())
    output.writeBytes(if (movie.wide) "co64" else box.type)
    if (extended) output.writeLong(movie.outputSize)

    val children = movie.children
    if (children != null) {
        for (child in children) writeMovieBox(output, child, offsets, bytes)
    } else {
        copyRange(output, box.bodyStart, box.bodyStart + 8, bytes)
        forEachChunkOffset(movie, bytes) { offset ->
            val relocated = offsets.relocate(offset)
            if (movie.wide) output.writeLong(relocated) else {
                checkMp4(relocated <= UINT32_MAX)
                output.writeInt(relocated.toInt())
            }
        }
        copyRange(output, box.bodyStart + 8 + movie.count * movie.entrySize, box.end, bytes)
    }
}

private fun RandomAccessFile.copyRange(output: OutputStream, start: Long, end: Long, bytes: ByteArray) {
    seek(start)
    var remaining = end - start
    while (remaining > 0) {
        val size = minOf(remaining, bytes.size.toLong()).toInt()
        readFully(bytes, 0, size)
        output.write(bytes, 0, size)
        remaining -= size
    }
}

private fun checkMp4(valid: Boolean) {
    if (!valid) throw IOException("Invalid or unsupported MP4 structure")
}
