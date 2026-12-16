package dev.tgclient.media

import android.content.Context
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class RecordedVoice(val file: File, val duration: Int, val waveform: ByteArray)

internal data class RecordingState(val startedAt: Long? = null, val locked: Boolean = false, val finishing: Boolean = false)

internal class VoiceRecorder(
    private val context: Context,
    private val playback: MediaPlaybackController,
    private val onSend: (RecordedVoice) -> Unit
) {
    private data class Finish(val send: Boolean, val time: Long)

    // Cleanup owns this coroutine even if the composer leaves the screen.
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var finish: CompletableDeferred<Finish>? = null
    var state by mutableStateOf<RecordingState?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    fun start(locked: Boolean = false): Boolean {
        if (finish != null || !playback.beginRecording()) return false
        failed = false
        val signal = CompletableDeferred<Finish>()
        finish = signal
        state = RecordingState(locked = locked)
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { record(signal) }
            } catch (_: IOException) {
                failed = state?.finishing != true || signal.await().send
                null
            } catch (_: RuntimeException) {
                failed = state?.finishing != true || signal.await().send
                null
            } finally {
                finish = null
                state = null
                playback.endRecording()
            }
            if (result != null) onSend(result)
        }
        return true
    }

    fun lock() {
        state = state?.copy(locked = true)
    }

    fun release() {
        if (state?.locked == false) finish(send = true)
    }

    fun cancel() = finish(send = false)

    fun sendLocked() = finish(send = true)

    private fun finish(send: Boolean) {
        val signal = finish ?: return
        if (signal.complete(Finish(send, SystemClock.elapsedRealtime()))) {
            state = state?.copy(finishing = true)
        }
    }

    private suspend fun record(signal: CompletableDeferred<Finish>): RecordedVoice? {
        if (signal.isCompleted) return null
        val directory = File(context.cacheDir, "voice")
        directory.mkdirs()
        val file = File.createTempFile("voice-", ".ogg", directory)
        var recorder: MediaRecorder? = null
        var keepFile = false
        try {
            val capture = MediaRecorder(context).also { recorder = it }
            capture.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.OGG)
                setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                setAudioSamplingRate(48_000)
                setAudioChannels(1)
                setAudioEncodingBitRate(32_000)
                setOutputFile(file.absolutePath)
                prepare()
            }
            if (signal.isCompleted) return null
            capture.start()
            val startedAt = SystemClock.elapsedRealtime()
            withContext(Dispatchers.Main.immediate) { state = state?.copy(startedAt = startedAt) }
            val peaks = ArrayList<Int>()
            var end = withTimeoutOrNull(50) { signal.await() }
            while (end == null) {
                peaks.add(capture.maxAmplitude)
                end = withTimeoutOrNull(50) { signal.await() }
            }
            val elapsed = end.time - startedAt
            if (!end.send || elapsed < 1000) {
                // Very short captures can throw from stop. The file is already being discarded.
                runCatching { capture.stop() }
                return null
            }
            peaks.add(capture.maxAmplitude)
            capture.stop()
            val result = RecordedVoice(file, (elapsed / 1000).toInt(), VoiceWaveform.fromAmplitudes(peaks.toIntArray()))
            keepFile = true
            return result
        } finally {
            try {
                recorder?.release()
            } finally {
                if (!keepFile) file.delete()
            }
        }
    }
}
