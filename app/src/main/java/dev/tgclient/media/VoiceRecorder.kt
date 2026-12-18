package dev.tgclient.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.tgclient.messages.SendMode
import java.io.File
import dev.tgclient.td.TdEnvironment
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val RECORD_START_TAG = "RecordStart"

internal data class RecordedVoice(val file: File, val duration: Int, val waveform: ByteArray)

internal data class RecordingState(
    val startedAt: Long, val locked: Boolean = false, val finishing: Boolean = false, val cancelled: Boolean = false
)

@Stable
internal interface NoteRecorder {
    val state: RecordingState?
    val failed: Boolean
    fun start(pressedAt: Long): Boolean
    fun reveal()
    fun lock()
    fun release()
    fun discard()
    fun cancel()
    fun sendLocked(mode: SendMode)
}

@Stable
internal class VoiceRecorder(
    private val context: Context,
    private val environment: TdEnvironment,
    private val playback: MediaPlaybackController,
    private val onSend: (RecordedVoice, SendMode) -> Unit
) : NoteRecorder {
    private data class Finish(val send: Boolean, val time: Long, val mode: SendMode)
    private class Capture(val pressedAt: Long) {
        val finish = CompletableDeferred<Finish>()
        var discarded = false
        var ownsPlayback = true
    }

    private class Prepared(val recorder: MediaRecorder, val file: File) {
        fun close(keepFile: Boolean = false) {
            try {
                recorder.release()
            } finally {
                if (!keepFile) file.delete()
            }
        }
    }

    // Recording and cleanup can outlive the composer. Prepared recorders belong to the IO dispatcher.
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val worker = Dispatchers.IO.limitedParallelism(1)
    private var prepared: Prepared? = null
    private var capture: Capture? = null
    override var state by mutableStateOf<RecordingState?>(null)
        private set
    override var failed by mutableStateOf(false)
        private set
    var cancelledChip by mutableStateOf<RecordingState?>(null)
        private set

    fun warmUp() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        scope.launch(worker) {
            if (prepared == null) {
                try {
                    prepared = prepare()
                } catch (failure: IOException) {
                    Log.d(RECORD_START_TAG, "Voice warm-up failed", failure)
                } catch (failure: RuntimeException) {
                    Log.d(RECORD_START_TAG, "Voice warm-up failed", failure)
                }
            }
        }
    }

    fun clearWarmUp() {
        scope.launch(worker) {
            val idle = prepared
            prepared = null
            try {
                idle?.close()
            } catch (failure: RuntimeException) {
                Log.d(RECORD_START_TAG, "Could not release prepared voice recorder", failure)
            }
        }
    }

    override fun start(pressedAt: Long): Boolean {
        if (capture != null || !playback.beginRecording()) return false
        val current = Capture(pressedAt)
        capture = current
        failed = false
        cancelledChip = null
        scope.launch {
            val result = try {
                withContext(worker) { record(current) }
            } catch (_: IOException) {
                failed = !current.discarded
                null
            } catch (_: RuntimeException) {
                failed = !current.discarded
                null
            } finally {
                capture = null
                state = null
                releasePlayback(current)
            }
            if (result != null) {
                if (current.discarded) withContext(worker) { result.file.delete() }
                else onSend(result, current.finish.await().mode)
            }
        }
        return true
    }

    override fun reveal() {
        val current = capture ?: return
        if (state != null || current.finish.isCompleted) return
        playback.pauseForRecording()
        state = RecordingState(current.pressedAt)
    }

    override fun lock() {
        reveal()
        state = state?.copy(locked = true)
    }

    override fun release() {
        if (state?.locked != true) finish(send = true)
    }

    override fun discard() = cancelCapture(silent = true)

    override fun cancel() = cancelCapture(silent = false)

    private fun cancelCapture(silent: Boolean) {
        if (silent) failed = false
        val current = capture ?: return
        current.discarded = true
        finish(send = false)
        if (silent) {
            state = null
            cancelledChip = null
            releasePlayback(current)
        }
    }

    override fun sendLocked(mode: SendMode) = finish(send = true, mode = mode)

    private fun finish(send: Boolean, mode: SendMode = SendMode()) {
        val current = capture ?: return
        if (current.finish.complete(Finish(send, SystemClock.uptimeMillis(), mode))) {
            state = state?.copy(finishing = true, cancelled = !send)
            if (!send) cancelledChip = state
        }
    }

    private fun releasePlayback(current: Capture) {
        if (!current.ownsPlayback) return
        current.ownsPlayback = false
        playback.endRecording()
    }

    private fun prepare(): Prepared {
        val file = context.recordingDirectory(environment).newRecordingFile("voice-", ".ogg")
        var recorder: MediaRecorder? = null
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
            return Prepared(capture, file)
        } catch (failure: Exception) {
            try {
                recorder?.release()
            } finally {
                file.delete()
            }
            throw failure
        }
    }

    private suspend fun record(current: Capture): RecordedVoice? {
        val signal = current.finish
        val warm = prepared
        prepared = null
        if (signal.isCompleted && warm == null) return null
        val output = warm ?: prepare()
        val recorder = output.recorder
        var keepFile = false
        try {
            if (signal.isCompleted) return null
            recorder.start()
            val startedAt = SystemClock.uptimeMillis()
            Log.d(RECORD_START_TAG, "Voice down to recorder start: ${startedAt - current.pressedAt} ms (prepared=${warm != null})")
            val peaks = ArrayList<Int>()
            var end = withTimeoutOrNull(50) { signal.await() }
            while (end == null) {
                peaks.add(recorder.maxAmplitude)
                end = withTimeoutOrNull(50) { signal.await() }
            }
            val elapsed = end.time - startedAt
            if (!end.send || elapsed < 1000) {
                // Very short captures can throw from stop before any audio is encoded.
                try {
                    recorder.stop()
                } catch (_: RuntimeException) {
                    // The file is already being discarded.
                }
                return null
            }
            peaks.add(recorder.maxAmplitude)
            recorder.stop()
            val result = RecordedVoice(output.file, (elapsed / 1000).toInt(), VoiceWaveform.fromAmplitudes(peaks.toIntArray()))
            keepFile = true
            return result
        } finally {
            output.close(keepFile)
        }
    }
}
