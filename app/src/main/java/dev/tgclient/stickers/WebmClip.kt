package dev.tgclient.stickers

import java.io.File
import java.io.IOException

/** One frame of a video sticker: the VP9 picture and, for a transparent one, a second VP9 picture with its alpha. */
internal class WebmFrame(val timeMs: Long, val color: ByteArray, val alpha: ByteArray?)

internal class WebmClip(val width: Int, val height: Int, val frames: List<WebmFrame>, val durationMs: Long) {
    val transparent get() = frames.any { it.alpha != null }
}

/** Reads the video of a small WEBM file. Media3 and the platform extractor both drop the alpha layer. */
internal fun readWebm(file: File): WebmClip? = try {
    // Telegram caps video stickers at 256 KB. Anything far larger is not one.
    if (file.length() > 4L * 1024 * 1024) null else parseWebm(file.readBytes())
} catch (_: IOException) {
    null
}

internal fun parseWebm(data: ByteArray): WebmClip? = try {
    WebmParser(data).parse()
} catch (_: IndexOutOfBoundsException) {
    null
}

private class WebmParser(private val data: ByteArray) {
    private var width = 0
    private var height = 0
    private var track = -1L
    private var vp9 = false
    private var scaleNs = 1_000_000L
    private var duration = 0.0
    private val frames = mutableListOf<WebmFrame>()

    fun parse(): WebmClip? {
        elements(0, data.size) { id, start, end -> if (id == SEGMENT) segment(start, end) }
        if (!vp9 || width <= 0 || height <= 0 || frames.isEmpty()) return null
        frames.sortBy(WebmFrame::timeMs)
        val step = if (frames.size > 1) (frames.last().timeMs - frames.first().timeMs) / (frames.size - 1) else 33L
        val declared = (duration * scaleNs / 1_000_000.0).toLong()
        return WebmClip(width, height, frames, maxOf(declared, frames.last().timeMs + step.coerceAtLeast(1L)))
    }

    private fun segment(start: Int, end: Int) = elements(start, end) { id, from, to ->
        when (id) {
            INFO -> elements(from, to) { child, a, b ->
                if (child == TIMESTAMP_SCALE) scaleNs = number(a, b).coerceAtLeast(1L)
                else if (child == DURATION) duration = float(a, b)
            }
            TRACKS -> elements(from, to) { child, a, b -> if (child == TRACK_ENTRY) trackEntry(a, b) }
            CLUSTER -> cluster(from, to)
        }
    }

    private fun trackEntry(start: Int, end: Int) {
        var number = -1L
        var codec = ""
        var w = 0
        var h = 0
        elements(start, end) { id, from, to ->
            when (id) {
                TRACK_NUMBER -> number = number(from, to)
                CODEC -> codec = String(data, from, to - from, Charsets.US_ASCII)
                VIDEO -> elements(from, to) { child, a, b ->
                    if (child == PIXEL_WIDTH) w = number(a, b).toInt() else if (child == PIXEL_HEIGHT) h = number(a, b).toInt()
                }
            }
        }
        if (track == -1L && w > 0 && h > 0) {
            track = number
            vp9 = codec == "V_VP9"
            width = w
            height = h
        }
    }

    private fun cluster(start: Int, end: Int) {
        var time = 0L
        elements(start, end) { id, from, to ->
            when (id) {
                TIMESTAMP -> time = number(from, to)
                SIMPLE_BLOCK -> block(time, from, to, null)
                BLOCK_GROUP -> {
                    var block: IntRange? = null
                    var alpha: ByteArray? = null
                    elements(from, to) { child, a, b ->
                        if (child == BLOCK) block = a until b
                        else if (child == BLOCK_ADDITIONS) elements(a, b) { more, c, d ->
                            if (more == BLOCK_MORE) alpha = alphaLayer(c, d) ?: alpha
                        }
                    }
                    block?.let { block(time, it.first, it.last + 1, alpha) }
                }
            }
        }
    }

    private fun alphaLayer(start: Int, end: Int): ByteArray? {
        // The identifier may be left out, and then it is 1: the alpha layer.
        var kind = 1L
        var bytes: ByteArray? = null
        elements(start, end) { id, from, to ->
            if (id == BLOCK_ADD_ID) kind = number(from, to) else if (id == BLOCK_ADDITIONAL) bytes = data.copyOfRange(from, to)
        }
        return bytes.takeIf { kind == 1L }
    }

    private fun block(cluster: Long, start: Int, end: Int, alpha: ByteArray?) {
        val header = size(start) ?: return
        val at = header.next
        // Laced blocks pack several small frames; video never uses them.
        if (header.value != track || data[at + 2].toInt() and 0x06 != 0) return
        val offset = (data[at].toInt() shl 8 or (data[at + 1].toInt() and 0xFF)).toShort()
        val time = ((cluster + offset) * scaleNs / 1_000_000L).coerceAtLeast(0L)
        frames += WebmFrame(time, data.copyOfRange(at + 3, end), alpha)
    }

    private inline fun elements(start: Int, end: Int, visit: (Long, Int, Int) -> Unit) {
        var at = start
        while (at < end) {
            val idLength = Integer.numberOfLeadingZeros(data[at].toInt() and 0xFF) - 23
            if (idLength > 4) return
            val id = number(at, at + idLength)
            val size = size(at + idLength) ?: return
            // A live-style file leaves sizes of segments and clusters unknown: they last to the end of the parent.
            val stop = if (size.value < 0 || size.next + size.value > end) end else (size.next + size.value).toInt()
            visit(id, size.next, if (size.value < 0 && id == CLUSTER) nextCluster(size.next, end) else stop)
            at = if (size.value < 0 && id == CLUSTER) nextCluster(size.next, end) else stop
        }
    }

    private fun nextCluster(start: Int, end: Int): Int {
        for (at in start until end - 3) {
            if (data[at] == 0x1F.toByte() && data[at + 1] == 0x43.toByte() && data[at + 2] == 0xB6.toByte() && data[at + 3] == 0x75.toByte()) {
                return at
            }
        }
        return end
    }

    private class Size(val value: Long, val next: Int)

    /** A variable-length number; -1 stands for "unknown". */
    private fun size(at: Int): Size? {
        val first = data[at].toInt() and 0xFF
        val length = Integer.numberOfLeadingZeros(first) - 23
        if (length > 8) return null
        var value = (first and (0xFF shr length)).toLong()
        var unknown = value == (0xFF shr length).toLong()
        for (index in 1 until length) {
            val byte = data[at + index].toLong() and 0xFF
            unknown = unknown && byte == 0xFFL
            value = value shl 8 or byte
        }
        return Size(if (unknown) -1 else value, at + length)
    }

    private fun number(start: Int, end: Int): Long {
        var value = 0L
        for (index in start until end) value = value shl 8 or (data[index].toLong() and 0xFF)
        return value
    }

    private fun float(start: Int, end: Int): Double = when (end - start) {
        4 -> Float.fromBits(number(start, end).toInt()).toDouble()
        8 -> Double.fromBits(number(start, end))
        else -> 0.0
    }

    private companion object {
        const val SEGMENT = 0x1853_8067L
        const val INFO = 0x1549_A966L
        const val TIMESTAMP_SCALE = 0x2A_D7B1L
        const val DURATION = 0x4489L
        const val TRACKS = 0x1654_AE6BL
        const val TRACK_ENTRY = 0xAEL
        const val TRACK_NUMBER = 0xD7L
        const val CODEC = 0x86L
        const val VIDEO = 0xE0L
        const val PIXEL_WIDTH = 0xB0L
        const val PIXEL_HEIGHT = 0xBAL
        const val CLUSTER = 0x1F43_B675L
        const val TIMESTAMP = 0xE7L
        const val SIMPLE_BLOCK = 0xA3L
        const val BLOCK_GROUP = 0xA0L
        const val BLOCK = 0xA1L
        const val BLOCK_ADDITIONS = 0x75A1L
        const val BLOCK_MORE = 0xA6L
        const val BLOCK_ADD_ID = 0xEEL
        const val BLOCK_ADDITIONAL = 0xA5L
    }
}
