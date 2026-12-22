package dev.tgclient.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

// CameraX's square recordings can be split at sync samples without decoding them.
internal fun videoNoteKeyframeClips(input: File, durationMs: Long): List<Pair<Long, Long>>? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(input.absolutePath)
        val video = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC
        } ?: return null
        extractor.selectTrack(video)
        var startUs = extractor.sampleTime
        if (startUs < 0 || extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0) return null
        val durationUs = durationMs * 1000
        val maxUs = (VIDEO_NOTE_LIMIT_MS - 500) * 1000
        val minUs = 1_000_000L
        val clips = mutableListOf<Pair<Long, Long>>()
        while (durationUs - startUs > maxUs) {
            extractor.seekTo(minOf(startUs + maxUs, durationUs - minUs), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val endUs = extractor.sampleTime
            if (endUs - startUs < minUs || endUs - startUs > maxUs) return null
            clips += startUs to endUs
            startUs = endUs
        }
        clips += startUs to durationUs
        return clips
    } catch (_: IOException) {
        return null
    } catch (_: RuntimeException) {
        return null
    } finally {
        extractor.release()
    }
}

internal fun copyVideoNoteClip(input: File, output: File, startUs: Long, endUs: Long): Boolean {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(input.absolutePath)
        val formats = (0 until extractor.trackCount).associateWith(extractor::getTrackFormat)
        val video = formats.keys.firstOrNull {
            formats.getValue(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC
        } ?: return false
        val audio = formats.keys.firstOrNull {
            formats.getValue(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
        } ?: return false
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val videoFormat = formats.getValue(video)
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
            }
            val tracks = listOf(video, audio).associateWith { index ->
                extractor.selectTrack(index)
                muxer.addTrack(formats.getValue(index))
            }
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            muxer.start()
            val info = MediaCodec.BufferInfo()
            var buffer = ByteBuffer.allocateDirect(65_536)
            var videoWritten = false
            var audioWritten = false
            var videoEnded = false
            var audioEnded = false
            while (extractor.sampleTrackIndex >= 0 && !(videoEnded && audioEnded)) {
                val source = extractor.sampleTrackIndex
                val time = extractor.sampleTime
                val sync = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                if (time >= endUs) {
                    if (source == audio) audioEnded = true
                    if (source == video && sync) videoEnded = true
                } else if (time >= startUs && !(source == video && videoEnded)) {
                    if (source == video && !videoWritten && (!sync || time != startUs)) return false
                    val size = extractor.sampleSize.toInt()
                    if (buffer.capacity() < size) buffer = ByteBuffer.allocateDirect(size)
                    buffer.clear()
                    val flags = if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, extractor.readSampleData(buffer, 0), time - startUs, flags)
                    muxer.writeSampleData(tracks.getValue(source), buffer, info)
                    if (source == video) videoWritten = true else audioWritten = true
                }
                extractor.advance()
            }
            muxer.stop()
            return videoWritten && audioWritten && output.length() > 0
        } finally {
            muxer.release()
        }
    } catch (_: IOException) {
        return false
    } catch (_: RuntimeException) {
        return false
    } finally {
        extractor.release()
    }
}
