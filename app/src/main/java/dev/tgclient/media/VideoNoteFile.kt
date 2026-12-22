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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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

// Consumes the source and transfers ownership of each clip as soon as it is ready to send.
internal fun prepareVideoNotes(context: Context, raw: File): Flow<RecordedVideoNote> = flow {
    val outputs = mutableSetOf(raw)
    try {
        val captured = withContext(Dispatchers.IO) { raw.videoInfo() }
        Log.d(CAMERA_TAG, "CameraX recorded ${captured.width}x${captured.height}, ${captured.fps ?: "unknown"} fps")
        val keyframeClips = if (captured.squareForVideoNote && captured.durationMs > VIDEO_NOTE_LIMIT_MS) {
            withContext(Dispatchers.IO) { videoNoteKeyframeClips(raw, captured.durationMs) }
        } else null
        val ranges = keyframeClips?.map { (startUs, endUs) -> startUs / 1000 to endUs / 1000 }
            ?: videoNoteClips(captured.durationMs)
        for ((index, range) in ranges.withIndex()) {
            val file = if (range == null && captured.squareForVideoNote) raw else {
                val clip = withContext(Dispatchers.IO) {
                    raw.parentFile!!.newRecordingFile("crop-", ".mp4").also(outputs::add)
                }
                val copied = keyframeClips?.get(index)?.let { (startUs, endUs) ->
                    withContext(Dispatchers.IO) { copyVideoNoteClip(raw, clip, startUs, endUs) }
                } == true
                if (!copied) {
                    val clipping = range?.let { (start, end) ->
                        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(start).setEndPositionMs(end).build()
                    }
                    cropVideoNote(context, raw, clip, clipping)
                }
                clip
            }
            val note = withContext(Dispatchers.IO) {
                val result = if (file == raw) captured else file.videoInfo()
                check(result.squareForVideoNote)
                if (result.durationMs < 350) throw IOException("Video note clip is empty")
                val thumbnail = raw.parentFile!!.newRecordingFile("thumb-", ".jpg").also(outputs::add)
                writeVideoNoteThumbnail(file, thumbnail)
                RecordedVideoNote(
                    file, thumbnail, (result.durationMs / 1000.0).roundToInt().coerceIn(1, 60), result.width
                )
            }
            outputs.remove(note.file)
            outputs.remove(note.thumbnail)
            emit(note)
        }
    } finally {
        withContext(Dispatchers.IO + NonCancellable) { outputs.forEach(File::delete) }
    }
}

/** How many round videos [raw] makes, before it is cut. */
internal suspend fun videoNoteParts(raw: File): Int = try {
    withContext(Dispatchers.IO) { videoNoteClips(raw.videoInfo().durationMs).size.coerceAtLeast(1) }
} catch (_: IOException) {
    1
} catch (_: RuntimeException) {
    1
}

internal fun videoNoteClips(durationMs: Long): List<Pair<Long, Long>?> {
    if (durationMs < 1000) return emptyList()
    if (durationMs <= VIDEO_NOTE_LIMIT_MS) return listOf(null)
    return buildList {
        var start = 0L
        while (start < durationMs) {
            // Leave room for the audio and video sample boundaries in the exported MP4.
            val next = start + VIDEO_NOTE_LIMIT_MS - 500
            val end = when {
                durationMs <= next -> durationMs
                durationMs - next < 1000 -> durationMs - 1000
                else -> next
            }
            add(start to end)
            start = end
        }
    }
}

private fun writeVideoNoteThumbnail(file: File, thumbnail: File) {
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
}

@OptIn(UnstableApi::class)
private suspend fun cropVideoNote(
    context: Context, input: File, output: File, clipping: MediaItem.ClippingConfiguration?
) = exportH264(context, input, output, Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(
    VIDEO_NOTE_SIZE, VIDEO_NOTE_SIZE, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
))), clipping)

@OptIn(UnstableApi::class)
internal suspend fun exportH264(
    context: Context, input: File, output: File, effects: Effects? = null,
    clipping: MediaItem.ClippingConfiguration? = null
) =
    withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<Unit> { continuation ->
            // Leaving the frame rate unset preserves the input video's frame timestamps.
            val media = MediaItem.Builder().setUri(Uri.fromFile(input)).apply {
                if (clipping != null) setClippingConfiguration(clipping)
            }.build()
            val item = EditedMediaItem.Builder(media).apply {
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
