package dev.tgclient.media

import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.os.SystemClock
import android.util.Log
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.core.Camera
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
import dev.tgclient.td.AccountSlot
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val RECORDING_LINGER_MS = 5_000L
private const val ZOOM_RETURN_MS = 300L

@OptIn(ExperimentalPersistentRecording::class, ExperimentalCamera2Interop::class)
@Stable
internal class VideoNoteRecorder(
    private val context: Context,
    private val slot: AccountSlot,
    private val owner: LifecycleOwner,
    private val camera: VideoNoteCamera,
    private val preferences: SettingsPreferences,
    private val playback: MediaPlaybackController,
    /** Called as soon as the user sends. The file follows, or null when there is nothing to send. */
    private val onSend: (Deferred<File?>, SendMode, Rect?) -> Unit
) : NoteRecorder {
    private class Capture(val pressedAt: Long) {
        var starting = false
        var started = false
        var pauseRequested = false
        var firstPreviewFrameReported = false
        var firstRecordedFrameReported = false
        var audio: VideoNoteAudio? = null
        var audioStopped: Deferred<Boolean>? = null
        var finishing = false
        var silent = false
        var ownsPlayback = true
        var send = false
        var delivery: CompletableDeferred<File?>? = null
        var recording: Recording? = null
        var reviewing = false
        var reviewFile: File? = null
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
        val rate: VideoNoteFrameRate,
        val camera: Camera,
        val zoomRange: Range<Float>
    )

    // Finalize notifications and file cleanup can outlive the preview and the chat.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioWorker = Dispatchers.IO.limitedParallelism(1)
    /** One at a time: a short recording must not overtake a long one sent before it. */
    private val muxWorker = Dispatchers.IO.limitedParallelism(1)
    private var capture: Capture? = null
    private var preparation: Job? = null
    private var prepared: PreparedCamera? = null
    private var outputFiles: Deferred<OutputFiles>? = null
    private var view: PreviewView? = null
    var previewPosition: LayoutCoordinates? = null
    private var binding: Binding? = null
    private val rejectedSmooth = mutableSetOf<VideoNoteCamera.Lens>()
    /** What the user chose during this recording. Flipping back to a lens returns to it. */
    private val zooms = mutableMapOf<VideoNoteCamera.Lens, Float>()
    private var zoomReturn: Job? = null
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
    var canPause by mutableStateOf(false)
        private set
    /** Null while no camera is open. */
    var zoom by mutableStateOf<Float?>(null)
        private set
    val zoomRange: Range<Float>? get() = binding?.zoomRange
    val reviewing get() = capture?.reviewFile != null
    var selectedMicrophone by mutableStateOf(VoiceMicrophone.Automatic)
        private set
    var microphoneUnavailable by mutableStateOf(false)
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
        OutputFiles(context.recordingDirectory(slot).apply { mkdirs() }, UUID.randomUUID())
    }.also { outputFiles = it }

    var cancelledChip by mutableStateOf<RecordingState?>(null)
        private set

    override fun start(pressedAt: Long): Boolean {
        if (capture != null || owner.lifecycle.currentState != Lifecycle.State.RESUMED || !playback.beginRecording()) {
            return false
        }
        linger?.cancel()
        zooms.clear()
        val current = Capture(pressedAt)
        capture = current
        failed = false
        microphoneUnavailable = false
        selectedMicrophone = preferences.voiceMicrophone.value ?: VoiceMicrophone.Automatic
        cancelledChip = null
        val active = binding
        if (active != null) {
            if (active.rate != desiredRate(active.lens)) {
                unbind()
                bindIfReady(active.lens)
            } else {
                applyZoom(active, startZoom(active.lens))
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
            .camera2Interop {
                // A persistent recording keeps its VideoCapture when switching lenses.
                if (rate != useCases.rate) lens.standardRange?.let { range ->
                    captureRequest[CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE] = range
                }
                // Sharpening draws thin lines along contrasting edges, such as letters, and a picture this small shows them.
                if (lens.canSkipSharpening) captureRequest[CaptureRequest.EDGE_MODE] = CaptureRequest.EDGE_MODE_OFF
            }
            .build()
        streaming = false
        useCases.preview.setSurfaceProvider(preview.surfaceProvider)
        val opened = try {
            warmed.cameras.provider.bindToLifecycle(owner, lens.selector, session)
        } catch (failure: RuntimeException) {
            warmed.cameras.provider.unbind(session)
            useCases.preview.setSurfaceProvider(null)
            throw failure
        }
        val zoomState = opened.cameraInfo.zoomState.value
        val bound = Binding(
            lens, useCases, session, rate, opened, Range(zoomState?.minZoomRatio ?: 1f, zoomState?.maxZoomRatio ?: 1f)
        )
        binding = bound
        applyZoom(bound, startZoom(lens))
        capture?.let {
            Log.d(CAMERA_TAG, "Press to bind complete: ${SystemClock.uptimeMillis() - it.pressedAt} ms (${rate.fps} fps requested)")
        }
    }

    private fun startZoom(lens: VideoNoteCamera.Lens): Float =
        zooms[lens] ?: if (lens.front) preferences.videoNoteFrontZoom.value?.ratio ?: 1f else 1f

    /** Zooms and stays there. */
    fun zoomTo(ratio: Float) {
        val active = zoomable() ?: return
        zoomReturn?.cancel()
        applyZoom(active, ratio)
        zoom?.let { zooms[active.lens] = it }
    }

    /** Zooms while fingers are on the circle; [endZoomGesture] goes back. */
    fun zoomBy(factor: Float) {
        val active = zoomable() ?: return
        zoomReturn?.cancel()
        zoom?.let { applyZoom(active, it * factor) }
    }

    fun endZoomGesture() {
        val active = zoomable() ?: return
        val from = zoom ?: return
        val target = active.zoomRange.clamp(startZoom(active.lens))
        zoomReturn?.cancel()
        zoomReturn = scope.launch {
            val started = SystemClock.uptimeMillis()
            while (binding === active && zoomable() != null) {
                val progress = (SystemClock.uptimeMillis() - started).toFloat() / ZOOM_RETURN_MS
                applyZoom(active, zoomOnTheWayBack(from, target, progress))
                if (progress >= 1f) break
                delay(16)
            }
        }
    }

    private fun zoomable(): Binding? = binding.takeIf { state != null && capture?.finishing == false }

    private fun applyZoom(active: Binding, ratio: Float) {
        val wanted = active.zoomRange.clamp(ratio)
        if (wanted == zoom) return
        zoom = wanted
        active.camera.cameraControl.setZoomRatio(wanted)
    }

    private fun startRecordingIfReady() {
        val current = capture ?: return
        val active = binding ?: return
        if (current.starting || current.finishing) return
        current.starting = true
        scope.launch {
            var raw: File? = null
            var pendingAudio: VideoNoteAudio? = null
            try {
                val files = prepareOutputFiles().await()
                if (capture !== current || current.finishing || binding !== active) return@launch
                val file = files.nextFile()
                raw = file
                val audioFile = files.nextFile()
                val microphone = selectedMicrophone
                pendingAudio = withContext(audioWorker) { VideoNoteAudio.start(context, audioFile, microphone) }
                if (capture !== current || current.finishing || binding !== active) return@launch
                current.audio = pendingAudio
                pendingAudio = null
                if (selectedMicrophone != microphone) selectMicrophone(selectedMicrophone)
                val output = FileOutputOptions.Builder(file).build()
                current.recording = active.useCases.video.output.prepareRecording(context, output)
                    .asPersistentRecording().start(context.mainExecutor) { event -> handle(current, file, event) }
                raw = null
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (capture === current) {
                    microphoneUnavailable = failure is VideoNoteAudio.Unavailable
                    cameraFailed(failure)
                }
            } finally {
                pendingAudio?.let { audio -> withContext(audioWorker) { audio.stop(); audio.file.delete() } }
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

    fun togglePause() {
        val current = capture ?: return
        if (!canPause) return
        current.pauseRequested = state?.pausedAt == null
        applyPauseRequest(current)
    }

    fun pause() {
        val current = capture?.takeUnless { it.finishing } ?: return
        lock()
        current.pauseRequested = true
        applyPauseRequest(current)
    }

    private fun applyPauseRequest(current: Capture) {
        val visible = state?.takeIf { it.locked && !it.finishing } ?: return
        val recording = current.recording ?: return
        if (!canPause || current.pauseRequested == (visible.pausedAt != null)) return
        canPause = false
        if (current.pauseRequested) recording.pause() else recording.resume()
    }

    private fun setAudioPaused(current: Capture, paused: Boolean) {
        val audio = current.audio ?: return
        if (current.finishing) return
        val now = SystemClock.uptimeMillis()
        scope.launch {
            try {
                withContext(audioWorker) { audio.setPaused(paused) }
            } catch (failure: RuntimeException) {
                if (failure is CancellationException) throw failure
                if (capture === current && !current.finishing) cameraFailed(failure)
                return@launch
            }
            if (capture === current && !current.finishing) {
                state = state?.withPause(paused, now)
                canPause = true
                applyPauseRequest(current)
            }
        }
    }

    fun selectMicrophone(microphone: VoiceMicrophone) {
        val current = capture ?: return
        if (current.finishing) return
        selectedMicrophone = microphone
        val audio = current.audio ?: return
        scope.launch {
            val applied = withContext(audioWorker) { audio.select(microphone) }
            if (capture === current && selectedMicrophone == microphone && !current.finishing) microphoneUnavailable = !applied
        }
    }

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

    fun interrupt() {
        val current = capture ?: return
        if (current.finishing) return
        if (current.recording == null) {
            discard()
            return
        }
        lock()
        current.reviewing = true
        state = state?.withPause(true, SystemClock.uptimeMillis())
        finish(send = false)
    }

    fun closeCamera() {
        if (capture?.send != true) finish(send = false, silent = true)
        stopPreview()
    }

    private fun finish(send: Boolean, mode: SendMode = SendMode(), silent: Boolean = false) {
        val current = capture ?: return
        current.reviewFile?.let { raw ->
            resetCapture(current)
            if (send) onSend(CompletableDeferred(raw), mode, null)
            else scope.launch(Dispatchers.IO) { raw.delete() }
            return
        }
        if (silent) {
            current.silent = true
            state = null
            cancelledChip = null
        }
        if (current.finishing) {
            if (!send) {
                current.send = false
                current.reviewing = false
            }
        } else {
            current.finishing = true
            canPause = false
            current.send = send
            val origin = if (send) previewBounds() else null
            if (!silent) savePreviewFrame()
            val cancelled = !send && !current.reviewing
            state = state?.copy(finishing = true, cancelled = cancelled)
            if (cancelled && !silent) cancelledChip = state
            val recording = current.recording
            if (recording == null) {
                val stopped = stopAudio(current)
                resetCapture(current)
                current.audio?.let { audio -> scope.launch(Dispatchers.IO) { stopped?.await(); audio.file.delete() } }
                if (!silent) lingerFor()
            } else {
                recording.stop()
                stopAudio(current)
                if (send) {
                    // Closing the file and adding the sound takes seconds. The composer is free meanwhile.
                    state = null
                    onSend(CompletableDeferred<File?>().also { current.delivery = it }, mode, origin)
                }
            }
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
                canPause = !current.finishing
                applyPauseRequest(current)
                Log.d(RECORD_START_TAG, "Video down to recorder start: ${SystemClock.uptimeMillis() - current.pressedAt} ms")
            }
            is VideoRecordEvent.Status -> {
                // CameraX emits a status after writing each video sample, starting at the first keyframe.
                if (!current.firstRecordedFrameReported && event.recordingStats.numBytesRecorded > 0) {
                    current.firstRecordedFrameReported = true
                    Log.d(RECORD_START_TAG, "Video down to first recorded frame: ${SystemClock.uptimeMillis() - current.pressedAt} ms")
                }
            }
            is VideoRecordEvent.Pause -> setAudioPaused(current, true)
            is VideoRecordEvent.Resume -> setAudioPaused(current, false)
            is VideoRecordEvent.Finalize -> {
                finalize(current, raw, event)
            }
        }
    }

    private fun finalize(current: Capture, raw: File, event: VideoRecordEvent.Finalize) {
        check(capture === current)
        val interrupted = !current.finishing
        val duration = event.recordingStats.recordedDurationNanos
        val sourceStopped = event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
        val valid = duration >= 1_000_000_000L && (!event.hasError() || sourceStopped)
        current.recording = null
        current.finishing = true
        canPause = false
        current.reviewing = current.reviewing || interrupted && sourceStopped
        state = state?.copy(finishing = true)
        val stopped = stopAudio(current)
        val audio = current.audio
        val wanted = current.send || current.reviewing
        scope.launch {
            val ready = stopped?.await() == true
            // The camera and the microphone are done, so the next recording need not wait for this file.
            val released = !current.reviewing
            if (released) releaseCapture(current)
            val output = withContext(muxWorker) {
                try {
                    if (valid && ready && wanted && audio != null) muxRecording(raw, audio, duration)
                    else null
                } finally {
                    raw.delete()
                    audio?.file?.delete()
                }
            }
            if (current.reviewing && output != null) {
                current.reviewFile = output
                state = (state ?: RecordingState(current.pressedAt)).let {
                    it.copy(locked = true, finishing = false, pausedAt = it.pausedAt ?: SystemClock.uptimeMillis())
                }
                stopPreview()
                return@launch
            }
            if (!released) releaseCapture(current)
            val delivery = current.delivery?.takeIf { current.send }
            if (delivery == null && output != null) scope.launch(Dispatchers.IO) { output.delete() }
            current.delivery?.complete(output.takeIf { delivery != null })
            val cameraError = event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA
            if ((valid && output == null && (current.send || current.reviewing)) ||
                (cameraError && (current.send || current.reviewing || interrupted))
            ) {
                failed = true
                Log.w(CAMERA_TAG, "Video note finalize error ${event.error}", event.cause)
            }
        }
    }

    private fun releaseCapture(current: Capture) {
        resetCapture(current)
        if (!current.silent && binding != null) lingerFor()
    }

    private fun stopAudio(current: Capture): Deferred<Boolean>? {
        val audio = current.audio ?: return null
        return current.audioStopped ?: scope.async(audioWorker) { audio.stop() }.also { current.audioStopped = it }
    }

    private fun muxRecording(video: File, audio: VideoNoteAudio, duration: Long): File? {
        val output = File(video.parentFile, "${video.nameWithoutExtension}-muxed.mp4")
        return try {
            muxVideoNoteAudio(video, audio.file, output, duration / 1000)
            output
        } catch (failure: Exception) {
            output.delete()
            Log.w(CAMERA_TAG, "Could not combine the video and microphone recording", failure)
            null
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

    private fun cameraFailed(failure: Exception) {
        Log.w(CAMERA_TAG, "Could not start video note camera", failure)
        failed = true
        finish(send = false)
        stopPreview()
    }

    private fun resetCapture(current: Capture) {
        capture = null
        state = null
        canPause = false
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
        zoom = null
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
