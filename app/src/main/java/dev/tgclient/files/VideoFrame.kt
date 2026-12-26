package dev.tgclient.files

import android.content.Context
import android.media.MediaMetadataRetriever
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.size.pxOrElse
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** The first picture of a video saved on the phone, for messages whose thumbnail is no longer on the server. */
internal data class VideoFrame(val path: String)

internal fun ImageRequest.Builder.videoFrame(path: String, width: Int, height: Int): ImageRequest.Builder =
    data(VideoFrame(path)).fetcherFactory(VideoFrameFetcher.Factory, VideoFrame::class)
        .memoryCacheKey("frame:$path:${width}x$height")

private class VideoFrameFetcher(private val frame: VideoFrame, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult = runInterruptible(Dispatchers.IO) {
        MediaMetadataRetriever().use { retriever ->
            retriever.setSource(options.context, frame.path)
            val bitmap = retriever.getScaledFrameAtTime(
                0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                options.size.width.pxOrElse { MAX_SIDE }.coerceIn(1, MAX_SIDE),
                options.size.height.pxOrElse { MAX_SIDE }.coerceIn(1, MAX_SIDE)
            ) ?: throw IOException("The saved video has no picture")
            ImageFetchResult(bitmap.asImage(), isSampled = true, DataSource.DISK)
        }
    }

    object Factory : Fetcher.Factory<VideoFrame> {
        override fun create(data: VideoFrame, options: Options, imageLoader: ImageLoader): Fetcher =
            VideoFrameFetcher(data, options)
    }

    private companion object {
        const val MAX_SIDE = 1280
    }
}

private fun MediaMetadataRetriever.setSource(context: Context, path: String) {
    val original = path.originalUri()
    if (original == null) setDataSource(path) else setDataSource(context, original)
}
