package dev.tgclient.media

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.core.SessionConfig
import androidx.camera.video.ExperimentalPersistentRecording
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import dev.tgclient.messages.SendMode
import dev.tgclient.messages.unclippedBoundsInRoot
import dev.tgclient.settings.SettingsPreferences
import java.io.File
import dev.tgclient.td.TdEnvironment
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val RECORDING_LINGER_MS = 5_000L

@OptIn(ExperimentalPersistentRecording::class, ExperimentalCamera2Interop::class)
@Stable
internal class VideoNoteRecorder(
    private val context: Context,
    private val environment: TdEnvironment,
    private val owner: LifecycleOwner,
    private val camera: VideoNoteCamera,
    private val preferences: SettingsPreferences,
    private val playback: MediaPlaybackController,
    private val onSend: (RecordedVideoNote, SendMode, Rect?) -> Unit
) : NoteRecorder {
    private class Capture(val pressedAt: Long) {
        var starting = false
        var started = false
        var firstPreviewFrameReported = false
        var firstRecordedFrameReported = false
        var finishing = false
        var silent = false
        var ownsPlayback = true
        var send = false
        var sendMode = SendMode()
        var sendOrigin: Rect? = null
        var recording: Recording? = null
    }

    private class OutputFiles(private val directory: File, private val prefix: UUID) {
        private var next = 0
        fun nextFile() = File(directory, "video-$prefix-${next++}.mp4")
    }

    private class PreparedCamera(
        val cameras: VideoNoteCamera.Cameras,
        val standard: VideoNoteUseCases,
        val smooth: VideoNoteUseCases?
    )

    private class Binding(
        val lens: VideoNoteCamera.Lens,
        val useCases: VideoNoteUseCases,
        val session: SessionConfig,
        val rate: VideoNoteFrameRate
    )

    // Finalize notifications and file cleanup can outlive the preview and the chat.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val exports = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val exportOrder = Mutex()
    private var capture: Capture? = null
    private var preparation: Job? = null
    private var prepared: PreparedCamera? = null
    private var outputFiles: Deferred<OutputFiles>? = null
    private var view: PreviewView? = null
    var previewPosition: LayoutCoordinates? = null
    private var binding: Binding? = null
    private val rejectedSmooth = mutableSetOf<VideoNoteCamera.Lens>()
    private var linger: Job? = null
    private val streamObserver = Observer<PreviewView.StreamState> { stream ->
        streaming = stream == PreviewView.StreamState.STREAMING
        if (streaming) logFirstPreviewFrame()
    }

    override var state by mutableStateOf<RecordingState?>(null)
        private set
    override var failed by mutableStateOf(false)
        private set
    var streaming by mutableStateOf(false)
        private set
    var canFlip by mutableStateOf(false)
        private set
    val lastFrame = camera.lastFrame

    fun warmUp() {
        prepareOutputFiles()
        if (prepared != null || preparation != null) return
        camera.loadLastFrame()
        preparation = scope.launch {
            try {
                prepared = withContext(Dispatchers.Default) {
                    val cameras = camera.available()
                    check(cameras.lenses.isNotEmpty()) { "No video note camera" }
                    PreparedCamera(
                        cameras,
                        VideoNoteUseCases(VideoNoteFrameRate.Standard),
                        if (cameras.supports60) VideoNoteUseCases(VideoNoteFrameRate.Smooth) else null
                    )
                }
                bindIfReady()
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (capture?.finishing == false) cameraFailed(failure)
                else Log.d(CAMERA_TAG, "Camera warm-up failed", failure)
            } finally {
                preparation = null
            }
        }
    }

    private fun prepareOutputFiles(): Deferred<OutputFiles> = outputFiles ?: scope.async(Dispatchers.IO) {
        OutputFiles(context.recordingDirectory(environment).apply { mkdirs() }, UUID.randomUUID())
    }.also { outputFiles = it }

    var cancelledChip by mutableStateOf<RecordingState?>(null)
        private set

    override fun start(pressedAt: Long): Boolean {
        if (capture != null || owner.lifecycle.currentState != Lifecycle.State.RESUMED || !playback.beginRecording()) {
            return false
        }
        linger?.cancel()
        val current = Capture(pressedAt)
        capture = current
        failed = false
        cancelledChip = null
        val active = binding
        if (active != null) {
            if (active.rate != desiredRate(active.lens)) {
                unbind()
                bindIfReady(active.lens)
            } else {
                current.firstPreviewFrameReported = streaming
                startRecordingIfReady()
            }
        } else {
            warmUp()
            bindIfReady()
        }
        return true
    }

    fun attach(preview: PreviewView) {
        view = preview
        preview.previewStreamState.observe(owner, streamObserver)
        preview.doOnLayout {
            if (view === preview) bindIfReady()
        }
    }

    fun detach(preview: PreviewView) {
        if (view !== preview) return
        closeCamera()
        preview.previewStreamState.removeObserver(streamObserver)
        previewPosition = null
        view = null
    }

    private fun desiredRate(lens: VideoNoteCamera.Lens): VideoNoteFrameRate =
        if (lens.supports60 && lens !in rejectedSmooth &&
            preferences.videoNoteFrameRate.value != VideoNoteFrameRate.Standard
        ) VideoNoteFrameRate.Smooth else VideoNoteFrameRate.Standard

    private fun bindIfReady(requestedLens: VideoNoteCamera.Lens? = null) {
        if (binding != null || capture?.finishing != false) return
        if (owner.lifecycle.currentState != Lifecycle.State.RESUMED) return
        val warmed = prepared ?: return
        val preview = view ?: return
        if (preview.viewPort == null) return
        val lens = requestedLens ?: warmed.cameras.lenses.first()
        val smooth = warmed.smooth?.takeIf { desiredRate(lens) == VideoNoteFrameRate.Smooth }
        try {
            if (smooth == null) bind(warmed, lens, warmed.standard)
            else {
                try {
                    bind(warmed, lens, smooth)
                } catch (failure: RuntimeException) {
                    Log.d(CAMERA_TAG, "60 fps bind failed, retrying at 30 fps", failure)
                    rejectedSmooth += lens
                    bind(warmed, lens, warmed.standard)
                }
            }
            canFlip = warmed.cameras.lenses.size > 1
            startRecordingIfReady()
        } catch (failure: RuntimeException) {
            cameraFailed(failure)
        }
    }

    private fun bind(warmed: PreparedCamera, lens: VideoNoteCamera.Lens, useCases: VideoNoteUseCases) {
        val preview = checkNotNull(view)
        val rate = if (lens.supports60 && lens !in rejectedSmooth) useCases.rate else VideoNoteFrameRate.Standard
        val session = SessionConfig.Builder(useCases.preview, useCases.video)
            .setViewPort(checkNotNull(preview.viewPort))
            .apply {
                // A persistent recording keeps its VideoCapture when switching lenses.
                if (rate != useCases.rate) lens.standardRange?.let { range ->
                    camera2Interop { captureRequest[CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE] = range }
                }
            }
            .build()
        streaming = false
        useCases.preview.setSurfaceProvider(preview.surfaceProvider)
        try {
            warmed.cameras.provider.bindToLifecycle(owner, lens.selector, session)
        } catch (failure: RuntimeException) {
            warmed.cameras.provider.unbind(session)
            useCases.preview.setSurfaceProvider(null)
            throw failure
        }
        binding = Binding(lens, useCases, session, rate)
        capture?.let {
            Log.d(CAMERA_TAG, "Press to bind complete: ${SystemClock.uptimeMillis() - it.pressedAt} ms (${rate.fps} fps requested)")
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRecordingIfReady() {
        val current = capture ?: return
        val active = binding ?: return
        if (current.starting || current.finishing) return
        current.starting = true
        scope.launch {
            var raw: File? = null
            try {
                val files = prepareOutputFiles().await()
                if (capture !== current || current.finishing || binding !== active) return@launch
                val file = files.nextFile()
                raw = file
                val output = FileOutputOptions.Builder(file).setDurationLimitMillis(VIDEO_NOTE_LIMIT_MS).build()
                current.recording = active.useCases.video.output.prepareRecording(context, output).withAudioEnabled()
                    .asPersistentRecording().start(context.mainExecutor) { event -> handle(current, file, event) }
                raw = null
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (current.recording == null) outputFiles = null
                if (capture === current) cameraFailed(failure)
            } finally {
                raw?.let { withContext(Dispatchers.IO) { it.delete() } }
            }
        }
    }

    override fun reveal() {
        val current = capture ?: return
        if (state != null || current.finishing) return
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

    override fun discard() {
        finish(send = false, silent = true)
        failed = false
    }

    override fun cancel() = finish(send = false)

    override fun sendLocked(mode: SendMode) = finish(send = true, mode = mode)

    fun flip() {
        if (!canFlip || state?.locked != true || capture?.finishing != false || capture?.started != true) return
        val current = binding ?: return
        val warmed = checkNotNull(prepared)
        val other = warmed.cameras.lenses.first { it !== current.lens }
        unbind()
        try {
            bind(warmed, other, current.useCases)
        } catch (failure: RuntimeException) {
            Log.d(CAMERA_TAG, "Camera flip failed, restoring previous lens", failure)
            try {
                bind(warmed, current.lens, current.useCases)
            } catch (restoreFailure: RuntimeException) {
                cameraFailed(restoreFailure)
            }
        }
    }

    fun closeCamera() {
        exports.coroutineContext.cancelChildren()
        finish(send = false, silent = true)
        stopPreview()
    }

    private fun finish(send: Boolean, mode: SendMode = SendMode(), silent: Boolean = false) {
        val current = capture ?: return
        if (silent) {
            current.silent = true
            state = null
            cancelledChip = null
        }
        if (current.finishing) {
            if (!send) current.send = false
        } else {
            current.finishing = true
            current.send = send
            current.sendMode = mode
            if (send) current.sendOrigin = previewBounds()
            if (!silent) savePreviewFrame()
            state = state?.copy(finishing = true, cancelled = !send)
            if (!send && !silent) cancelledChip = state
            val recording = current.recording
            if (recording == null) {
                resetCapture(current)
                if (!silent) lingerFor()
            } else recording.stop()
        }
        if (silent) {
            stopPreview()
            releasePlayback(current)
        }
    }

    private fun handle(current: Capture, raw: File, event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                current.started = true
                Log.d(RECORD_START_TAG, "Video down to recorder start: ${SystemClock.uptimeMillis() - current.pressedAt} ms")
            }
            is VideoRecordEvent.Status -> {
                // CameraX emits a status after writing each video sample, starting at the first keyframe.
                if (!current.firstRecordedFrameReported && event.recordingStats.numBytesRecorded > 0) {
                    current.firstRecordedFrameReported = true
                    Log.d(RECORD_START_TAG, "Video down to first recorded frame: ${SystemClock.uptimeMillis() - current.pressedAt} ms")
                }
            }
            is VideoRecordEvent.Finalize -> {
                check(capture === current)
                val interrupted = !current.finishing
                val atLimit = event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED
                val shouldSend = current.send || (atLimit && interrupted)
                if (interrupted) savePreviewFrame()
                resetCapture(current)
                if (!current.silent && binding != null) lingerFor()
                if (shouldSend && (!event.hasError() || atLimit)) {
                    export(raw, current.sendMode, if (interrupted) previewBounds() else current.sendOrigin)
                } else {
                    if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA &&
                        (shouldSend || interrupted)
                    ) {
                        failed = true
                        Log.w(CAMERA_TAG, "CameraX finalize error ${event.error}", event.cause)
                    }
                    scope.launch(Dispatchers.IO) { raw.delete() }
                }
            }
        }
    }

    private fun savePreviewFrame() {
        if (capture?.started != true || !streaming) return
        try {
            // PreviewView requires the UI thread for this single surface snapshot.
            view?.bitmap?.let(camera::saveLastFrame)
        } catch (failure: RuntimeException) {
            Log.d(CAMERA_TAG, "Could not snapshot the preview", failure)
        }
    }

    private fun previewBounds(): Rect? =
        previewPosition?.takeIf { it.isAttached }?.unclippedBoundsInRoot()?.takeUnless { it.isEmpty }

    private fun export(raw: File, mode: SendMode, origin: Rect?) {
        exports.launch {
            var cropped: File? = null
            var thumbnail: File? = null
            var note: RecordedVideoNote? = null
            try {
                exportOrder.withLock {
                    withContext(Dispatchers.IO) {
                        val outputDirectory = context.recordingDirectory(environment)
                        cropped = outputDirectory.newRecordingFile("crop-", ".mp4")
                        thumbnail = outputDirectory.newRecordingFile("thumb-", ".jpg")
                    }
                    val result = prepareVideoNote(context, raw, checkNotNull(cropped), checkNotNull(thumbnail))
                    if (result != null) {
                        onSend(result, mode, origin)
                        note = result
                    }
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                failed = true
                Log.w(CAMERA_TAG, "Could not prepare video note", failure)
            } finally {
                scope.launch(Dispatchers.IO) {
                    if (raw != note?.file) raw.delete()
                    if (cropped != note?.file) cropped?.delete()
                    if (thumbnail != note?.thumbnail) thumbnail?.delete()
                }
            }
        }
    }

    private fun cameraFailed(failure: Exception) {
        Log.w(CAMERA_TAG, "Could not start video note camera", failure)
        failed = true
        finish(send = false)
        stopPreview()
    }

    private fun resetCapture(current: Capture) {
        capture = null
        state = null
        releasePlayback(current)
    }

    private fun releasePlayback(current: Capture) {
        if (!current.ownsPlayback) return
        current.ownsPlayback = false
        playback.endRecording()
    }

    private fun lingerFor() {
        linger?.cancel()
        linger = scope.launch {
            delay(RECORDING_LINGER_MS)
            if (capture == null) stopPreview()
        }
    }

    private fun unbind() {
        val current = binding ?: return
        checkNotNull(prepared).cameras.provider.unbind(current.session)
        current.useCases.preview.setSurfaceProvider(null)
        binding = null
        streaming = false
    }

    private fun stopPreview() {
        linger?.cancel()
        unbind()
        canFlip = false
    }

    private fun logFirstPreviewFrame() {
        val current = capture ?: return
        if (current.finishing || current.firstPreviewFrameReported) return
        current.firstPreviewFrameReported = true
        Log.d(RECORD_START_TAG, "Video down to first preview frame: ${SystemClock.uptimeMillis() - current.pressedAt} ms")
    }
}
