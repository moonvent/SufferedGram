package dev.tgclient.media

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.ExperimentalPersistentRecording
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.doOnLayout
import androidx.lifecycle.LifecycleOwner
import java.io.File
import dev.tgclient.messages.SendMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalPersistentRecording::class)
@Stable
internal class VideoNoteRecorder(
    private val context: Context,
    private val playback: MediaPlaybackController,
    private val onSend: (RecordedVideoNote, SendMode) -> Unit
) : NoteRecorder {
    private class Capture {
        var opening = false
        var send = false
        var sendMode = SendMode()
        var binding: CameraBinding? = null
        var recording: Recording? = null
        var processing: Job? = null
    }

    private class CameraBinding(
        private val provider: ProcessCameraProvider,
        private val owner: LifecycleOwner,
        view: PreviewView
    ) {
        private val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
        val video = VideoCapture.Builder(
            Recorder.Builder().setQualitySelector(
                QualitySelector.fromOrderedList(listOf(Quality.SD, Quality.HD, Quality.FHD, Quality.UHD))
            ).build()
        ).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
        private val group = UseCaseGroup.Builder().setViewPort(checkNotNull(view.viewPort))
            .addUseCase(preview).addUseCase(video).build()
        var selector: CameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
            private set
        val canFlip = provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) &&
            provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)

        fun bind() {
            if (!provider.hasCamera(selector)) selector = CameraSelector.DEFAULT_BACK_CAMERA
            provider.bindToLifecycle(owner, selector, group)
        }

        fun flip() {
            val previous = selector
            selector = if (previous == CameraSelector.DEFAULT_FRONT_CAMERA) CameraSelector.DEFAULT_BACK_CAMERA
            else CameraSelector.DEFAULT_FRONT_CAMERA
            close()
            try {
                bind()
            } catch (failure: RuntimeException) {
                Log.w(VIDEO_NOTE_TAG, "Camera flip failed, restoring previous lens", failure)
                selector = previous
                bind()
            }
        }

        fun close() = provider.unbind(preview, video)
    }

    // Finalize and file cleanup must run even when the preview leaves composition.
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var capture: Capture? = null
    override var state by mutableStateOf<RecordingState?>(null)
        private set
    override var failed by mutableStateOf(false)
        private set
    var canFlip by mutableStateOf(false)
        private set

    override fun start(locked: Boolean): Boolean {
        if (capture != null || !playback.beginRecording()) return false
        failed = false
        capture = Capture()
        state = RecordingState(locked = locked)
        return true
    }

    @SuppressLint("MissingPermission")
    fun attach(view: PreviewView, owner: LifecycleOwner) {
        val current = capture ?: return
        if (current.opening) return
        current.opening = true
        view.doOnLayout {
            if (capture !== current) return@doOnLayout
            scope.launch {
                var raw: File? = null
                try {
                    val provider = ProcessCameraProvider.awaitInstance(context)
                    if (capture !== current) return@launch
                    val file = withContext(Dispatchers.IO) { context.newRecordingFile("video-", ".mp4") }
                    raw = file
                    if (capture !== current) {
                        withContext(Dispatchers.IO) { file.delete() }
                        return@launch
                    }
                    val binding = CameraBinding(provider, owner, view).also { current.binding = it }
                    binding.bind()
                    val output = FileOutputOptions.Builder(file).setDurationLimitMillis(VIDEO_NOTE_LIMIT_MS).build()
                    current.recording = binding.video.output.prepareRecording(context, output).withAudioEnabled()
                        .asPersistentRecording().start(context.mainExecutor) { event -> handle(current, file, event) }
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    Log.w(VIDEO_NOTE_TAG, "Could not start camera", failure)
                    if (capture === current) {
                        failed = true
                        reset(current)
                    }
                    raw?.let { withContext(Dispatchers.IO) { it.delete() } }
                }
            }
        }
    }

    override fun lock() {
        state = state?.copy(locked = true)
    }

    override fun release() {
        if (state?.locked == false) finish(send = true)
    }

    override fun cancel() = finish(send = false)

    override fun sendLocked(mode: SendMode) = finish(send = true, mode = mode)

    fun flip() {
        if (!canFlip || state?.locked != true || state?.finishing == true) return
        try {
            capture?.binding?.flip()
        } catch (failure: RuntimeException) {
            Log.w(VIDEO_NOTE_TAG, "Could not restore camera", failure)
            failed = true
            cancel()
        }
    }

    private fun finish(send: Boolean, mode: SendMode = SendMode()) {
        val current = capture ?: return
        if (!send) {
            current.send = false
            current.processing?.cancel()
        }
        if (state?.finishing == true) return
        current.send = send
        current.sendMode = mode
        state = state?.copy(finishing = true)
        val recording = current.recording
        if (recording == null) reset(current) else recording.stop()
    }

    private fun handle(current: Capture, raw: File, event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> if (state?.finishing == false) {
                state = state?.copy(startedAt = SystemClock.elapsedRealtime())
                canFlip = current.binding?.canFlip == true
            }
            is VideoRecordEvent.Finalize -> {
                val atLimit = event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED
                val interrupted = state?.finishing == false
                val shouldSend = current.send || (atLimit && interrupted)
                current.send = shouldSend
                current.recording = null
                current.binding?.close()
                current.binding = null
                state = state?.copy(finishing = true)
                current.processing = scope.launch {
                    var cropped: File? = null
                    var thumbnail: File? = null
                    var result: RecordedVideoNote? = null
                    try {
                        if (shouldSend && (!event.hasError() || atLimit)) {
                            withContext(Dispatchers.IO) {
                                cropped = context.newRecordingFile("crop-", ".mp4")
                                thumbnail = context.newRecordingFile("thumb-", ".jpg")
                            }
                            result = prepareVideoNote(context, raw, checkNotNull(cropped), checkNotNull(thumbnail))
                        } else if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA &&
                            (shouldSend || interrupted)
                        ) {
                            // Source inactivity can accompany cancellation when leaving the screen.
                            failed = true
                            Log.w(VIDEO_NOTE_TAG, "CameraX finalize error ${event.error}", event.cause)
                        }
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        failed = current.send
                        Log.w(VIDEO_NOTE_TAG, "Could not prepare video note", failure)
                    } finally {
                        val note = result?.takeIf { current.send }
                        reset(current)
                        if (note != null) onSend(note, current.sendMode)
                        scope.launch(Dispatchers.IO) {
                            if (raw != note?.file) raw.delete()
                            if (cropped != note?.file) cropped?.delete()
                            if (thumbnail != note?.thumbnail) thumbnail?.delete()
                        }
                    }
                }
            }
        }
    }

    private fun reset(current: Capture) {
        current.binding?.close()
        capture = null
        state = null
        canFlip = false
        playback.endRecording()
    }
}
