package dev.tgclient.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal const val VIDEO_NOTE_LIMIT_MS = 60_000L
internal const val VIDEO_NOTE_THUMBNAIL_SIZE = 90

internal data class RecordedVideoNote(val file: File, val thumbnail: File, val duration: Int, val length: Int)

private data class VideoInfo(val width: Int, val height: Int, val durationMs: Long, val frames: Int?) {
    val squareForVideoNote get() = width == height && width in VIDEO_NOTE_SIZE..640
    val fps get() = frames?.takeIf { durationMs > 0 }?.let { (it * 1000.0 / durationMs).roundToInt() }
}

private fun File.videoInfo() = MediaMetadataRetriever().use { retriever ->
    retriever.setDataSource(absolutePath)
    VideoInfo(
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0,
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0,
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull()
    )
}

// The caller owns all three files until this returns a finished note.
internal suspend fun prepareVideoNote(
    context: Context, raw: File, cropped: File, thumbnail: File
): RecordedVideoNote? {
    val captured = withContext(Dispatchers.IO) { raw.videoInfo() }
    Log.d(CAMERA_TAG, "CameraX recorded ${captured.width}x${captured.height}, ${captured.fps ?: "unknown"} fps")
    if (captured.durationMs < 1000) return null
    val needsCrop = !captured.squareForVideoNote
    if (needsCrop) {
        val started = SystemClock.elapsedRealtime()
        cropVideoNote(context, raw, cropped)
        Log.d(CAMERA_TAG, "Square crop took ${SystemClock.elapsedRealtime() - started} ms")
    }
    return withContext(Dispatchers.IO) {
        val file = if (needsCrop) cropped else raw
        val result = if (needsCrop) cropped.videoInfo() else captured
        check(result.squareForVideoNote)
        if (result.durationMs < 1000) return@withContext null
        val path = if (needsCrop) "Transformer" else "CameraX ViewPort"
        Log.d(CAMERA_TAG, "$path output ${result.width}x${result.height}, ${result.fps ?: "unknown"} fps")
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(file.absolutePath)
            val frame = retriever.getScaledFrameAtTime(
                0, MediaMetadataRetriever.OPTION_CLOSEST, VIDEO_NOTE_THUMBNAIL_SIZE, VIDEO_NOTE_THUMBNAIL_SIZE
            ) ?: throw IOException("Video note has no first frame")
            try {
                thumbnail.outputStream().use { stream ->
                    if (!frame.compress(Bitmap.CompressFormat.JPEG, 85, stream)) throw IOException("Could not encode thumbnail")
                }
            } finally {
                frame.recycle()
            }
        }
        RecordedVideoNote(file, thumbnail, (result.durationMs / 1000.0).roundToInt().coerceIn(1, 60), result.width)
    }
}

@OptIn(UnstableApi::class)
private suspend fun cropVideoNote(context: Context, input: File, output: File) =
    exportH264(context, input, output, Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(
        VIDEO_NOTE_SIZE, VIDEO_NOTE_SIZE, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
    ))))

@OptIn(UnstableApi::class)
internal suspend fun exportH264(context: Context, input: File, output: File, effects: Effects? = null) =
    withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<Unit> { continuation ->
            // Leaving the frame rate unset preserves the input video's frame timestamps.
            val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input))).apply {
                if (effects != null) setEffects(effects)
            }.build()
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        continuation.resume(Unit)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        continuation.resumeWithException(IOException("Video conversion failed", exportException))
                    }
                })
                .build()
            transformer.start(item, output.absolutePath)
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            continuation.invokeOnCancellation { handler.post { transformer.cancel() } }
        }
    }
