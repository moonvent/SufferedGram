package dev.tgclient.media

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import java.io.File
import java.nio.ByteBuffer

// CameraX does not expose the input device of its recorder. Use a separate AAC track so the
// microphone can change without restarting CameraX, including when a lens is switched.
internal class VideoNoteAudio private constructor(
    val file: File,
    private val recorder: MediaRecorder,
    private val audioManager: AudioManager
) {
    fun select(microphone: VoiceMicrophone): Boolean =
        runCatching { microphone.applyTo(recorder, audioManager) }.getOrDefault(false)

    fun setPaused(paused: Boolean) {
        if (paused) recorder.pause() else recorder.resume()
    }

    fun stop(): Boolean = try {
        recorder.stop()
        true
    } catch (_: RuntimeException) {
        false
    } finally {
        recorder.release()
        closeHeadset(audioManager)
    }

    companion object {
        @SuppressLint("MissingPermission")
        fun start(context: Context, file: File, microphone: VoiceMicrophone): VideoNoteAudio {
            val audioManager = context.getSystemService(AudioManager::class.java)
            val recorder = MediaRecorder(context)
            try {
                recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioChannels(1)
                recorder.setAudioSamplingRate(48_000)
                recorder.setAudioEncodingBitRate(96_000)
                recorder.setOutputFile(file.absolutePath)
                recorder.prepare()
                if (microphone != VoiceMicrophone.Automatic && !microphone.applyTo(recorder, audioManager)) {
                    throw Unavailable()
                }
                recorder.start()
                return VideoNoteAudio(file, recorder, audioManager)
            } catch (failure: Exception) {
                recorder.release()
                closeHeadset(audioManager)
                file.delete()
                throw failure
            }
        }
    }

    class Unavailable : RuntimeException()
}

internal fun muxVideoNoteAudio(video: File, audio: File, output: File, recordedVideoDurationUs: Long) {
    val videoTrack = MediaExtractor()
    val audioTrack = MediaExtractor()
    try {
        videoTrack.setDataSource(video.absolutePath)
        audioTrack.setDataSource(audio.absolutePath)
        val videoFormat = videoTrack.selectTrack("video/")
        val audioFormat = audioTrack.selectTrack("audio/")
        val videoDurationUs = if (videoFormat.containsKey(MediaFormat.KEY_DURATION)) {
            videoFormat.getLong(MediaFormat.KEY_DURATION)
        } else recordedVideoDurationUs
        // Audio starts first and both recorders stop together. Their output durations avoid
        // using the timing of the first CameraX callback, which may arrive late during startup.
        val audioOffsetUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
            videoDurationUs - audioFormat.getLong(MediaFormat.KEY_DURATION)
        } else 0L
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val rotation = if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) videoFormat.getInteger(MediaFormat.KEY_ROTATION) else 0
            muxer.setOrientationHint(rotation)
            val videoIndex = muxer.addTrack(videoFormat)
            val audioIndex = muxer.addTrack(audioFormat)
            muxer.start()
            val videoOrigin = videoTrack.sampleTime
            val audioOrigin = audioTrack.sampleTime
            check(videoOrigin >= 0L && audioOrigin >= 0L)
            val info = MediaCodec.BufferInfo()
            var buffer = ByteBuffer.allocateDirect(65_536)
            var audioWritten = false
            while (audioTrack.sampleTime >= 0 && audioTrack.sampleTime - audioOrigin + audioOffsetUs < 0) {
                audioTrack.advance()
            }
            while (true) {
                val videoTime = if (videoTrack.sampleTime >= 0) videoTrack.sampleTime - videoOrigin else Long.MAX_VALUE
                val audioTime = if (audioTrack.sampleTime >= 0) audioTrack.sampleTime - audioOrigin + audioOffsetUs else Long.MAX_VALUE
                val writeAudio = audioTime < videoTime && audioTime < videoDurationUs
                if (!writeAudio && videoTime == Long.MAX_VALUE) break
                val source = if (writeAudio) audioTrack else videoTrack
                val size = source.sampleSize.toInt()
                if (buffer.capacity() < size) buffer = ByteBuffer.allocateDirect(size)
                buffer.clear()
                info.set(0, source.readSampleData(buffer, 0), if (writeAudio) audioTime else videoTime, source.sampleFlags)
                muxer.writeSampleData(if (writeAudio) audioIndex else videoIndex, buffer, info)
                if (writeAudio) audioWritten = true
                source.advance()
            }
            check(audioWritten)
            muxer.stop()
        } finally {
            muxer.release()
        }
    } finally {
        videoTrack.release()
        audioTrack.release()
    }
}

private fun MediaExtractor.selectTrack(prefix: String): MediaFormat {
    for (index in 0 until trackCount) {
        val format = getTrackFormat(index)
        if (format.getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true) {
            selectTrack(index)
            return format
        }
    }
    error("Missing $prefix track")
}
