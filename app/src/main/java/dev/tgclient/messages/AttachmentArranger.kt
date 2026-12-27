package dev.tgclient.messages

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ThumbnailUtils
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import dev.tgclient.R
import dev.tgclient.profile.ProfileTopBar
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.ui.grouped
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Stable across moves, and unique: a source is staged once. */
private val AttachmentSource.key: String
    get() = when (this) {
        is AttachmentSource.Picked -> uri.toString()
        is AttachmentSource.Copied -> file.path
    }

private fun AttachmentSource.preview(context: Context, side: Int): Bitmap? = try {
    when (this) {
        is AttachmentSource.Picked -> context.contentResolver.loadThumbnail(uri, Size(side, side), null)
        is AttachmentSource.Copied -> when {
            isVideo -> ThumbnailUtils.createVideoThumbnail(file, Size(side, side), null)
            mimeType.startsWith("image/") -> ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val factor = minOf(1f, side.toFloat() / minOf(info.size.width, info.size.height))
                decoder.setTargetSize(
                    (info.size.width * factor).toInt().coerceAtLeast(1), (info.size.height * factor).toInt().coerceAtLeast(1)
                )
            }
            else -> null
        }
    }
} catch (_: IOException) {
    null
} catch (_: RuntimeException) {
    null // A provider may refuse, and a broken picture cannot be decoded.
}

/** A staged picture or the first frame of a video, at least [side] pixels on its shorter side where it has that many. */
@Composable
internal fun AttachmentPicture(source: AttachmentSource, side: Int, modifier: Modifier, whole: Boolean = false) {
    val context = LocalContext.current
    val picture by produceState<Bitmap?>(null, source, side) {
        value = withContext(Dispatchers.IO) { source.preview(context, side) }
    }
    val video by produceState(source is AttachmentSource.Copied && source.isVideo, source) {
        if (source is AttachmentSource.Picked) value = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.getType(source.uri)?.startsWith("video/") == true
            } catch (_: RuntimeException) {
                false
            }
        }
    }
    val backdrop = if (whole) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHighest
    Box(modifier.background(backdrop), contentAlignment = Alignment.Center) {
        val shown = picture
        if (shown != null) Image(
            remember(shown) { shown.asImageBitmap() }, null, Modifier.fillMaxSize(),
            contentScale = if (whole) ContentScale.Fit else ContentScale.Crop
        )
        else Icon(painterResource(R.drawable.ic_file_image), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (video) Icon(
            painterResource(R.drawable.ic_play), stringResource(R.string.camera_video),
            Modifier.size(28.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape).padding(4.dp), tint = Color.White
        )
    }
}

/** A picture on its way to another place in the grid. */
private class ArrangeDrag(private val grid: LazyGridState) {
    var key by mutableStateOf<String?>(null)
        private set
    private var pointer by mutableStateOf(Offset.Zero)
    private var grip = Offset.Zero

    private fun item(key: String) = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    private fun under(position: Offset, keys: Set<String>): LazyGridItemInfo? = grid.layoutInfo.visibleItemsInfo.firstOrNull {
        it.key in keys && position.x >= it.offset.x && position.x < it.offset.x + it.size.width &&
            position.y >= it.offset.y && position.y < it.offset.y + it.size.height
    }

    fun start(position: Offset, keys: Set<String>): Boolean {
        val item = under(position, keys) ?: return false
        pointer = position
        grip = position - item.offset.toOffset()
        key = item.key as String
        return true
    }

    /** The key of the picture whose place the dragged one takes now. */
    fun moved(by: Offset, keys: Set<String>): String? {
        pointer += by
        return (under(pointer, keys)?.key as String?)?.takeIf { it != key }
    }

    fun stop() {
        key = null
    }

    fun shift(): Offset {
        val place = key?.let(::item) ?: return Offset.Zero
        return pointer - grip - place.offset.toOffset()
    }

    /** Pixels to scroll in this frame while the picture is held at an edge. */
    fun edgeScroll(edge: Float): Float {
        val height = grid.layoutInfo.viewportSize.height
        return when {
            pointer.y < edge -> (pointer.y - edge) / 6f
            pointer.y > height - edge -> (pointer.y - height + edge) / 6f
            else -> 0f
        }.coerceIn(-edge / 3f, edge / 3f)
    }
}

/** The order of the staged pictures and their division into albums of at most ten. */
@Composable
internal fun AttachmentArranger(
    selection: StagedAttachments,
    onChange: (StagedAttachments) -> Unit,
    add: @Composable () -> Unit,
    onDone: () -> Unit
) {
    var opened by remember { mutableStateOf<AttachmentSource?>(null) }
    Dialog(onDone, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(topBar = {
            ProfileTopBar(stringResource(R.string.arrange_title), onDone) {
                add()
                IconButton(onClick = onDone) { Icon(painterResource(R.drawable.ic_check), stringResource(R.string.arrange_done)) }
            }
        }) { insets ->
            Column(Modifier.fillMaxSize().padding(insets)) {
                Text(
                    stringResource(R.string.arrange_hint), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ArrangeGrid(selection, onChange) { opened = it }
            }
        }
    }
    opened?.takeIf { it in selection.sources }?.let { source ->
        ArrangePreview(source, selection, onChange) { opened = null }
    }
}

@Composable
private fun ArrangeGrid(selection: StagedAttachments, onChange: (StagedAttachments) -> Unit, onOpen: (AttachmentSource) -> Unit) {
    val current by rememberUpdatedState(selection)
    val change by rememberUpdatedState(onChange)
    val haptics = LocalHapticFeedback.current
    val reduceMotion = LocalReduceMotion.current
    val grid = rememberLazyGridState()
    val drag = remember(grid) { ArrangeDrag(grid) }
    fun drag(by: Offset) {
        val byKey = current.sources.associateBy { it.key }
        val source = byKey[drag.key] ?: return
        val target = byKey[drag.moved(by, byKey.keys)] ?: return
        change(current.move(source, target))
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }
    LaunchedEffect(drag.key) {
        if (drag.key == null) return@LaunchedEffect
        while (true) {
            withFrameNanos {}
            val pixels = drag.edgeScroll(grid.layoutInfo.viewportSize.height * 0.12f)
            if (pixels != 0f && grid.scrollBy(pixels) != 0f) drag(Offset.Zero)
        }
    }
    val albums = if (selection.asMedia) selection.albums() else listOf(selection.sources)
    LazyVerticalGrid(
        GridCells.Adaptive(104.dp),
        Modifier.fillMaxSize().padding(horizontal = 8.dp).pointerInput(drag) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                if (!drag.start(held.position, current.sources.mapTo(mutableSetOf()) { it.key })) return@awaitEachGesture
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                try {
                    // The initial pass comes before the scrolling of the grid and the taps of the pictures.
                    do {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == held.id } ?: break
                        val by = change.positionChange()
                        change.consume()
                        if (by != Offset.Zero) drag(by)
                    } while (change.pressed)
                } finally {
                    drag.stop()
                }
            }
        },
        grid,
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        var number = 0
        albums.forEachIndexed { index, album ->
            if (selection.asMedia) item(key = "album $index", span = { GridItemSpan(maxLineSpan) }, contentType = "album") {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.arrange_album, (index + 1).grouped()), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        album.size.grouped(), style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            val first = number
            number += album.size
            items(album, key = { it.key }, contentType = { "picture" }) { source ->
                val held = drag.key == source.key
                ArrangeTile(
                    source, first + album.indexOf(source) + 1, selection, onChange, { onOpen(source) },
                    if (held) Modifier.zIndex(1f).graphicsLayer {
                        val shift = drag.shift()
                        translationX = shift.x
                        translationY = shift.y
                        scaleX = 1.06f
                        scaleY = 1.06f
                    } else if (reduceMotion) Modifier else Modifier.animateItem()
                )
            }
        }
    }
}

@Composable
private fun ArrangeTile(
    source: AttachmentSource, number: Int, selection: StagedAttachments,
    onChange: (StagedAttachments) -> Unit, onOpen: () -> Unit, modifier: Modifier
) {
    val label = stringResource(R.string.arrange_item, number.grouped())
    val earlier = stringResource(R.string.arrange_earlier)
    val later = stringResource(R.string.arrange_later)
    Box(modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp))) {
        AttachmentPicture(source, 320, Modifier.fillMaxSize().clickable(onClick = onOpen).semantics {
            contentDescription = label
            customActions = listOfNotNull(
                selection.sources.getOrNull(number - 2)?.let { target ->
                    CustomAccessibilityAction(earlier) { onChange(selection.move(source, target)); true }
                },
                selection.sources.getOrNull(number)?.let { target ->
                    CustomAccessibilityAction(later) { onChange(selection.move(source, target)); true }
                }
            )
        })
        Text(
            number.grouped(),
            Modifier.align(Alignment.BottomStart).padding(4.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
            color = Color.White, style = MaterialTheme.typography.labelMedium
        )
        IconButton(onClick = { onChange(selection.without(source)) }, modifier = Modifier.align(Alignment.TopEnd).size(40.dp)) {
            Icon(
                painterResource(R.drawable.ic_close), stringResource(R.string.arrange_remove),
                Modifier.size(24.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(4.dp), tint = Color.White
            )
        }
    }
}

@Composable
private fun ArrangePreview(
    source: AttachmentSource, selection: StagedAttachments, onChange: (StagedAttachments) -> Unit, onDismiss: () -> Unit
) = Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        IconButton(onClick = onDismiss) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.arrange_close), tint = Color.White)
        }
        AttachmentPicture(source, 1080, Modifier.fillMaxWidth().weight(1f), whole = true)
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            val colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
            // An album that began only because the one before it is full cannot be joined to it.
            if (selection.asMedia && source != selection.sources.first()) TextButton(
                onClick = { onChange(selection.toggleAlbumStart(source)); onDismiss() }, colors = colors
            ) {
                Text(stringResource(if (source in selection.albumStarts) R.string.arrange_join else R.string.arrange_split))
            }
            TextButton(onClick = { onDismiss(); onChange(selection.without(source)) }, colors = colors) {
                Text(stringResource(R.string.arrange_remove))
            }
        }
    }
}
