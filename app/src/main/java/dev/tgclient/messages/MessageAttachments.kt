package dev.tgclient.messages

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import dev.tgclient.media.RecordedFiles
import dev.tgclient.media.exportH264
import dev.tgclient.media.rewriteMp4FastStart
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal data class AttachmentThumbnail(val file: File, val width: Int, val height: Int)

internal data class Attachment(
    val file: File, val mimeType: String, val width: Int, val height: Int, val duration: Int,
    val thumbnail: AttachmentThumbnail? = null
) {
    fun cacheFiles(): List<File> = listOfNotNull(file, thumbnail?.file)

    fun content(asMedia: Boolean, caption: TdApi.FormattedText?): TdApi.InputMessageContent {
        val input = TdApi.InputFileLocal(file.absolutePath)
        return when {
            !asMedia -> TdApi.InputMessageDocument(TdApi.InputDocument(input, null, true), caption)
            mimeType.startsWith("video/") -> TdApi.InputMessageVideo(
                TdApi.InputVideo(
                    input, thumbnail?.let { TdApi.InputThumbnail(TdApi.InputFileLocal(it.file.absolutePath), it.width, it.height) },
                    null, 0, intArrayOf(), duration, width, height, true
                ),
                caption, false, null, false
            )
            else -> TdApi.InputMessagePhoto(
                TdApi.InputPhoto(input, null, null, intArrayOf(), width, height), caption, false, null, false
            )
        }
    }
}

internal suspend fun prepareAttachments(
    context: Context,
    recordedFiles: RecordedFiles,
    uris: List<Uri>,
    asMedia: Boolean,
    permissions: ComposerState
): List<Attachment> {
    val copies = mutableListOf<File>()
    return try {
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            uris.map { uri ->
                val mime = resolver.getType(uri) ?: MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(MimeTypeMap.getFileExtensionFromUrl(uri.toString()).lowercase()).orEmpty()
                val video = mime.startsWith("video/")
                val allowed = when {
                    !asMedia -> permissions.documentsAllowed
                    video -> permissions.videosAllowed
                    mime.startsWith("image/") -> permissions.photosAllowed
                    else -> false
                }
                if (!allowed) throw IOException("Unsupported attachment type")
                val name = resolver.attachmentName(uri, mime)
                val photo = asMedia && !video
                val file = recordedFiles.newAttachmentFile(if (photo) name.substringBeforeLast('.') + ".jpg" else name)
                copies += file
                if (photo) copyPhoto(resolver, uri, file, mime) else {
                    resolver.openInputStream(uri)?.use { source ->
                        file.outputStream().use { source.copyTo(it) }
                    } ?: throw IOException("Attachment cannot be opened")
                    if (asMedia) prepareVideo(context, recordedFiles, file, mime, copies)
                    else Attachment(file, mime, 0, 0, 0)
                }
            }
        }
    } catch (failure: Throwable) {
        recordedFiles.discard(copies)
        throw failure
    }
}

private fun ContentResolver.attachmentName(uri: Uri, mime: String): String {
    val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }.orEmpty().substringAfterLast('/').substringAfterLast('\\').replace("\u0000", "").trim()
    if (name.isNotBlank() && name != "." && name != "..") return name
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    return if (extension == null) "attachment" else "attachment.$extension"
}

private fun copyPhoto(resolver: ContentResolver, uri: Uri, file: File, mime: String): Attachment {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val width = info.size.width
        val height = info.size.height
        val factor = minOf(1f, 4096f / maxOf(width, height))
        decoder.setTargetSize((width * factor).toInt().coerceAtLeast(1), (height * factor).toInt().coerceAtLeast(1))
    }
    try {
        for (quality in listOf(92, 82, 65)) {
            val written = file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
            if (written && file.length() in 1..10_000_000) {
                return Attachment(file, mime, bitmap.width, bitmap.height, 0)
            }
        }
        throw IOException("Photo cannot be encoded within the upload size limit")
    } finally {
        bitmap.recycle()
    }
}

private fun File.isCompatibleVideo(mime: String): Boolean {
    if (mime != "video/mp4") return false
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(absolutePath)
        var avc = false
        for (index in 0 until extractor.trackCount) {
            val codec = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
            if (codec == MediaFormat.MIMETYPE_VIDEO_AVC) avc = true
            else if (codec.startsWith("video/") || codec.startsWith("audio/") && codec != MediaFormat.MIMETYPE_AUDIO_AAC) {
                return false
            }
        }
        return avc
    } finally {
        extractor.release()
    }
}

private suspend fun prepareVideo(
    context: Context, recordedFiles: RecordedFiles, source: File, mime: String, copies: MutableList<File>
): Attachment {
    val mp4 = if (source.isCompatibleVideo(mime)) source else {
        val converted = recordedFiles.newAttachmentFile("${source.nameWithoutExtension}.mp4")
        copies += converted
        exportH264(context, source, converted)
        recordedFiles.discard(listOf(source))
        converted
    }

    var fastStart: File? = null
    rewriteMp4FastStart(mp4) {
        val rewritten = recordedFiles.newAttachmentFile(mp4.name)
        fastStart = rewritten
        copies += rewritten
        rewritten.outputStream()
    }
    val video = fastStart ?: mp4
    if (fastStart != null) recordedFiles.discard(listOf(mp4))
    return readVideo(video, copies)
}

private fun readVideo(file: File, copies: MutableList<File>): Attachment = MediaMetadataRetriever().use { retriever ->
    retriever.setDataSource(file.absolutePath)
    fun read(key: Int) = retriever.extractMetadata(key)?.toIntOrNull() ?: 0
    val width = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
    val height = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
    val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
    val duration = kotlin.math.ceil(durationMs / 1000.0).toInt()
    val rotated = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 == 90
    val side = maxOf(width, height).takeIf { it > 0 }?.coerceAtMost(320) ?: 320
    val frameTime = if (durationMs in 1..1000) durationMs * 500 else 1_000_000L
    val frame = retriever.getScaledFrameAtTime(frameTime, MediaMetadataRetriever.OPTION_CLOSEST, side, side)
        ?: retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side)
    val thumbnail = frame?.let {
        try {
            val jpeg = File.createTempFile("thumb-", ".jpg", file.parentFile)
            copies += jpeg
            if (!jpeg.outputStream().use { output -> it.compress(Bitmap.CompressFormat.JPEG, 80, output) }) {
                throw IOException("Video thumbnail cannot be encoded")
            }
            AttachmentThumbnail(jpeg, it.width, it.height)
        } finally {
            it.recycle()
        }
    }
    Attachment(file, "video/mp4", if (rotated) height else width, if (rotated) width else height, duration, thumbnail)
}

internal fun attachmentBatchSizes(count: Int, asMedia: Boolean): List<Int> {
    val maximum = if (asMedia) 10 else 1
    return List((count + maximum - 1) / maximum) { index -> minOf(maximum, count - index * maximum) }
}

internal fun TdApi.MessageContent.uploadFile(): TdApi.File? = when (this) {
    is TdApi.MessagePhoto -> photo.sizes.maxByOrNull { maxOf(it.width, it.height) }?.photo
    is TdApi.MessageVideo -> video.video
    is TdApi.MessageDocument -> document.document
    else -> null
}
