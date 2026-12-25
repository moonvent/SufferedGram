package dev.tgclient.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.AtomicFile
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import dev.tgclient.td.AccountSlot
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val CAMERA_TAG = "TgCamera"
internal const val VIDEO_NOTE_SIZE = 384

/** A minute of it with sound stays well below [VIDEO_NOTE_MAX_BYTES]. */
internal const val VIDEO_NOTE_BITRATE = 1_200_000

internal enum class VideoNoteFrameRate(val fps: Int) {
    Standard(30), Smooth(60)
}

/** How close the front camera starts. The lens sees more than the phone's own camera app may show. */
internal enum class VideoNoteFrontZoom(val ratio: Float) {
    Widest(1f), Closer(1.2f), Close(1.5f), Closest(2f)
}

private val qualityOrder = listOf(Quality.SD, Quality.HD, Quality.FHD, Quality.UHD)
private val lenses = listOf(CameraSelector.DEFAULT_FRONT_CAMERA, CameraSelector.DEFAULT_BACK_CAMERA)
internal val videoNoteCameraLimiter = CameraSelector.Builder().addCameraFilter { cameras ->
    lenses.mapNotNull { it.filter(cameras).firstOrNull() }
}.build()

internal class VideoNoteUseCases(val rate: VideoNoteFrameRate) {
    val preview = Preview.Builder().setResolutionSelector(
        ResolutionSelector.Builder().setResolutionStrategy(
            // The circle fills most of the screen's width, where the 480 pixels that are recorded look rough.
            ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
        ).build()
    ).build()

    val video = VideoCapture.Builder(
        // Left to itself, CameraX takes the bitrate of the phone's camera profile: too much for a minute at 60 fps.
        Recorder.Builder().setQualitySelector(QualitySelector.fromOrderedList(qualityOrder))
            .setTargetVideoEncodingBitRate(VIDEO_NOTE_BITRATE).build()
    ).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
        .setTargetFrameRate(Range(rate.fps, rate.fps))
        .build()
}

internal class VideoNoteCamera(
    private val context: Context,
    slot: AccountSlot,
    private val scope: CoroutineScope
) {
    class Lens(val selector: CameraSelector, val supports60: Boolean, val standardRange: Range<Int>?, val canSkipSharpening: Boolean) {
        val front get() = selector == CameraSelector.DEFAULT_FRONT_CAMERA
    }

    class Cameras(val provider: ProcessCameraProvider, val lenses: List<Lens>) {
        val supports60 get() = lenses.any { it.supports60 }
    }

    suspend fun hasFront(): Boolean = try {
        available().lenses.any { it.front }
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        false
    }

    private val discovery = Mutex()
    private var cameras: Cameras? = null
    private val frameIo = Dispatchers.IO.limitedParallelism(1)
    private var frameLoaded = false
    private val lastFrameFile by lazy {
        AtomicFile(File(context.filesDir, "${slot.localName("video-note-preview")}.jpg"))
    }
    private val mutableLastFrame = MutableStateFlow<Bitmap?>(null)
    val lastFrame = mutableLastFrame.asStateFlow()

    suspend fun available(): Cameras = withContext(Dispatchers.Default) {
        discovery.withLock {
            cameras ?: discover().also { cameras = it }
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private suspend fun discover(): Cameras {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val available = lenses.filter { it.filter(provider.availableCameraInfos).isNotEmpty() }
        val smooth = VideoNoteUseCases(VideoNoteFrameRate.Smooth)
        val session = SessionConfig(smooth.preview, smooth.video)
        return Cameras(provider, available.map { selector ->
            val info = provider.getCameraInfo(selector)
            val ranges = info.supportedFrameRateRanges
            val sixty = Range(60, 60)
            val supports60 = sixty in ranges && runCatching {
                val capabilities = Recorder.getVideoCapabilities(info)
                val supported = capabilities.getSupportedQualities(DynamicRange.SDR)
                val quality = qualityOrder.firstOrNull { it in supported }
                val resolution = quality?.let { capabilities.getResolution(it, DynamicRange.SDR) }
                resolution != null && minOf(resolution.width, resolution.height) >= VIDEO_NOTE_SIZE &&
                    sixty in info.getSupportedFrameRateRanges(session)
            }.onFailure { Log.d(CAMERA_TAG, "Could not query 60 fps session support", it) }.getOrDefault(false)
            val standardRange = ranges.filter { it.upper <= VideoNoteFrameRate.Standard.fps }
                .maxWithOrNull(compareBy({ it.upper }, { it.lower }))
            Log.d(CAMERA_TAG, "Lens ${info.lensFacing}: AE ranges $ranges, 60 fps video note support $supports60")
            val edgeModes = Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
            Lens(selector, supports60, standardRange, edgeModes?.contains(CaptureRequest.EDGE_MODE_OFF) == true)
        })
    }

    suspend fun supports60(): Boolean = try {
        available().supports60
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        Log.d(CAMERA_TAG, "Could not query video note cameras", failure)
        false
    }

    fun loadLastFrame() {
        scope.launch(frameIo) {
            if (frameLoaded) return@launch
            frameLoaded = true
            try {
                mutableLastFrame.value = lastFrameFile.openRead().use { BitmapFactory.decodeStream(it) }
            } catch (_: IOException) {
                // A fresh install has no previous frame.
            }
        }
    }

    fun saveLastFrame(frame: Bitmap) {
        scope.launch(frameIo) {
            var small: Bitmap? = null
            try {
                small = Bitmap.createScaledBitmap(frame, 128, 128, true)
                val stream = lastFrameFile.startWrite()
                try {
                    if (!small.compress(Bitmap.CompressFormat.JPEG, 75, stream)) throw IOException("Could not encode preview")
                    lastFrameFile.finishWrite(stream)
                } catch (failure: Exception) {
                    lastFrameFile.failWrite(stream)
                    throw failure
                }
                frameLoaded = true
                mutableLastFrame.value = small
            } catch (failure: IOException) {
                Log.d(CAMERA_TAG, "Could not save final preview frame", failure)
            } finally {
                if (frame !== mutableLastFrame.value) frame.recycle()
                if (small !== frame && small !== mutableLastFrame.value) small?.recycle()
            }
        }
    }
}
