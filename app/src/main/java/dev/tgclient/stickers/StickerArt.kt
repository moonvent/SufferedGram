package dev.tgclient.stickers

import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import dev.tgclient.settings.LocalReduceMotion
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.layout.LayoutBoundsHolder
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private object StickerCompositions {
    private val worker = Dispatchers.IO.limitedParallelism(1)
    private data class Entry(val path: String, val composition: LottieComposition?)
    private val cache = StickerLru<Int, Entry>(32)

    suspend fun load(id: Int, path: String): LottieComposition? = withContext(worker) {
        cache[id]?.takeIf { it.path == path }?.let { return@withContext it.composition }
        val composition = try {
            File(path).inputStream().buffered().use { file ->
                GZIPInputStream(file).use { json ->
                    LottieCompositionFactory.fromJsonInputStreamSync(json, null).value
                }
            }
        } catch (_: IOException) {
            // Evicted or unreadable files can be downloaded again.
            return@withContext null
        }
        cache[id] = Entry(path, composition)
        composition
    }
}

// A lazy row can remain composed outside the window. Only count the artwork that
// intersects the feed, even when a reply header or reactions are still on screen.
internal class StickerViewport {
    val bounds = LayoutBoundsHolder()
    private val visible = mutableStateListOf<Any>()

    fun visibility(token: Any, shown: Boolean) {
        if (!shown) visible.remove(token)
        else if (token !in visible) visible.add(token)
    }

    fun canPlay(token: Any) = visible.indexOf(token) in 0 until 6
}

@Composable
internal fun StickerArt(
    sticker: StickerContent,
    files: FileRepository,
    maxSide: Dp,
    modifier: Modifier = Modifier,
    play: Boolean = false,
    thumbnailOnly: Boolean = false,
    description: String? = null,
    viewport: StickerViewport? = null
) {
    val size = remember(sticker.width, sticker.height, maxSide) {
        fitSticker(sticker.width, sticker.height, maxSide.value)
    }
    val label = description ?: when {
        sticker.animatedEmoji -> sticker.emoji
        sticker.emoji.isBlank() -> stringResource(R.string.sticker)
        else -> stringResource(R.string.message_sticker_emoji, sticker.emoji)
    }
    val asset = if (thumbnailOnly) sticker.thumbnail ?: sticker.asset else sticker.asset
    val preview = sticker.thumbnail.takeUnless { it == asset }
    val manualPlayback = !thumbnailOnly && asset?.render?.animated == true && LocalReduceMotion.current
    var manuallyPlaying by remember(asset, manualPlayback) { mutableStateOf(false) }
    val animated = asset?.render?.animated == true && !thumbnailOnly
    val token = remember(asset) { Any() }
    val visibility = if (animated && viewport != null) {
        DisposableEffect(viewport, token) {
            onDispose { viewport.visibility(token, false) }
        }
        Modifier.onVisibilityChanged(0L, 0.001f, viewport.bounds) { shown ->
            viewport.visibility(token, shown)
            if (!shown) manuallyPlaying = false
        }
    } else Modifier
    val active = if (animated) {
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        lifecycle == Lifecycle.State.RESUMED && viewport?.canPlay(token) != false
    } else false
    val playing = active && if (manualPlayback) manuallyPlaying else play
    val visibleAsset = asset?.takeUnless { it.render == StickerRender.Video && !playing }
    var ready by remember(visibleAsset) { mutableStateOf(false) }
    var previewReady by remember(preview, ready) { mutableStateOf(false) }
    Box(
        modifier.then(if (manualPlayback) Modifier.defaultMinSize(48.dp, 48.dp) else Modifier)
            .size(size.width.dp, size.height.dp).then(visibility).clipToBounds().semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        if (!ready && !previewReady) {
            if (sticker.emoji.isNotBlank()) {
                Text(
                    sticker.emoji,
                    fontSize = (maxSide.value * if (sticker.animatedEmoji) 0.65f else 0.33f).sp,
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics {}
                )
            } else {
                Box(Modifier.fillMaxSize(0.65f).background(
                    MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(14.dp)
                ))
            }
        }
        if (!ready && preview != null) {
            key(preview) { StickerLayer(preview, files, play = false) { previewReady = it } }
        }
        visibleAsset?.let {
            key(it) { StickerLayer(it, files, playing, manualPlayback) { ready = it } }
        }
        if (manualPlayback) {
            IconButton(onClick = { manuallyPlaying = !manuallyPlaying }, modifier = Modifier.align(Alignment.TopEnd)) {
                Icon(
                    painterResource(if (manuallyPlaying) R.drawable.ic_pause else R.drawable.ic_play),
                    stringResource(if (manuallyPlaying) R.string.media_pause else R.string.accessibility_play_sticker),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                )
            }
        }
    }
}

@Composable
private fun StickerLayer(
    asset: StickerAsset,
    files: FileRepository,
    play: Boolean,
    manual: Boolean = false,
    onReady: (Boolean) -> Unit = {}
) {
    val path by remember(files, asset.fileId) { files.localPath(asset.fileId) }.collectAsStateWithLifecycle()
    LaunchedEffect(files, asset.fileId, path) {
        if (path == null) {
            onReady(false)
            files.loadVisible(asset.fileId)
        }
    }
    val local = path ?: return
    when (asset.render) {
        StickerRender.Image -> AsyncImage(
            model = local, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
            onLoading = { onReady(false) },
            onSuccess = { onReady(true) },
            onError = {
                onReady(false)
                files.invalidateMissing(asset.fileId, local)
            }
        )
        StickerRender.Lottie -> {
            var composition by remember(local) { mutableStateOf<LottieComposition?>(null) }
            LaunchedEffect(files, asset.fileId, local) {
                val parsed = StickerCompositions.load(asset.fileId, local)
                composition = parsed
                onReady(parsed != null)
                if (parsed == null) files.invalidateMissing(asset.fileId, local)
            }
            composition?.let {
                val progress = if (play) {
                    animateLottieCompositionAsState(it, iterations = LottieConstants.IterateForever, ignoreSystemAnimatorScale = manual)
                } else null
                LottieAnimation(it, { progress?.value ?: 0f }, modifier = Modifier.fillMaxSize())
            }
        }
        StickerRender.Video -> VideoSticker(local, onReady)
        StickerRender.Preview -> Unit
    }
}

@Composable
@androidx.annotation.OptIn(UnstableApi::class)
private fun VideoSticker(path: String, onReady: (Boolean) -> Unit) {
    val context = LocalContext.current
    val player = remember(path) {
        // Small VP9 stickers can exhaust hardware decoders while scrolling.
        val renderers = DefaultRenderersFactory(context.applicationContext)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector { mime, secure, tunneling ->
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedByDescending { it.softwareOnly }
            }
        ExoPlayer.Builder(context.applicationContext, renderers).build().apply {
            volume = 0f
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() = onReady(true)

            // WEBM stickers can lack a duration or seek index. Finish each pass before
            // starting another so the renderer never queues multiple copies at once.
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && player.playWhenReady) {
                    player.seekTo(0)
                    player.play()
                }
            }
            override fun onPlayerError(error: PlaybackException) = onReady(false)
        }
        player.addListener(listener)
        player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(File(path))))
        player.prepare()
        player.play()
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    ContentFrame(
        player = player, modifier = Modifier.fillMaxSize(), surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
        contentScale = ContentScale.Fit, shutter = {}
    )
}
