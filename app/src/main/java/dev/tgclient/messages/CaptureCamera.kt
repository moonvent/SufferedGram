package dev.tgclient.messages

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.text.format.DateUtils
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MirrorMode
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.video.AudioConfig
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.tgclient.R
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.ui.grouped
import java.io.File
import java.io.IOException
import kotlinx.coroutines.launch

private const val maxWaitingShots = 3
private val recordingRed = Color(0xFFD32F2F)

/** One visit to the camera: takes any number of photos and videos and keeps them in [directory]. */
private class Shooting(
    private val context: Context,
    private val directory: File,
    video: Boolean,
    /** Told when the microphone is needed and when it is free again. */
    private val onRecording: (Boolean) -> Unit
) {
    val controller = LifecycleCameraController(context).apply {
        setEnabledUseCases(if (video) CameraController.VIDEO_CAPTURE else CameraController.IMAGE_CAPTURE)
        imageCaptureMode = ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
        videoCaptureQualitySelector = QualitySelector.fromOrderedList(
            listOf(Quality.FHD, Quality.HD, Quality.SD), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
        )
        videoCaptureMirrorMode = MirrorMode.MIRROR_MODE_ON_FRONT_ONLY
    }
    private val main = ContextCompat.getMainExecutor(context)
    var shots by mutableStateOf(emptyList<AttachmentSource.Copied>())
        private set
    var waiting by mutableIntStateOf(0)
        private set
    var ready by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var canFlip by mutableStateOf(false)
        private set
    var hasFlash by mutableStateOf(false)
        private set
    var flash by mutableIntStateOf(ImageCapture.FLASH_MODE_OFF)
        private set
    var video by mutableStateOf(video)
        private set
    /** Length of the video that is being recorded, in seconds. */
    var recorded by mutableStateOf<Long?>(null)
        private set
    private var recording: Recording? = null
    private var closed = false

    fun open(owner: LifecycleOwner, onUnavailable: () -> Unit) {
        val started = controller.initializationFuture
        started.addListener({
            if (closed) return@addListener
            try {
                started.get()
                val back = controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                val front = controller.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                check(back || front) { "No camera" }
                canFlip = back && front
                controller.cameraSelector = if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                controller.bindToLifecycle(owner)
                selected()
                ready = true
            } catch (failure: Exception) {
                Log.d("TgCamera", "Photo camera is unavailable", failure)
                onUnavailable()
            }
        }, main)
    }

    private fun selected() {
        hasFlash = controller.cameraInfo?.hasFlashUnit() == true
    }

    fun flip() {
        val front = controller.cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA
        controller.cameraSelector = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        selected()
    }

    /** Photos and videos take turns: not every camera can prepare for both at once. */
    fun select(video: Boolean) {
        if (video == this.video || waiting > 0) return
        this.video = video
        flash = ImageCapture.FLASH_MODE_OFF
        controller.imageCaptureFlashMode = flash
        if (ready) controller.enableTorch(false)
        controller.setEnabledUseCases(if (video) CameraController.VIDEO_CAPTURE else CameraController.IMAGE_CAPTURE)
    }

    fun nextFlash() {
        if (video) {
            flash = if (flash == ImageCapture.FLASH_MODE_OFF) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
            controller.enableTorch(flash == ImageCapture.FLASH_MODE_ON)
            return
        }
        flash = when (flash) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        controller.imageCaptureFlashMode = flash
    }

    /** False while the camera is still busy with the photos before this one. */
    fun shoot(): Boolean {
        if (!ready || waiting >= maxWaitingShots) return false
        val file = try {
            File.createTempFile("capture-", ".jpg", directory)
        } catch (_: IOException) {
            failed = true
            return false
        }
        // A selfie looks as it did on the screen, like in a round video.
        val metadata = ImageCapture.Metadata().apply {
            isReversedHorizontal = controller.cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA
        }
        waiting++
        failed = false
        val options = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()
        try {
            controller.takePicture(options, main, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    waiting--
                    if (closed) file.delete() else shots = shots + AttachmentSource.Copied(file, "image/jpeg", capture = true)
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.d("TgCamera", "Photo failed", exception)
                    waiting--
                    failed = true
                    file.delete()
                }
            })
        } catch (failure: IllegalStateException) {
            Log.d("TgCamera", "Photo failed", failure)
            waiting--
            failed = true
            file.delete()
            return false
        }
        return true
    }

    @SuppressLint("MissingPermission") // [sound] is the answer to that question.
    fun record(sound: Boolean) {
        if (!ready || waiting > 0) return
        val file = try {
            File.createTempFile("capture-", ".mp4", directory)
        } catch (_: IOException) {
            failed = true
            return
        }
        waiting++
        failed = false
        recorded = 0
        onRecording(true)
        try {
            recording = controller.startRecording(FileOutputOptions.Builder(file).build(), AudioConfig.create(sound), main) { event ->
                if (event is VideoRecordEvent.Finalize) recorded(file, event)
                else if (recorded != null) recorded = event.recordingStats.recordedDurationNanos / 1_000_000_000L
            }
        } catch (failure: IllegalStateException) {
            Log.d("TgCamera", "Recording failed", failure)
            finishRecording()
            failed = true
            file.delete()
        }
    }

    fun stopRecording() {
        recording?.stop()
    }

    private fun recorded(file: File, event: VideoRecordEvent.Finalize) {
        // Leaving the app or a full disk ends a video early, but what is there can be played.
        val usable = !event.hasError() || event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE ||
            event.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE
        if (closed) file.delete()
        else if (usable && file.length() > 0 && event.recordingStats.recordedDurationNanos > 0) {
            shots = shots + AttachmentSource.Copied(file, "video/mp4", capture = true)
        } else {
            Log.d("TgCamera", "Recording failed: ${event.error}", event.cause)
            failed = true
            file.delete()
        }
        finishRecording()
    }

    private fun finishRecording() {
        recording = null
        recorded = null
        waiting--
        onRecording(false)
    }

    fun close(keep: Boolean) {
        closed = true
        recording?.stop()
        controller.unbind()
        if (!keep) shots.forEach { it.file.delete() }
    }
}

/** The camera over the chat. It stays open for as many photos and videos as wanted; leaving it in any way keeps them. */
@Composable
internal fun CaptureCameraDialog(
    directory: File, photosAllowed: Boolean, videosAllowed: Boolean, onRecording: (Boolean) -> Unit,
    onUnavailable: () -> Unit, onDone: (List<AttachmentSource.Copied>) -> Unit
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val shooting = remember(directory) {
        Shooting(context.applicationContext, directory, video = !photosAllowed, onRecording = onRecording)
    }
    val unavailable by rememberUpdatedState(onUnavailable)
    val done by rememberUpdatedState(onDone)
    var sound by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { sound = it }
    LaunchedEffect(shooting.video) {
        if (shooting.video && !sound) microphone.launch(Manifest.permission.RECORD_AUDIO)
    }
    var leaving by remember { mutableStateOf(false) }
    var delivered by remember { mutableStateOf(false) }
    DisposableEffect(shooting, owner) {
        shooting.open(owner) { unavailable() }
        onDispose { shooting.close(keep = delivered) }
    }
    LaunchedEffect(leaving, shooting.waiting) {
        if (leaving) shooting.stopRecording()
        if (leaving && shooting.waiting == 0) {
            delivered = true
            done(shooting.shots)
        }
    }
    Dialog({ leaving = true }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val scope = rememberCoroutineScope()
        val recorded = shooting.recorded
        DisposableEffect(view, recorded != null) {
            view.keepScreenOn = recorded != null
            onDispose { view.keepScreenOn = false }
        }
        val blink = remember { Animatable(0f) }
        val reduceMotion = LocalReduceMotion.current
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { leaving = true }) {
                    Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), tint = Color.White)
                }
                Spacer(Modifier.weight(1f))
                if (recorded != null) Text(
                    DateUtils.formatElapsedTime(recorded),
                    Modifier.background(recordingRed, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                    color = Color.White
                )
                Spacer(Modifier.weight(1f))
                if (shooting.hasFlash) {
                    val mode = stringResource(when (shooting.flash) {
                        ImageCapture.FLASH_MODE_AUTO -> R.string.camera_flash_auto
                        ImageCapture.FLASH_MODE_ON -> R.string.camera_flash_on
                        else -> R.string.camera_flash_off
                    })
                    val label = stringResource(R.string.camera_flash, mode)
                    TextButton(
                        onClick = shooting::nextFlash, modifier = Modifier.semantics { contentDescription = label },
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
                    ) {
                        Icon(painterResource(R.drawable.ic_flash), null, Modifier.size(20.dp))
                        Text(mode, Modifier.padding(start = 6.dp))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = {
                        PreviewView(it).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            // The whole photo is in sight, not a part of it that happens to fit the screen.
                            scaleType = PreviewView.ScaleType.FIT_CENTER
                            controller = shooting.controller
                        }
                    },
                    onRelease = { it.controller = null },
                    modifier = Modifier.fillMaxSize()
                )
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = blink.value }.background(Color.Black))
                if (!shooting.ready) CircularProgressIndicator(color = Color.White)
                val notice = when {
                    shooting.failed -> R.string.camera_shot_failed
                    shooting.video && !sound -> R.string.camera_no_sound
                    else -> null
                }
                if (notice != null) Text(
                    stringResource(notice),
                    Modifier.align(Alignment.BottomCenter).padding(12.dp)
                        .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp)).padding(8.dp),
                    color = Color.White
                )
            }
            val strip = rememberLazyListState()
            LaunchedEffect(shooting.shots.size) {
                if (shooting.shots.isNotEmpty()) strip.scrollToItem(shooting.shots.lastIndex)
            }
            LazyRow(
                Modifier.fillMaxWidth().height(72.dp).padding(vertical = 8.dp), strip,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
            ) {
                items(shooting.shots, key = { it.file.name }) { shot ->
                    AttachmentPicture(shot, 160, Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)))
                }
            }
            if (photosAllowed && videosAllowed) Row(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp)) {
                for (video in listOf(false, true)) {
                    val selected = shooting.video == video
                    Text(
                        stringResource(if (video) R.string.camera_video else R.string.camera_photo),
                        Modifier.clip(CircleShape)
                            .background(if (selected) Color.White.copy(alpha = 0.2f) else Color.Transparent)
                            .selectable(selected, enabled = shooting.waiting == 0, role = Role.Tab) { shooting.select(video) }
                            .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 24.dp),
                        color = Color.White.copy(alpha = if (selected) 1f else 0.7f)
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (shooting.canFlip) IconButton(onClick = shooting::flip, enabled = shooting.waiting == 0) {
                        Icon(
                            painterResource(R.drawable.ic_flip_camera), stringResource(R.string.camera_flip),
                            Modifier.size(28.dp), tint = Color.White
                        )
                    }
                }
                val shoot = stringResource(when {
                    !shooting.video -> R.string.camera_shoot
                    recorded == null -> R.string.camera_record
                    else -> R.string.camera_stop
                })
                val inset by animateDpAsState(if (recorded != null) 14.dp else 0.dp, label = "shutter")
                val corner by animateDpAsState(if (recorded != null) 6.dp else 30.dp, label = "shutter")
                Box(
                    Modifier.size(76.dp).border(4.dp, Color.White, CircleShape).clip(CircleShape)
                        .clickable(enabled = shooting.ready && !leaving, role = Role.Button) {
                            if (shooting.video) {
                                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                if (recorded == null) shooting.record(sound) else shooting.stopRecording()
                            } else if (shooting.shoot()) {
                                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                if (!reduceMotion) scope.launch {
                                    blink.snapTo(0.8f)
                                    blink.animateTo(0f, tween(160))
                                }
                            }
                        }
                        .semantics { contentDescription = shoot }
                        .padding(8.dp + inset)
                        .background(
                            (if (shooting.video) recordingRed else Color.White).copy(alpha = if (shooting.ready && !leaving) 1f else 0.4f),
                            RoundedCornerShape(corner)
                        )
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val count = shooting.shots.size + if (recorded == null) shooting.waiting else 0
                    if (leaving) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 2.dp)
                    else if (count > 0 && recorded == null) Button(onClick = { leaving = true }) {
                        Text(stringResource(R.string.camera_done, count.grouped()), maxLines = 1)
                    }
                }
            }
        }
    }
}
