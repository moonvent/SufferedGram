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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAP_LINGER_MS = 250L
private const val RECORDING_LINGER_MS = 5_000L

@OptIn(ExperimentalPersistentRecording::class, ExperimentalCamera2Interop::class)
@Stable
internal class VideoNoteRecorder(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val camera: VideoNoteCamera,
    private val preferences: SettingsPreferences,
    private val playback: MediaPlaybackController,
    private val onSend: (RecordedVideoNote, SendMode, Rect?) -> Unit
) : NoteRecorder {
    private class Capture {
        var starting = false
        var send = false
        var sendMode = SendMode()
        var sendOrigin: Rect? = null
        var recording: Recording? = null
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
    private var view: PreviewView? = null
    var previewPosition: LayoutCoordinates? = null
    private var binding: Binding? = null
    private val rejectedSmooth = mutableSetOf<VideoNoteCamera.Lens>()
    private var linger: Job? = null
    private var pressed = false
    private var pressedAt: Long? = null
    private var boundAt: Long? = null
    private val streamObserver = Observer<PreviewView.StreamState> { stream ->
        streaming = stream == PreviewView.StreamState.STREAMING
        if (streaming) logFirstFrame()
    }

    override var state by mutableStateOf<RecordingState?>(null)
        private set
    override var failed by mutableStateOf(false)
        private set
    var previewRequest by mutableStateOf<Any?>(null)
        private set
    private val previewRequested get() = previewRequest != null
    var streaming by mutableStateOf(false)
        private set
    var canFlip by mutableStateOf(false)
        private set
    val lastFrame = camera.lastFrame

    fun warmUp() {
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
                if (previewRequested && (pressed || capture != null)) cameraFailed(failure)
                else Log.d(CAMERA_TAG, "Camera warm-up failed", failure)
            } finally {
                preparation = null
            }
        }
    }

    fun press(at: Long = SystemClock.uptimeMillis()) {
        if (capture != null || owner.lifecycle.currentState != Lifecycle.State.RESUMED) return
        linger?.cancel()
        pressed = true
        pressedAt = at
        Log.d(CAMERA_TAG, "Record pressed")
        if (!previewRequested) previewRequest = Any()
        val active = binding
        if (active != null) {
            if (active.rate != desiredRate(active.lens)) {
                unbind()
                bindIfReady(active.lens)
            } else {
                logBound(reused = true)
                if (streaming) logFirstFrame()
            }
        }
        warmUp()
        bindIfReady()
    }

    fun endPress() {
        if (!pressed) return
        pressed = false
        if (capture == null && previewRequested) lingerFor(TAP_LINGER_MS)
    }

    var cancelledChip by mutableStateOf<RecordingState?>(null)
        private set

    override fun start(locked: Boolean): Boolean {
        if (capture != null || owner.lifecycle.currentState != Lifecycle.State.RESUMED) return false
        val directStart = !pressed
        if (directStart) press()
        try {
            if (!previewRequested || !playback.beginRecording()) return false
            linger?.cancel()
            failed = false
            capture = Capture()
            cancelledChip = null
            state = RecordingState(locked = locked)
            startRecordingIfReady()
            return capture != null
        } finally {
            if (directStart) endPress()
        }
    }

    fun attach(preview: PreviewView) {
        if (!previewRequested) return
        view = preview
        preview.previewStreamState.observe(owner, streamObserver)
        preview.doOnLayout {
            if (view === preview) bindIfReady()
        }
    }

    fun detach(preview: PreviewView) {
        if (view === preview) closeCamera()
    }

    private fun desiredRate(lens: VideoNoteCamera.Lens): VideoNoteFrameRate =
        if (lens.supports60 && lens !in rejectedSmooth &&
            preferences.videoNoteFrameRate.value != VideoNoteFrameRate.Standard
        ) VideoNoteFrameRate.Smooth else VideoNoteFrameRate.Standard

    private fun bindIfReady(requestedLens: VideoNoteCamera.Lens? = null) {
        if (!previewRequested || binding != null || (!pressed && capture == null)) return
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
        logBound(reused = false, rate = rate)
    }

    @SuppressLint("MissingPermission")
    private fun startRecordingIfReady() {
        val current = capture ?: return
        val active = binding ?: return
        if (current.starting) return
        current.starting = true
        scope.launch {
            var raw: File? = null
            try {
                val file = withContext(Dispatchers.IO) { context.newRecordingFile("video-", ".mp4") }
                raw = file
                if (capture !== current || binding !== active) return@launch
                val output = FileOutputOptions.Builder(file).setDurationLimitMillis(VIDEO_NOTE_LIMIT_MS).build()
                current.recording = active.useCases.video.output.prepareRecording(context, output).withAudioEnabled()
                    .asPersistentRecording().start(context.mainExecutor) { event -> handle(current, file, event) }
                raw = null
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (capture === current) cameraFailed(failure)
            } finally {
                raw?.let { withContext(Dispatchers.IO) { it.delete() } }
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
        if (!canFlip || state?.locked != true || state?.finishing == true || state?.startedAt == null) return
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
        pressed = false
        finish(send = false)
        dropPreview()
    }

    private fun finish(send: Boolean, mode: SendMode = SendMode()) {
        val current = capture ?: return
        if (state?.finishing == true) {
            if (!send) current.send = false
            return
        }
        current.send = send
        current.sendMode = mode
        if (send) current.sendOrigin = previewBounds()
        savePreviewFrame()
        state = state?.copy(finishing = true, cancelled = !send)
        if (!send) cancelledChip = state
        val recording = current.recording
        if (recording == null) {
            resetCapture()
            if (previewRequested) lingerFor(TAP_LINGER_MS)
        } else recording.stop()
    }

    private fun handle(current: Capture, raw: File, event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> if (capture === current && state?.finishing == false) {
                state = state?.copy(startedAt = SystemClock.elapsedRealtime())
            }
            is VideoRecordEvent.Finalize -> {
                check(capture === current)
                val interrupted = state?.finishing == false
                val atLimit = event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED
                val shouldSend = current.send || (atLimit && interrupted)
                if (interrupted) savePreviewFrame()
                resetCapture()
                if (previewRequested) lingerFor(RECORDING_LINGER_MS)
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
        if (state?.startedAt == null || !streaming) return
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
                        cropped = context.newRecordingFile("crop-", ".mp4")
                        thumbnail = context.newRecordingFile("thumb-", ".jpg")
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
        dropPreview()
    }

    private fun resetCapture() {
        capture = null
        state = null
        playback.endRecording()
    }

    private fun lingerFor(duration: Long) {
        linger?.cancel()
        linger = scope.launch {
            delay(duration)
            if (capture == null && !pressed) dropPreview()
        }
    }

    private fun unbind() {
        val current = binding ?: return
        checkNotNull(prepared).cameras.provider.unbind(current.session)
        current.useCases.preview.setSurfaceProvider(null)
        binding = null
        streaming = false
    }

    private fun dropPreview() {
        linger?.cancel()
        pressed = false
        pressedAt = null
        boundAt = null
        view?.previewStreamState?.removeObserver(streamObserver)
        view = null
        previewPosition = null
        unbind()
        canFlip = false
        previewRequest = null
    }

    private fun logBound(reused: Boolean, rate: VideoNoteFrameRate? = null) {
        val press = pressedAt ?: return
        val bound = SystemClock.uptimeMillis()
        boundAt = bound
        val mode = if (reused) "reused" else "${rate?.fps} fps requested"
        Log.d(CAMERA_TAG, "Press to bind complete: ${bound - press} ms ($mode)")
    }

    private fun logFirstFrame() {
        val press = pressedAt ?: return
        val bound = boundAt ?: return
        val firstFrame = SystemClock.uptimeMillis()
        Log.d(CAMERA_TAG, "Press to first frame: ${firstFrame - press} ms (bind to frame: ${firstFrame - bound} ms)")
        pressedAt = null
        boundAt = null
    }
}
