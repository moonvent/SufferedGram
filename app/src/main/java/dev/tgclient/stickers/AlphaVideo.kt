package dev.tgclient.stickers

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.unit.IntSize
import java.nio.IntBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val decoding = Dispatchers.IO.limitedParallelism(4)

/** Plays a transparent video sticker in a loop: two VP9 streams, one with the colours and one with the alpha. */
@Composable
internal fun AlphaVideo(clip: WebmClip, modifier: Modifier, onReady: (Boolean) -> Unit) {
    val ready by rememberUpdatedState(onReady)
    // A new instance per swap, so that only drawing is invalidated.
    var shown by remember(clip) { mutableStateOf<Frame?>(null) }
    LaunchedEffect(clip) {
        // During a fling stickers only pass by, so the decoders start a moment later.
        delay(120)
        val playing = withContext(decoding) {
            AlphaDecoder(clip).play { image ->
                withContext(Dispatchers.Main.immediate) {
                    val first = shown == null
                    shown = Frame(image)
                    if (first) ready(true)
                }
            }
        }
        if (!playing) {
            shown = null
            ready(false)
        }
    }
    Canvas(modifier) {
        val image = shown?.image ?: return@Canvas
        drawImage(image, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Low)
    }
}

private class Frame(val image: ImageBitmap)

private class AlphaDecoder(private val clip: WebmClip) {
    private var buffers = emptyArray<Bitmap>()
    private var pixels = IntArray(0)
    private var luma = ByteArray(0)
    private var alphas = ByteArray(0)
    private var blue = ByteArray(0)
    private var red = ByteArray(0)

    /** Runs until cancelled; false when this device cannot decode the clip. */
    suspend fun play(show: suspend (ImageBitmap) -> Unit): Boolean {
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
            !info.isEncoder && info.isSoftwareOnly && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_VP9, true) }
        }?.name ?: return false
        var color: Stream? = null
        var alpha: Stream? = null
        try {
            color = Stream(name, clip) { it.color }
            alpha = Stream(name, clip) { it.alpha }
            var next = 0
            while (true) {
                val started = SystemClock.uptimeMillis()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val picture = color.next() ?: break
                    var layer = alpha.next()
                    // Only frames that carry alpha are in the second stream.
                    while (layer != null && layer.timeUs < picture.timeUs) {
                        alpha.release(layer)
                        layer = alpha.next()
                    }
                    val target = compose(picture.image, layer?.image, next)
                    color.release(picture)
                    if (layer != null) alpha.release(layer)
                    val wait = started + picture.timeUs / 1000 - SystemClock.uptimeMillis()
                    if (wait > 0) delay(wait)
                    show(target)
                    next = (next + 1) % buffers.size
                }
                val rest = started + clip.durationMs - SystemClock.uptimeMillis()
                delay(rest.coerceAtLeast(10L))
                color.rewind()
                alpha.rewind()
            }
        } catch (failure: IllegalStateException) {
            // MediaCodec errors; a CancellationException is one too and has to go on.
            currentCoroutineContext().ensureActive()
            Log.w("Stickers", "Could not play a transparent sticker: ${failure.javaClass.simpleName}")
            return false
        } catch (failure: java.io.IOException) {
            return false
        } finally {
            color?.close()
            alpha?.close()
        }
    }

    private fun compose(picture: Image, layer: Image?, index: Int): ImageBitmap {
        val width = picture.cropRect.width()
        val height = picture.cropRect.height()
        if (buffers.isEmpty() || buffers[0].width != width || buffers[0].height != height) {
            // One on screen, one possibly still being uploaded by the render thread, one to write to.
            buffers = Array(3) { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
            pixels = IntArray(width * height)
        }
        val (y, u, v) = picture.planes
        luma = y.read(luma)
        blue = u.read(blue)
        red = v.read(red)
        val cover = layer?.takeIf { it.cropRect.width() == width && it.cropRect.height() == height }?.planes?.get(0)
        if (cover != null) alphas = cover.read(alphas)
        var out = 0
        for (row in 0 until height) {
            var lumaAt = row * y.rowStride
            val chroma = (row shr 1) * u.rowStride
            var alphaAt = if (cover == null) 0 else row * cover.rowStride
            for (column in 0 until width) {
                val alpha = if (cover == null) 255 else alphas[alphaAt].toInt() and 0xFF
                alphaAt++
                if (alpha == 0) pixels[out++] = 0 else {
                    val at = chroma + (column shr 1) * u.pixelStride
                    pixels[out++] = premultiplied(luma[lumaAt].toInt() and 0xFF, blue[at].toInt() and 0xFF, red[at].toInt() and 0xFF, alpha)
                }
                lumaAt++
            }
        }
        return buffers[index].also { it.copyPixelsFromBuffer(IntBuffer.wrap(pixels)) }.asImageBitmap()
    }

    private fun Image.Plane.read(into: ByteArray): ByteArray {
        val source = buffer
        val size = source.remaining()
        // One spare byte: the last chroma sample of an interleaved plane can be cut short.
        val target = if (into.size >= size + 1) into else ByteArray(size + 1)
        source.get(target, 0, size)
        return target
    }
}

/** BT.601 video range to premultiplied RGBA bytes, which is how ARGB_8888 bitmaps lie in memory. */
internal fun premultiplied(y: Int, u: Int, v: Int, alpha: Int): Int {
    val light = 298 * (y - 16) + 128
    val r = ((light + 409 * (v - 128)) shr 8).coerceIn(0, 255)
    val g = ((light - 100 * (u - 128) - 208 * (v - 128)) shr 8).coerceIn(0, 255)
    val b = ((light + 516 * (u - 128)) shr 8).coerceIn(0, 255)
    fun shade(value: Int) = if (alpha == 255) value else (value * alpha + 127) / 255
    return alpha shl 24 or (shade(b) shl 16) or (shade(g) shl 8) or shade(r)
}

private class Stream(codecName: String, private val clip: WebmClip, private val data: (WebmFrame) -> ByteArray?) {
    class Output(val index: Int, val timeUs: Long, val image: Image)

    private val codec = MediaCodec.createByCodecName(codecName)
    private val info = MediaCodec.BufferInfo()
    private var fed = 0
    private var ended = false

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_VP9, clip.width, clip.height)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
        } catch (failure: RuntimeException) {
            codec.release()
            throw IllegalStateException(failure)
        }
    }

    /** The next decoded frame, or null at the end of the clip. */
    fun next(): Output? {
        val deadline = SystemClock.uptimeMillis() + 2_000L
        while (!ended) {
            feed()
            val index = codec.dequeueOutputBuffer(info, 5_000L)
            if (index < 0) {
                check(SystemClock.uptimeMillis() < deadline) { "The decoder does not answer" }
                continue
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
            val image = if (info.size > 0 || !ended) codec.getOutputImage(index) else null
            if (image != null) return Output(index, info.presentationTimeUs, image)
            codec.releaseOutputBuffer(index, false)
        }
        return null
    }

    private fun feed() {
        while (fed <= clip.frames.size) {
            val input = codec.dequeueInputBuffer(0L)
            if (input < 0) return
            while (fed < clip.frames.size && data(clip.frames[fed]) == null) fed++
            val frame = clip.frames.getOrNull(fed++)
            if (frame == null) codec.queueInputBuffer(input, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            else {
                val bytes = checkNotNull(data(frame))
                val buffer = checkNotNull(codec.getInputBuffer(input))
                check(buffer.capacity() >= bytes.size) { "The frame is too large" }
                buffer.clear()
                buffer.put(bytes)
                codec.queueInputBuffer(input, 0, bytes.size, frame.timeMs * 1000, 0)
            }
        }
    }

    fun release(output: Output) {
        output.image.close()
        codec.releaseOutputBuffer(output.index, false)
    }

    fun rewind() {
        codec.flush()
        fed = 0
        ended = false
    }

    fun close() = codec.release()
}
