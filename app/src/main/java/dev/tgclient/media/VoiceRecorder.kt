package dev.tgclient.media

import android.content.Context
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import dev.tgclient.messages.SendMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class RecordedVoice(val file: File, val duration: Int, val waveform: ByteArray)

internal data class RecordingState(val startedAt: Long? = null, val locked: Boolean = false, val finishing: Boolean = false, val cancelled: Boolean = false)

@Stable
internal interface NoteRecorder {
    val state: RecordingState?
    val failed: Boolean
    fun start(locked: Boolean = false): Boolean
    fun lock()
    fun release()
    fun cancel()
    fun sendLocked(mode: SendMode)
}

@Stable
internal class VoiceRecorder(
    private val context: Context,
    private val playback: MediaPlaybackController,
    private val onSend: (RecordedVoice, SendMode) -> Unit
) : NoteRecorder {
    private data class Finish(val send: Boolean, val time: Long, val mode: SendMode)

    // Cleanup owns this coroutine even if the composer leaves the screen.
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var finish: CompletableDeferred<Finish>? = null
    private var discarded = false
    override var state by mutableStateOf<RecordingState?>(null)
        private set
    override var failed by mutableStateOf(false)
        private set

    var cancelledChip by mutableStateOf<RecordingState?>(null)
        private set

    override fun start(locked: Boolean): Boolean {
        if (finish != null || !playback.beginRecording()) return false
        discarded = false
        failed = false
        val signal = CompletableDeferred<Finish>()
        finish = signal
        cancelledChip = null
        state = RecordingState(locked = locked)
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { record(signal) }
            } catch (_: IOException) {
                failed = !discarded
                null
            } catch (_: RuntimeException) {
                failed = !discarded
                null
            } finally {
                finish = null
                state = null
                playback.endRecording()
            }
            if (result != null) {
                if (discarded) withContext(Dispatchers.IO) { result.file.delete() }
                else onSend(result, signal.await().mode)
            }
        }
        return true
    }

    override fun lock() {
        state = state?.copy(locked = true)
    }

    override fun release() {
        if (state?.locked == false) finish(send = true)
    }

    override fun cancel() {
        discarded = true
        finish(send = false)
    }

    override fun sendLocked(mode: SendMode) = finish(send = true, mode = mode)

    private fun finish(send: Boolean, mode: SendMode = SendMode()) {
        val signal = finish ?: return
        if (signal.complete(Finish(send, SystemClock.elapsedRealtime(), mode))) {
            state = state?.copy(finishing = true, cancelled = !send)
            if (!send) cancelledChip = state
        }
    }

    private suspend fun record(signal: CompletableDeferred<Finish>): RecordedVoice? {
        if (signal.isCompleted) return null
        val file = context.newRecordingFile("voice-", ".ogg")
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
                try {
                    capture.stop()
                } catch (_: RuntimeException) {
                    // There may be no encoded audio yet.
                }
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
