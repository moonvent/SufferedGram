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
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.Collections
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal data class AttachmentThumbnail(val file: File, val width: Int, val height: Int)

internal sealed interface AttachmentSource {
    data class Picked(val uri: Uri) : AttachmentSource
    /** [capture] marks a picture or a video taken with the attachment camera, which only this app holds. */
    data class Copied(
        val file: File, val mimeType: String, val original: Uri? = null, val capture: Boolean = false
    ) : AttachmentSource {
        val isVideo get() = mimeType.startsWith("video/")
    }
}

internal data class Attachment(
    val file: File, val mimeType: String, val width: Int, val height: Int, val duration: Int,
    val thumbnail: AttachmentThumbnail? = null
) {
    val isGif get() = mimeType == "image/gif"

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
            isGif -> TdApi.InputMessageAnimation(
                TdApi.InputAnimation(input, null, intArrayOf(), 0, width, height), caption, false, false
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
    sources: List<AttachmentSource>,
    asMedia: Boolean,
    permissions: ComposerState
): List<Attachment> {
    val copies = Collections.synchronizedList(mutableListOf<File>())
    // A decoded photo takes tens of megabytes, and a phone has one or two video encoders.
    val photos = Semaphore(3)
    val others = Semaphore(1)
    return try {
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            sources.map { source -> async {
                currentCoroutineContext().ensureActive()
                val mime = when (source) {
                    is AttachmentSource.Picked -> resolver.attachmentMimeType(source.uri)
                    is AttachmentSource.Copied -> source.mimeType
                }
                val video = mime.startsWith("video/")
                val allowed = when {
                    !asMedia -> permissions.documentsAllowed
                    video -> permissions.videosAllowed
                    mime.startsWith("image/") -> permissions.photosAllowed
                    else -> false
                }
                if (!allowed) throw IOException("Unsupported attachment type")
                val name = when (source) {
                    is AttachmentSource.Picked -> resolver.attachmentName(source.uri, mime)
                    is AttachmentSource.Copied -> source.file.name
                }
                // A GIF keeps moving where stickers and GIFs may be sent; elsewhere its first frame goes as a photo.
                val gif = asMedia && mime == "image/gif" && permissions.stickersAllowed
                val photo = asMedia && !video && !gif
                (if (photo) photos else others).withPermit {
                    val file = recordedFiles.newAttachmentFile(if (photo) name.substringBeforeLast('.') + ".jpg" else name)
                    copies += file
                    var originalSize = (source as? AttachmentSource.Copied)?.file?.length()
                    val attachment = if (photo) {
                        val image = when (source) {
                            is AttachmentSource.Picked -> ImageDecoder.createSource(resolver, source.uri)
                            is AttachmentSource.Copied -> ImageDecoder.createSource(source.file)
                        }
                        copyPhoto(image, file, "image/jpeg")
                    } else {
                        when (source) {
                            is AttachmentSource.Picked -> resolver.openInputStream(source.uri)?.use { input ->
                                file.outputStream().use { input.copyAttachmentTo(it) }
                            } ?: throw IOException("Attachment cannot be opened")
                            is AttachmentSource.Copied -> linkOrCopy(source.file, file)
                        }
                        originalSize = file.length()
                        when {
                            gif -> gifAttachment(file)
                            asMedia -> prepareVideo(context, recordedFiles, file, mime, copies)
                            else -> Attachment(file, mime, 0, 0, 0)
                        }
                    }
                    val original = when (source) {
                        is AttachmentSource.Picked -> source.uri
                        is AttachmentSource.Copied -> source.original
                    }
                    if (original != null) recordedFiles.rememberOriginal(attachment.file, original, originalSize)
                    attachment
                }
            } }.awaitAll()
        }
    } catch (failure: Throwable) {
        recordedFiles.discard(copies.toList())
        throw failure
    }
}

internal fun ContentResolver.attachmentMimeType(uri: Uri): String {
    val type = getType(uri)?.lowercase(Locale.ROOT)
    if (type != null && '*' !in type && type != "application/octet-stream") return type
    val mimeTypes = MimeTypeMap.getSingleton()
    val extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString()).lowercase(Locale.ROOT)
    return mimeTypes.getMimeTypeFromExtension(extension) ?: type.orEmpty()
}

internal fun ContentResolver.attachmentName(uri: Uri, mime: String): String {
    val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }.orEmpty().substringAfterLast('/').substringAfterLast('\\').replace("\u0000", "").trim()
    if (name.isNotBlank() && name != "." && name != "..") return name
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    return if (extension == null) "attachment" else "attachment.$extension"
}

internal suspend fun InputStream.copyAttachmentTo(output: OutputStream) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count < 0) return
        output.write(buffer, 0, count)
    }
}

internal suspend fun linkOrCopy(source: File, destination: File) {
    try {
        Files.createLink(destination.toPath(), source.toPath())
        return
    } catch (_: IOException) {
        // The upload directory can still hold an independent copy if linking fails.
    } catch (_: UnsupportedOperationException) {
        // Some filesystems do not support hard links.
    }
    source.inputStream().use { input ->
        destination.outputStream().use { input.copyAttachmentTo(it) }
    }
}

private fun gifAttachment(file: File): Attachment {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
    return Attachment(file, "image/gif", bounds.outWidth.coerceAtLeast(0), bounds.outHeight.coerceAtLeast(0), 0)
}

private fun copyPhoto(source: ImageDecoder.Source, file: File, mime: String): Attachment {
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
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

/** Album sizes in order, with a new album at each of [breaks]. Telegram does not take GIFs into albums, so each of them goes alone. */
internal fun attachmentBatchSizes(gifs: List<Boolean>, asMedia: Boolean, breaks: List<Boolean> = emptyList()): List<Int> {
    val start = breaks.drop(1).indexOf(true) + 1
    if (asMedia && start in 1 until gifs.size) {
        return attachmentBatchSizes(gifs.take(start), true) + attachmentBatchSizes(gifs.drop(start), true, breaks.drop(start))
    }
    if (!asMedia || gifs.none { it }) return attachmentBatchSizes(gifs.size, asMedia)
    val sizes = mutableListOf<Int>()
    var run = 0
    for (gif in gifs) {
        if (!gif) run++ else {
            sizes += attachmentBatchSizes(run, true)
            run = 0
            sizes += 1
        }
    }
    return sizes + attachmentBatchSizes(run, true)
}

internal fun TdApi.MessageContent.uploadFile(): TdApi.File? = when (this) {
    is TdApi.MessagePhoto -> photo.sizes.maxByOrNull { maxOf(it.width, it.height) }?.photo
    is TdApi.MessageVideo -> video.video
    is TdApi.MessageAnimation -> animation.animation
    is TdApi.MessageDocument -> document.document
    else -> null
}

internal fun TdApi.MessageContent.sentMediaFile(): TdApi.File? = when (this) {
    is TdApi.MessagePhoto -> photo.sizes.maxByOrNull { it.width.toLong() * it.height }?.photo
    is TdApi.MessageAudio -> audio.audio
    is TdApi.MessageVoiceNote -> voiceNote.voice
    is TdApi.MessageVideoNote -> videoNote.video
    else -> uploadFile()
}
