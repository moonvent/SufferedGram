package dev.tgclient.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.tgclient.messages.SendMode
import java.io.File
import dev.tgclient.td.AccountSlot
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val RECORD_START_TAG = "RecordStart"

internal data class RecordedVoice(val file: File, val duration: Int, val waveform: ByteArray)

internal data class RecordingState(
    val startedAt: Long,
    val locked: Boolean = false,
    val finishing: Boolean = false,
    val cancelled: Boolean = false,
    val pausedAt: Long? = null,
    val pausedMillis: Long = 0L
) {
    fun withPause(paused: Boolean, now: Long): RecordingState = when {
        paused && pausedAt == null -> copy(pausedAt = now)
        !paused && pausedAt != null -> copy(pausedAt = null, pausedMillis = pausedMillis + now - pausedAt)
        else -> this
    }
}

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
    private val slot: AccountSlot,
    private val playback: MediaPlaybackController,
    private val microphone: () -> VoiceMicrophone,
    private val onSend: (RecordedVoice, SendMode) -> Unit
) : NoteRecorder {
    private data class Finish(val send: Boolean, val time: Long, val mode: SendMode)
    private class Capture(val pressedAt: Long, val microphone: VoiceMicrophone) {
        val finish = CompletableDeferred<Finish>()
        val pauseChanges = Channel<Boolean>(Channel.CONFLATED)
        val microphoneChanges = Channel<VoiceMicrophone>(Channel.CONFLATED)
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
    var microphoneUnavailable by mutableStateOf(false)
        private set
    var selectedMicrophone by mutableStateOf(VoiceMicrophone.Automatic)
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
        val current = Capture(pressedAt, microphone())
        capture = current
        selectedMicrophone = current.microphone
        failed = false
        microphoneUnavailable = false
        cancelledChip = null
        scope.launch {
            val result = try {
                withContext(worker) { record(current) }
            } catch (_: MicrophoneUnavailable) {
                microphoneUnavailable = !current.discarded
                failed = !current.discarded
                null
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

    fun interrupt() {
        val current = capture ?: return
        if (current.finish.isCompleted) return
        lock()
        setPaused(true)
    }

    fun togglePause() = setPaused(state?.pausedAt == null)

    fun selectMicrophone(microphone: VoiceMicrophone) {
        val current = capture ?: return
        if (current.finish.isCompleted) return
        selectedMicrophone = microphone
        current.microphoneChanges.trySend(microphone)
    }

    private fun setPaused(paused: Boolean) {
        val current = capture ?: return
        val recording = state?.takeIf { it.locked && !it.finishing } ?: return
        if (paused == (recording.pausedAt != null)) return
        state = recording.withPause(paused, SystemClock.uptimeMillis())
        current.pauseChanges.trySend(paused)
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
        val file = context.recordingDirectory(slot).newRecordingFile("voice-", ".ogg")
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

    private class MicrophoneUnavailable : RuntimeException()

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun record(current: Capture): RecordedVoice? {
        val signal = current.finish
        val warm = prepared
        prepared = null
        if (signal.isCompleted && warm == null) return null
        val output = warm ?: prepare()
        val recorder = output.recorder
        val audio = context.getSystemService(AudioManager::class.java)
        var keepFile = false
        try {
            if (signal.isCompleted) return null
            if (current.microphone != VoiceMicrophone.Automatic && !current.microphone.applyTo(recorder, audio)) {
                throw MicrophoneUnavailable()
            }
            recorder.start()
            val startedAt = SystemClock.uptimeMillis()
            Log.d(RECORD_START_TAG, "Voice down to recorder start: ${startedAt - current.pressedAt} ms (prepared=${warm != null})")
            val peaks = ArrayList<Int>()
            var activeSince = startedAt
            var elapsed = 0L
            var paused = false
            var end: Finish? = null
            // The tick is a clause of the same select: a timeout around it could take a command and drop it.
            suspend fun nextCommand() = select<Unit> {
                if (!paused) onTimeout(50) { peaks.add(recorder.maxAmplitude) }
                signal.onAwait { end = it }
                current.microphoneChanges.onReceive { choice ->
                    val applied = runCatching { choice.applyTo(recorder, audio) }.getOrDefault(false)
                    withContext(Dispatchers.Main.immediate) {
                        if (capture === current && !signal.isCompleted) {
                            microphoneUnavailable = !applied
                        }
                    }
                }
                current.pauseChanges.onReceive { pause ->
                    if (pause != paused) {
                        val now = SystemClock.uptimeMillis()
                        if (pause) {
                            elapsed += now - activeSince
                            recorder.pause()
                        } else {
                            recorder.resume()
                            activeSince = now
                        }
                        paused = pause
                    }
                }
            }
            while (end == null) nextCommand()
            val finish = checkNotNull(end)
            if (!paused) elapsed += (finish.time - activeSince).coerceAtLeast(0L)
            if (!finish.send || elapsed < 1000) {
                // Very short captures can throw from stop before any audio is encoded.
                try {
                    recorder.stop()
                } catch (_: RuntimeException) {
                    // The file is already being discarded.
                }
                return null
            }
            if (!paused) peaks.add(recorder.maxAmplitude)
            recorder.stop()
            val result = RecordedVoice(output.file, (elapsed / 1000).toInt(), VoiceWaveform.fromAmplitudes(peaks.toIntArray()))
            keepFile = true
            return result
        } finally {
            output.close(keepFile)
            closeHeadset(audio)
        }
    }
}
