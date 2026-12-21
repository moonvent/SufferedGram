package dev.tgclient.files

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking

@OptIn(UnstableApi::class)
internal class TdVideoDataSource(
    private val files: FileRepository,
    private val fileId: Int,
    private val fileSize: Long
) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var position = 0L
    private var end = 0L
    private val chunk = ByteArray(512 * 1024)
    private var chunkStart = -1L
    private var chunkLength = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        position = dataSpec.position
        if (position > fileSize) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        val available = fileSize - position
        val length = if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else minOf(dataSpec.length, available)
        end = position + length
        uri = dataSpec.uri
        transferStarted(dataSpec)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= end) return C.RESULT_END_OF_INPUT
        if (position < chunkStart || position >= chunkStart + chunkLength) {
            // Fetch the container header and the first samples before reading ahead.
            val capacity = if (position == 0L) 128 * 1024 else chunk.size
            val size = minOf(end - position, capacity.toLong()).toInt()
            readChunk(size)
            chunkStart = position
            chunkLength = size
        }
        val start = (position - chunkStart).toInt()
        val count = minOf(length, chunkLength - start, (end - position).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        chunk.copyInto(buffer, offset, start, start + count)
        position += count
        bytesTransferred(count)
        return count
    }

    private fun readChunk(size: Int) {
        try {
            val path = runBlocking { files.streamRangePath(fileId, position, size) }
            try {
                RandomAccessFile(path, "r").use { file ->
                    file.seek(position)
                    file.readFully(chunk, 0, size)
                }
            } catch (_: IOException) {
                // TDLib can rename its partial file when the download finishes.
                val bytes = runBlocking { files.readStreamRange(fileId, position, size) }
                if (bytes.size != size) throw IOException("Incomplete video range")
                bytes.copyInto(chunk)
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Video loading interrupted").apply { initCause(error) }
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (uri != null) {
            uri = null
            transferEnded()
        }
    }
}
