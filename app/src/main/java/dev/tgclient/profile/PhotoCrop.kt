package dev.tgclient.profile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as GeometryRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.tgclient.R
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MaxZoom = 6f
private const val PhotoSide = 1280
private const val DecodeSide = 2560

/** How a picture lies under a square window: [zoom] 1 just covers it, [x] and [y] move the picture's centre. */
internal data class CropState(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    /** Pixels of the window per pixel of the picture. */
    fun scale(width: Int, height: Int, window: Float) = window / minOf(width, height) * zoom

    /** After a gesture around [focusX], [focusY] (from the window's centre); the picture always covers the window. */
    fun moved(
        width: Int, height: Int, window: Float, panX: Float, panY: Float, change: Float,
        focusX: Float = 0f, focusY: Float = 0f
    ): CropState {
        val next = (zoom * change).coerceIn(1f, MaxZoom)
        val factor = next / zoom
        val scale = copy(zoom = next).scale(width, height, window)
        val limitX = ((width * scale - window) / 2).coerceAtLeast(0f)
        val limitY = ((height * scale - window) / 2).coerceAtLeast(0f)
        return CropState(
            next,
            (focusX - (focusX - x) * factor + panX).coerceIn(-limitX, limitX),
            (focusY - (focusY - y) * factor + panY).coerceIn(-limitY, limitY)
        )
    }

    /** Left, top and side of the visible square in picture pixels. */
    fun square(width: Int, height: Int, window: Float): Triple<Int, Int, Int> {
        val scale = scale(width, height, window)
        val side = (window / scale).roundToInt().coerceIn(1, minOf(width, height))
        val left = (width / 2f - x / scale - side / 2f).roundToInt().coerceIn(0, width - side)
        val top = (height / 2f - y / scale - side / 2f).roundToInt().coerceIn(0, height - side)
        return Triple(left, top, side)
    }
}

private suspend fun loadPicture(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
    try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            var sample = 1
            while (maxOf(info.size.width, info.size.height) / sample > DecodeSide) sample *= 2
            decoder.setTargetSampleSize(sample)
        }
    } catch (failure: IOException) {
        Log.w("PhotoCrop", "Could not read the picture: ${failure.javaClass.simpleName} ${failure.message}")
        null
    } catch (failure: SecurityException) {
        Log.w("PhotoCrop", "No access to the picture")
        null
    }
}

private suspend fun saveSquare(context: Context, picture: Bitmap, crop: CropState, window: Float): File? =
    withContext(Dispatchers.IO) {
        val (left, top, side) = crop.square(picture.width, picture.height, window)
        val target = minOf(side, PhotoSide)
        val result = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        // JPEG has no transparency.
        android.graphics.Canvas(result).apply {
            drawColor(android.graphics.Color.WHITE)
            drawBitmap(
                picture, Rect(left, top, left + side, top + side), Rect(0, 0, target, target),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
            )
        }
        val directory = File(context.cacheDir, "profile-photo")
        try {
            directory.mkdirs()
            File.createTempFile("photo", ".jpg", directory).also { file ->
                file.outputStream().use { result.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            }
        } catch (_: IOException) {
            null
        } finally {
            result.recycle()
        }
    }

@Composable
internal fun PhotoCropDialog(uri: Uri, onFailed: () -> Unit, onDismiss: () -> Unit, onCropped: (File) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var picture by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var crop by remember(uri) { mutableStateOf(CropState()) }
    var window by remember { mutableStateOf(0f) }
    var saving by remember(uri) { mutableStateOf(false) }
    val failed by rememberUpdatedState(onFailed)
    val scope = rememberCoroutineScope()
    LaunchedEffect(uri) {
        picture = loadPicture(context, uri)
        if (picture == null) failed()
    }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(
            Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
            verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(stringResource(R.string.profile_photo_crop), Modifier.padding(16.dp), color = Color.White)
            val current = picture
            val description = stringResource(R.string.profile_photo_crop_description)
            Box(
                Modifier.weight(1f, fill = false).widthIn(max = 560.dp).fillMaxWidth().aspectRatio(1f).clipToBounds()
                    .onSizeChanged { window = it.width.toFloat() }.semantics { contentDescription = description },
                contentAlignment = Alignment.Center
            ) {
                if (current == null) CircularProgressIndicator() else {
                    val image = remember(current) { current.asImageBitmap() }
                    Canvas(Modifier.fillMaxSize().pointerInput(current) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            crop = crop.moved(
                                current.width, current.height, size.width.toFloat(), pan.x, pan.y, zoom,
                                centroid.x - size.width / 2f, centroid.y - size.height / 2f
                            )
                        }
                    }) {
                        val (left, top, side) = crop.square(current.width, current.height, size.width)
                        drawImage(
                            image, IntOffset(left, top), IntSize(side, side),
                            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                            filterQuality = FilterQuality.Medium
                        )
                        drawPath(Path().apply {
                            fillType = PathFillType.EvenOdd
                            addRect(GeometryRect(Offset.Zero, size))
                            addOval(GeometryRect(Offset.Zero, size))
                        }, Color.Black.copy(alpha = 0.55f))
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.message_actions_cancel)) }
                Button(enabled = current != null && window > 0f && !saving, onClick = {
                    if (current != null) {
                        saving = true
                        scope.launch {
                            val file = saveSquare(context, current, crop, window)
                            saving = false
                            if (file == null) failed() else onCropped(file)
                        }
                    }
                }) { Text(stringResource(R.string.profile_photo_set)) }
            }
        }
    }
}
