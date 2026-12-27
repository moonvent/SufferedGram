package dev.tgclient.messages

import dev.tgclient.files.videoFrame
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Scale
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.media.LocalFeedPlayback
import dev.tgclient.media.LoopingMediaLayer
import dev.tgclient.files.coilMediaData
import dev.tgclient.files.originalUri
import kotlinx.collections.immutable.ImmutableList

@Composable
internal fun AlbumGrid(
    pictures: ImmutableList<MediaImage>, width: Dp, files: FileRepository,
    onOpen: (MediaImage, String?) -> Unit, onMenu: (() -> Unit)?
) {
    val gap = 3.dp
    val tileWidth = (width - gap) / 2
    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(gap)) {
        var index = 0
        if (pictures.size % 2 != 0) {
            val lead = pictures[0]
            key(lead.viewerMessageId ?: 0L) {
                MessageImage(lead, width, files, ratio = 1.65f, showPlay = lead.duration != null, wide = true, onOpen = onOpen, onMenu = onMenu)
            }
            index++
        }
        while (index < pictures.size) {
            val left = pictures[index]
            val right = pictures[index + 1]
            key(left.viewerMessageId ?: index.toLong(), right.viewerMessageId) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    MessageImage(left, tileWidth, files, ratio = 1.14f, showPlay = left.duration != null, onOpen = onOpen, onMenu = onMenu)
                    MessageImage(right, tileWidth, files, ratio = 1.14f, showPlay = right.duration != null, onOpen = onOpen, onMenu = onMenu)
                }
            }
            index += 2
        }
    }
}

@Composable
internal fun MessageImage(
    image: MediaImage,
    width: Dp,
    files: FileRepository,
    ratio: Float = image.aspectRatio,
    circle: Boolean = false,
    showPlay: Boolean = false,
    wide: Boolean = false,
    modifier: Modifier = Modifier,
    onOpen: ((MediaImage, String?) -> Unit)? = null,
    onMenu: (() -> Unit)? = null,
    loadOnVisibility: Boolean = false,
    corner: Dp = 8.dp
) {
    val shape = if (circle) CircleShape else RoundedCornerShape(corner)
    val context = LocalContext.current
    val pixelWidth = with(LocalDensity.current) { width.roundToPx().coerceAtLeast(1) }
    val pixelHeight = remember(pixelWidth, ratio) { (pixelWidth / ratio).toInt().coerceAtLeast(1) }
    var revealed by remember(image) { mutableStateOf(!image.hasSpoiler) }
    var visible by remember(loadOnVisibility) { mutableStateOf(!loadOnVisibility) }
    val description = stringResource(image.descriptionId)
    val fileId = if (wide) image.wideFileId ?: image.fileId else image.fileId
    val path = if (fileId != null && revealed && visible) {
        val flow = remember(files, fileId) { files.localPath(fileId) }
        val local by flow.collectAsStateWithLifecycle()
        if (fileId == image.fullSizeFileId) {
            var original by remember(files, fileId) { mutableStateOf<String?>(null) }
            if (local == null) LaunchedEffect(files, fileId) {
                val available = files.availableMedia(fileId)
                original = available?.takeIf { it.originalUri() != null }
                if (available == null) files.loadVisible(fileId)
            }
            local ?: original
        } else {
            if (local == null) LaunchedEffect(files, fileId) { files.loadVisible(fileId) }
            local
        }
    } else image.archivedPath.takeIf { revealed }
    val video = image.archivedVideo.takeIf { revealed && path == null }
    val interaction = when {
        !revealed -> Modifier.clickable(onClickLabel = stringResource(R.string.message_media_spoiler)) { revealed = true }
        image.viewerMessageId != null && onOpen != null -> Modifier.combinedClickable(
            onClickLabel = stringResource(R.string.media_open),
            onLongClickLabel = stringResource(R.string.message_select),
            onLongClick = onMenu,
            onClick = { onOpen(image.copy(fileId = fileId), path) }
        )
        else -> Modifier
    }
    Box(
        modifier.width(width).aspectRatio(ratio)
            .then(if (loadOnVisibility) Modifier.onGloballyPositioned { visible = !it.boundsInWindow().isEmpty } else Modifier)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .semantics { contentDescription = description }.then(interaction),
        contentAlignment = Alignment.Center
    ) {
        var fullImageShown by remember(path, video, image) { mutableStateOf(false) }
        val miniature = image.minithumbnail
        if (visible && !fullImageShown && miniature != null) {
            val placeholder = remember(context, miniature, pixelWidth, pixelHeight) {
                ImageRequest.Builder(context).data(miniature.coilData()).size(pixelWidth, pixelHeight)
                    .memoryCacheKey("${miniature.cacheKey}:${pixelWidth}x${pixelHeight}")
                    .scale(Scale.FILL).crossfade(false).build()
            }
            AsyncImage(
                model = placeholder,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().blur(12.dp, BlurredEdgeTreatment.Rectangle),
                contentScale = ContentScale.Crop
            )
        }
        if (visible && (path != null || video != null)) {
            val request = remember(context, path, video, pixelWidth, pixelHeight) {
                val source = ImageRequest.Builder(context)
                if (path != null) source.data(path.coilMediaData())
                else if (video != null) source.videoFrame(video, pixelWidth, pixelHeight)
                source.size(pixelWidth, pixelHeight).scale(Scale.FILL).crossfade(false).build()
            }
            AsyncImage(
                model = request, contentDescription = null, modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onSuccess = { fullImageShown = true },
                onError = { if (fileId != null && path != null) files.invalidateMissing(fileId, path) }
            )
        }
        val loop = image.loop
        val feedPlayback = if (loop != null) LocalFeedPlayback.current else null
        var looping by remember(loop) { mutableStateOf(false) }
        if (loop != null && feedPlayback != null && revealed && visible) {
            LoopingMediaLayer(loop, files, feedPlayback, Modifier.matchParentSize()) { looping = it }
        }
        if (showPlay && revealed && !looping) {
            Icon(
                painterResource(R.drawable.ic_play), null,
                Modifier.size(40.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(9.dp),
                tint = Color.White
            )
        }
        if (!revealed) {
            Text(
                stringResource(R.string.message_media_spoiler),
                Modifier.background(Color.Black.copy(alpha = 0.60f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall
            )
        }
        if (revealed && !looping) image.duration?.let { duration ->
            Text(
                duration,
                Modifier.align(if (circle) Alignment.BottomCenter else Alignment.BottomEnd).padding(7.dp)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall
            )
        }
    }
}
