package dev.tgclient.media

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import coil3.compose.AsyncImage
import dev.tgclient.files.FileRepository
import dev.tgclient.stickers.StickerViewport
import java.io.File
import kotlinx.coroutines.delay
import org.drinkless.tdlib.TdApi

/** A silent clip that plays in place, over and over. */
@Immutable
internal data class LoopingMedia(val fileId: Int, val gif: Boolean)

/** Larger GIFs wait for a tap: playing them would download them unasked. */
private const val AutoplayLimit = 10L * 1024 * 1024

internal fun TdApi.Animation.loopingMedia(files: FileRepository): LoopingMedia? {
    val file = animation ?: return null
    if (maxOf(file.size, file.expectedSize) > AutoplayLimit) return null
    files.track(file)
    return LoopingMedia(file.id, mimeType == "image/gif" || fileName.endsWith(".gif", ignoreCase = true))
}

/** Whether clips in a list may play now; [viewport] limits how many do so at once. */
@Immutable
internal data class FeedPlayback(val viewport: StickerViewport, val play: Boolean)

internal val LocalFeedPlayback = compositionLocalOf<FeedPlayback?> { null }

@Composable
internal fun LoopingMediaLayer(
    media: LoopingMedia, files: FileRepository, playback: FeedPlayback, modifier: Modifier, onShown: (Boolean) -> Unit
) {
    val shown by rememberUpdatedState(onShown)
    val token = remember(media) { Any() }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    DisposableEffect(playback.viewport, token) { onDispose { playback.viewport.visibility(token, false) } }
    val playing = playback.play && lifecycle == Lifecycle.State.RESUMED && playback.viewport.canPlay(token)
    val path by remember(files, media) { files.localPath(media.fileId) }.collectAsStateWithLifecycle()
    LaunchedEffect(playing, path == null) { if (playing && path == null) files.loadVisible(media.fileId) }
    LaunchedEffect(playing) { if (!playing) shown(false) }
    androidx.compose.foundation.layout.Box(
        modifier.onVisibilityChanged(0L, 0.3f, playback.viewport.bounds) { playback.viewport.visibility(token, it) }
    ) {
        val local = path
        if (playing && local != null) {
            if (media.gif) AsyncImage(
                local, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                onSuccess = { shown(true) }, onError = { files.invalidateMissing(media.fileId, local) }
            ) else LoopingVideo(local, preferSoftware = false, ContentScale.Crop, onShown)
        }
    }
}

/** Plays a small local clip without sound. The decoder starts only once the clip has stayed for a moment. */
@Composable
@OptIn(UnstableApi::class)
internal fun LoopingVideo(path: String, preferSoftware: Boolean, scale: ContentScale, onReady: (Boolean) -> Unit) {
    val context = LocalContext.current.applicationContext
    val ready by rememberUpdatedState(onReady)
    var player by remember(path) { mutableStateOf<ExoPlayer?>(null) }
    LaunchedEffect(path) {
        // Building a player takes several milliseconds of the main thread. During a fling clips only pass by.
        delay(120)
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        // Small VP9 stickers can exhaust hardware decoders while scrolling.
        if (preferSoftware) renderers.setMediaCodecSelector { mime, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedByDescending { it.softwareOnly }
        }
        player = ExoPlayer.Builder(context, renderers).build().apply { volume = 0f }
    }
    val current = player ?: return
    DisposableEffect(current) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() = ready(true)

            // A decoder that starts before its surface is moved to it on the way, and may lose frames in the move:
            // the clip then stays black.
            override fun onSurfaceSizeChanged(width: Int, height: Int) {
                if (width > 0 && current.playbackState == Player.STATE_IDLE && current.playerError == null) current.prepare()
            }

            // WEBM stickers can lack a duration or seek index. Finish each pass before
            // starting another so the renderer never queues multiple copies at once.
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && current.playWhenReady) {
                    current.seekTo(0)
                    current.play()
                }
            }

            override fun onPlayerError(error: PlaybackException) = ready(false)
        }
        current.addListener(listener)
        // An audio track would only cost decoding here.
        current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true).build()
        current.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(File(path))))
        current.playWhenReady = true
        if (current.surfaceSize.width > 0) current.prepare()
        onDispose {
            current.removeListener(listener)
            current.release()
        }
    }
    ContentFrame(current, Modifier.fillMaxSize(), surfaceType = SURFACE_TYPE_TEXTURE_VIEW, contentScale = scale, shutter = {})
}
