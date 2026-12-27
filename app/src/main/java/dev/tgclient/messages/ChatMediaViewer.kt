package dev.tgclient.messages

import dev.tgclient.ui.grouped
import org.drinkless.tdlib.TdApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.animation.core.snap
import dev.tgclient.settings.LocalReduceMotion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import android.content.ClipData
import android.content.Intent
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.decode.BitmapFactoryDecoder
import coil3.gif.AnimatedImageDecoder
import coil3.gif.repeatCount
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.files.coilMediaData
import dev.tgclient.files.mediaUri
import dev.tgclient.files.TdVideoDataSource
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.td.TdException
import androidx.media3.common.PlaybackException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.Dp
import dev.tgclient.ui.OverMediaTheme
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.min

@Composable
internal fun ChatMediaViewer(
    tap: MediaTap,
    session: MessageSession,
    files: FileRepository,
    playback: MediaPlaybackController,
    onShow: (Long) -> Unit,
    onClose: () -> Unit
) {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler {
        if (ime.getBottom(density) > 0) keyboard?.hide() else onClose()
    }
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val insets = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val lightStatus = insets?.isAppearanceLightStatusBars
        val lightNavigation = insets?.isAppearanceLightNavigationBars
        insets?.isAppearanceLightStatusBars = false
        insets?.isAppearanceLightNavigationBars = false
        onDispose {
            if (insets != null && lightStatus != null && lightNavigation != null) {
                insets.isAppearanceLightStatusBars = lightStatus
                insets.isAppearanceLightNavigationBars = lightNavigation
            }
        }
    }
    val context = LocalContext.current
    val currentClose by rememberUpdatedState(onClose)
    val seed by produceState<List<ViewerMedia>?>(null, tap, session) { value = session.viewer.seed(tap) }
    val start = seed
    LaunchedEffect(start) {
        if (start?.isEmpty() == true) {
            Toast.makeText(context, R.string.viewer_source_gone, Toast.LENGTH_LONG).show()
            currentClose()
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (start.isNullOrEmpty()) {
            ViewerThumbnail(tap.thumbnail, tap.path, Modifier.fillMaxSize())
            ViewerClose(onClose, Modifier.windowInsetsPadding(WindowInsets.safeDrawing))
        } else {
            ViewerPager(start, tap, session, files, playback, onShow, onClose)
        }
    }
}

@Composable
private fun ViewerPager(
    seed: List<ViewerMedia>,
    tap: MediaTap,
    session: MessageSession,
    files: FileRepository,
    playback: MediaPlaybackController,
    onShow: (Long) -> Unit,
    onClose: () -> Unit
) {
    var items by remember(seed) { mutableStateOf(seed) }
    val initial = remember(seed) { seed.firstOrNull { it.id == tap.viewerId } ?: seed.first() }
    val pager = rememberPagerState(initialPage = seed.indexOf(initial)) { items.size }
    var pagingError by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var olderFrom by remember(seed) { mutableStateOf(seed.first().id) }
    var newerFrom by remember(seed) { mutableStateOf(seed.last().id) }
    var firstLoad by remember(seed) { mutableStateOf(true) }
    LaunchedEffect(session, pager, retry) {
        if (tap.richMediaId != null || tap.archivedVersion != null) return@LaunchedEffect
        pagingError = false
        snapshotFlow { pager.settledPage }.collect { index ->
            if (index !in items.indices) return@collect
            try {
                for (newer in listOf(false, true)) {
                    val nearEdge = if (newer) index >= items.lastIndex - 4 else index <= 4
                    if (!firstLoad && !nearEdge) continue
                    var cursor = if (newer) newerFrom else olderFrom
                    while (cursor != 0L) {
                        val page = session.viewer.page(cursor, newer)
                        val next = if (newer) page.edge?.takeIf { it > cursor }
                        else page.nextOlder.takeIf { it in 1 until cursor }
                        if (newer) newerFrom = next ?: 0L else olderFrom = next ?: 0L
                        val existing = items
                        val merged = mergeViewerItems(existing, page.items)
                        if (merged.size != existing.size) {
                            items = merged
                            break
                        }
                        cursor = next ?: 0L
                    }
                }
                firstLoad = false
            } catch (_: TdException) {
                pagingError = true
            }
        }
    }

    var zoomed by remember { mutableStateOf(false) }
    var timestampSeek by remember { mutableStateOf<ViewerTimestampSeek?>(null) }
    val currentId by remember(pager) {
        derivedStateOf {
            val page = pager.settledPage
            pager.layoutInfo.visiblePagesInfo.firstOrNull { it.index == page }?.key as? Long
                ?: items.getOrNull(page)?.id
        }
    }
    val reduceMotion = LocalReduceMotion.current
    HorizontalPager(
        state = pager,
        key = { items[it].id },
        userScrollEnabled = !zoomed,
        flingBehavior = if (reduceMotion) PagerDefaults.flingBehavior(pager, snapAnimationSpec = snap())
            else PagerDefaults.flingBehavior(pager),
        modifier = Modifier.fillMaxSize()
    ) { index ->
        val item = items[index]
        val active = item.id == currentId
        ViewerMediaPage(
            item, tap.path.takeIf { item.id == initial.id }, revealedAtOpen = item.id == initial.id,
            active, files, playback, session,
            startPositionMs = tap.startPositionMs.takeIf { item.id == initial.id } ?: 0L,
            timestampSeek = timestampSeek?.takeIf { it.pageId == item.id },
            onZoom = { if (active) zoomed = it },
            onClose = onClose
        ) { onControls ->
            val screenEdge = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
            val source = remember(items, item) { viewerCaptionSource(items, item) }
            if (source != null) {
                val openTimestamp = LocalMediaTimestamp.current
                val open = remember(item, openTimestamp) {
                    { id: Long, seconds: Int ->
                        if (item.videoReply != null && item.motion && !item.silentLoop && seconds >= 0) {
                            timestampSeek = ViewerTimestampSeek(item.id, seconds * 1000L)
                        } else openTimestamp?.invoke(id, seconds)
                        Unit
                    }
                }
                CompositionLocalProvider(LocalMediaTimestamp provides open) {
                    ViewerCaption(
                        checkNotNull(source.caption), source.sourceMessageId.takeIf { source.archivedPath == null },
                        active, Modifier.weight(1f, fill = false),
                        if (onControls || item.attachment != null) Modifier else Modifier.windowInsetsPadding(screenEdge)
                    )
                }
            }
            item.attachment?.let { attachment ->
                FileAttachmentRow(
                    attachment, files, Color.White,
                    Modifier.windowInsetsPadding(screenEdge).padding(12.dp).fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.78f)).padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }
    }

    val now = items.getOrNull(pager.currentPage) ?: return
    Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing)) {
        ViewerHeader(now, pager.currentPage, items.size, session, files, onShow, onClose, Modifier)
    }
    if (pagingError) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 74.dp)) {
            ViewerRetry(stringResource(R.string.media_nearby_error), Modifier.align(Alignment.BottomCenter)) { retry++ }
        }
    }
}

@Composable
private fun ViewerHeader(
    item: ViewerMedia,
    index: Int,
    count: Int,
    session: MessageSession,
    files: FileRepository,
    onShow: (Long) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val sender by produceState(item.sender, item.id) {
        value = item.sender
        value = session.viewer.sender(item)
    }
    // A copy from the archive may have no message in the chat any more.
    val canShow = item.archivedPath == null
    val canExport = item.canSave && item.attachment == null
    var menu by remember(item.id) { mutableStateOf(false) }
    var exportTask by remember { mutableStateOf<Pair<ViewerExport, Int?>?>(null) }
    val export: (ViewerExport) -> Unit = { action ->
        menu = false
        exportTask = action to item.fileId
        scope.launch {
            try {
                val path = item.archivedPath ?: run {
                    if (!session.viewer.canSave(item.sourceMessageId)) error("Media cannot be exported")
                    item.fileId?.let { files.loadForPlayback(it) } ?: error("Media could not be downloaded")
                }
                when (action) {
                    ViewerExport.Save -> {
                        val alreadyInGallery = item.saveToGallery(context, path)
                        val message = if (alreadyInGallery) R.string.original_already_in_gallery else R.string.media_saved
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    }
                    ViewerExport.Copy -> {
                        val uri = item.shareUri(context, path)
                        val mime = withContext(Dispatchers.IO) { context.mediaSourceMime(path, item.mime) }
                        val clip = ClipData(context.getString(R.string.media_photo_clip), arrayOf(mime), ClipData.Item(uri))
                        clipboard.setClipEntry(ClipEntry(clip))
                        Toast.makeText(context, R.string.media_photo_copied, Toast.LENGTH_SHORT).show()
                    }
                    ViewerExport.Share -> {
                        val uri = item.shareUri(context, path)
                        val mime = withContext(Dispatchers.IO) { context.mediaSourceMime(path, item.mime) }
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = mime
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri("", uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, null))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val error = if (action == ViewerExport.Copy) R.string.media_photo_copy_error else R.string.media_export_error
                Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            } finally {
                exportTask = null
            }
        }
    }
    Row(
        modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.72f)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ViewerClose(onClose)
        Column(Modifier.weight(1f)) {
            Text(sender, Modifier.semantics { heading() }, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.date, color = Color.LightGray, style = MaterialTheme.typography.labelMedium)
        }
        Text(stringResource(R.string.media_counter, (index + 1).grouped(), count.grouped()), Modifier.padding(horizontal = 8.dp), color = Color.White)
        Box {
            val task = exportTask
            if (task != null) {
                ViewerExportProgress(if (task.first == ViewerExport.Copy) task.second else null, files)
            } else if (canShow || canExport) IconButton(onClick = { menu = true }) {
                Icon(painterResource(R.drawable.ic_media_more), stringResource(R.string.media_actions), tint = Color.White)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (canShow) DropdownMenuItem(text = { Text(stringResource(R.string.chat_media_show)) }, onClick = {
                    menu = false
                    onShow(item.sourceMessageId)
                })
                if (canExport) {
                    if (item.mime.startsWith("image/") || item.mime.startsWith("video/")) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.media_save)) }, onClick = { export(ViewerExport.Save) })
                    }
                    if (item.isPhoto) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.media_copy)) }, onClick = { export(ViewerExport.Copy) })
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.media_share)) }, onClick = { export(ViewerExport.Share) })
                }
            }
        }
    }
}

/** Three lines of the post's text over the bottom of the picture. A tap shows all of it, another one makes it small again. */
@Composable
private fun ViewerCaption(caption: TdApi.FormattedText, sourceId: Long?, active: Boolean, modifier: Modifier, inside: Modifier) {
    var revealed by remember(caption) { mutableStateOf(emptySet<Int>()) }
    var expanded by remember(caption) { mutableStateOf(false) }
    val mask = stringResource(R.string.message_spoiler_mask).first()
    val blocks = remember(caption, revealed, mask, sourceId) {
        formatMessageText(caption, mask, revealed, timestampSourceId = sourceId) { revealed = revealed + it }
    }
    val scroll = rememberScrollState()
    val cut = !expanded && scroll.maxValue in 1 until Int.MAX_VALUE
    LaunchedEffect(active) { if (!active) expanded = false }
    LaunchedEffect(expanded) { if (!expanded) scroll.scrollTo(0) }
    BackHandler(expanded && active) { expanded = false }
    val style = MaterialTheme.typography.bodyLarge
    val collapsedHeight = with(LocalDensity.current) { (style.lineHeight.toPx() * 3).roundToInt().toDp() }
    OverMediaTheme {
        Box(
            modifier.fillMaxWidth().background(Color.Black.copy(alpha = if (expanded) 0.84f else 0.6f))
                .then(if (LocalReduceMotion.current) Modifier else Modifier.animateContentSize())
                .then(
                    if (!expanded) Modifier
                    else Modifier.clickable(onClickLabel = stringResource(R.string.viewer_caption_collapse)) { expanded = false }
                )
        ) {
            Column(
                inside.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 40.dp, bottom = 8.dp)
                    .heightIn(max = if (expanded) Dp.Infinity else collapsedHeight)
                    .verticalScroll(scroll, enabled = expanded)
            ) {
                MessageTextBlocks(blocks, Color.White, style)
            }
            if (cut || expanded) Icon(
                painterResource(R.drawable.ic_down), null,
                Modifier.align(Alignment.TopEnd).padding(10.dp).size(20.dp).rotate(if (expanded) 0f else 180f), Color.White
            )
            // Links work once the text is open: until then a tap anywhere opens it.
            if (cut) Box(
                Modifier.matchParentSize()
                    .clickable(onClickLabel = stringResource(R.string.viewer_caption_expand)) { expanded = true }
            )
        }
    }
}

private enum class ViewerExport { Save, Share, Copy }

@Composable
private fun ViewerExportProgress(fileId: Int?, files: FileRepository) {
    val progress = if (fileId != null) files.downloadProgress(fileId).collectAsStateWithLifecycle().value else null
    val modifier = Modifier.padding(12.dp).size(24.dp)
    if (progress == null) CircularProgressIndicator(modifier, color = Color.White)
    else CircularProgressIndicator(progress = { progress / 100f }, modifier = modifier, color = Color.White)
}

@Composable
private fun ViewerClose(onClose: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClose, modifier = modifier) {
        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.viewer_close), tint = Color.White)
    }
}

@Composable
@androidx.annotation.OptIn(UnstableApi::class)
private fun ViewerMediaPage(
    item: ViewerMedia,
    immediatePath: String?,
    revealedAtOpen: Boolean,
    active: Boolean,
    files: FileRepository,
    playback: MediaPlaybackController,
    session: MessageSession,
    startPositionMs: Long,
    timestampSeek: ViewerTimestampSeek?,
    onZoom: (Boolean) -> Unit,
    onClose: () -> Unit,
    footer: @Composable ColumnScope.(onControls: Boolean) -> Unit
) {
    var revealed by remember(item.id) { mutableStateOf(revealedAtOpen || !item.image.hasSpoiler) }
    val reduceMotion = LocalReduceMotion.current
    val manualAnimation = reduceMotion && item.loop
    var playingAnimation by remember(item.id, active, reduceMotion) { mutableStateOf(false) }
    val playable = active && (!manualAnimation || playingAnimation)
    val allowed = if (active && item.videoReply != null && !item.silentLoop) {
        session.textAllowed.collectAsStateWithLifecycle(session.composer.value.allowed).value
    } else false
    val replyTarget = item.videoReply?.takeIf { allowed && revealed }
    val canReply by produceState(false, session, replyTarget) {
        value = replyTarget != null && session.viewer.canReply(replyTarget)
    }
    val transform = remember(item.id) { ViewerTransform() }
    val close by rememberUpdatedState(onClose)
    val zoomChanged by rememberUpdatedState(onZoom)
    val thumbnailId = item.image.fileId
    val fileId = item.fileId
    val thumbnailPath = if (thumbnailId == null || !revealed) immediatePath else {
        val path by remember(files, thumbnailId) { files.localPath(thumbnailId) }.collectAsStateWithLifecycle()
        if (active && path == null && thumbnailId != item.fileId && !item.previewOnly) {
            LaunchedEffect(files, thumbnailId) { files.loadVisible(thumbnailId) }
        }
        path ?: immediatePath
    }
    val context = LocalContext.current
    var attempt by remember(item.id) { mutableIntStateOf(0) }
    var failure by remember(item.id, attempt, active) { mutableStateOf<String?>(null) }
    val failed = failure != null
    var downloadFirst by remember(item.id) { mutableStateOf(false) }
    var checkedSource by remember(files, fileId, active, revealed, attempt) { mutableStateOf(false) }
    var availablePath by remember(files, fileId, active, revealed, attempt) { mutableStateOf<String?>(null) }
    val localPath = if (fileId != null && revealed && !item.previewOnly) {
        remember(files, fileId) { files.localPath(fileId) }.collectAsStateWithLifecycle().value
    } else null
    val sourceId = if (item.previewOnly) thumbnailId else fileId
    if (active && revealed && sourceId != null) {
        LaunchedEffect(files, sourceId, attempt, downloadFirst) {
            try {
                if (attempt > 0) files.refreshMedia(sourceId)
                if (item.streamSize != null && !downloadFirst) {
                    availablePath = files.availableMedia(sourceId)
                } else {
                    availablePath = files.loadForPlayback(sourceId, reportFailure = true)
                    if (availablePath == null) failure = context.getString(R.string.viewer_incomplete)
                }
            } catch (error: TdException) {
                failure = context.viewerError(error)
            }
            checkedSource = true
        }
    }
    val restorablePath = if (active && fileId != null && !checkedSource) null else localPath ?: availablePath ?: item.archivedPath
    val streaming = remember(files, fileId, item.streamSize, active, checkedSource, downloadFirst, availablePath) {
        if (active && checkedSource && !downloadFirst && availablePath == null &&
            fileId != null && item.streamSize != null
        ) DataSource.Factory { TdVideoDataSource(files, fileId, item.streamSize) } else null
    }
    val showFull = revealed && streaming == null && !item.previewOnly && (active || !item.motion && !item.loop)
    val fullPath = restorablePath.takeIf { showFull }
    var fitRatio by remember(item.id) { mutableFloatStateOf(item.image.originalAspectRatio) }
    val swipeThreshold = with(LocalDensity.current) { 110.dp.toPx() }
    LaunchedEffect(active) { if (active) zoomChanged(transform.scale > 1f) }
    // The text of the post stands on the video's controls.
    var controlsHeight by remember(item.id) { mutableIntStateOf(0) }

    Box(Modifier.fillMaxSize().clipToBounds()) {
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .pointerInput(item.id, revealed) {
                    if (revealed) detectTapGestures(onDoubleTap = { point ->
                        transform.changeZoom(if (transform.scale > 1f) 1f else 2.5f, point, Offset.Zero, size, fitRatio)
                        zoomChanged(transform.scale > 1f)
                    })
                }
                .pointerInput(item.id, revealed, swipeThreshold) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var movement = Offset.Zero
                        var draggingDown = false
                        var transformed = false
                        var released = false
                        do {
                            val event = awaitPointerEvent()
                            val changes = event.changes
                            val pressed = changes.count { it.pressed }
                            if (changes.any { it.isConsumed && it.pressed }) break
                            if (pressed == 0) {
                                released = true
                                break
                            }
                            if (revealed && (pressed > 1 || transform.scale > 1f || transformed)) {
                                transformed = true
                                val pan = event.calculatePan()
                                val center = if (pressed > 1) event.calculateCentroid(useCurrent = false) else changes.first().position
                                if (center != Offset.Unspecified) {
                                    transform.changeZoom(transform.scale * event.calculateZoom(), center, pan, size, fitRatio)
                                }
                                zoomChanged(transform.scale > 1f)
                                changes.forEach { it.consume() }
                            } else {
                                val delta = changes.first().positionChange()
                                movement += delta
                                if (!draggingDown && abs(movement.x) > viewConfiguration.touchSlop &&
                                    abs(movement.x) >= abs(movement.y)) break
                                if (draggingDown || movement.y > viewConfiguration.touchSlop && movement.y > abs(movement.x)) {
                                    draggingDown = true
                                    transform.dismissOffset = movement.y.coerceAtLeast(0f)
                                    changes.forEach { it.consume() }
                                }
                            }
                        } while (true)
                        if (draggingDown && released && transform.dismissOffset > swipeThreshold) close()
                        transform.dismissOffset = 0f
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val layer = Modifier.fillMaxSize().graphicsLayer {
                scaleX = transform.scale
                scaleY = transform.scale
                translationX = transform.offset.x
                translationY = transform.offset.y + transform.dismissOffset
            }
            if (revealed) {
                if (item.previewOnly && active && checkedSource && !failed) {
                    key(attempt) {
                        ViewerThumbnail(item.image, availablePath ?: thumbnailPath, layer) {
                            failure = context.viewerError(it)
                        }
                    }
                } else ViewerThumbnail(item.image, thumbnailPath, layer)
                if (fullPath != null && !item.motion && !failed) {
                    val pixelWidth = (constraints.maxWidth * 2).coerceIn(1, 4096)
                    val pixelHeight = (constraints.maxHeight * 2).coerceIn(1, 4096)
                    val animate = active && (!manualAnimation || playingAnimation)
                    val request = remember(context, fullPath, pixelWidth, pixelHeight, attempt, animate, item.loop, manualAnimation) {
                        ImageRequest.Builder(context).data(fullPath.coilMediaData()).size(pixelWidth, pixelHeight)
                            .apply {
                                if (animate || !item.loop) decoderFactory(AnimatedImageDecoder.Factory())
                                else decoderFactory(BitmapFactoryDecoder.Factory())
                                if (item.loop) repeatCount(AnimatedImageDrawable.REPEAT_INFINITE)
                            }
                            .crossfade(false).build()
                    }
                    AsyncImage(
                        request, stringResource(item.image.descriptionId), layer,
                        contentScale = ContentScale.Fit,
                        onSuccess = { success ->
                            val image = success.result.image
                            if (image.width > 0 && image.height > 0) fitRatio = image.width.toFloat() / image.height
                        },
                        onError = {
                            if (fileId != null) files.invalidateMissing(fileId, fullPath)
                            failure = context.viewerError(it.result.throwable)
                        }
                    )
                }
            } else {
                TextButton(onClick = { revealed = true }) {
                    Text(stringResource(R.string.message_media_spoiler), color = Color.White)
                }
            }
            if (manualAnimation && active && revealed && !failed && (streaming != null || fullPath != null)) {
                if (!playingAnimation || !item.motion) {
                    IconButton(onClick = { playingAnimation = !playingAnimation }) {
                        Icon(
                            painterResource(if (playingAnimation) R.drawable.ic_pause else R.drawable.ic_play),
                            stringResource(if (playingAnimation) R.string.media_pause else R.string.accessibility_play_animation),
                            tint = Color.White
                        )
                    }
                }
            }
            if (playable && revealed && !failed && item.motion && (streaming != null || fullPath != null)) {
                val uri = remember(streaming, fullPath, fileId) {
                    if (streaming != null) Uri.parse("tdlib://media/$fileId") else fullPath!!.mediaUri()
                }
                key(attempt) {
                    ViewerVideo(
                        uri, streaming, item.loop, silent = item.silentLoop,
                        showControls = !item.silentLoop || manualAnimation,
                        playback, layer, startPositionMs, timestampSeek,
                        onControlsHeight = { controlsHeight = it },
                        onReply = replyTarget?.takeIf { canReply }?.let { target ->
                            { seconds, text -> session.outbox.sendViewerReply(target, seconds, text) }
                        },
                        onError = { error ->
                            if (fileId != null && fullPath != null) files.invalidateMissing(fileId, fullPath)
                            failure = context.viewerError(error)
                        }
                    )
                }
            }
        }
        if (active && revealed && !failed && streaming == null) {
            val loading = if (item.previewOnly) thumbnailId.takeIf { thumbnailPath == null }
                else fileId.takeIf { fullPath == null }
            if (loading != null) ViewerProgress(files, loading, Modifier.align(Alignment.Center))
        }
        // A zoomed picture is not covered by its text.
        val covered by remember(transform) { derivedStateOf { transform.scale <= 1f } }
        if (covered) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    // The header stays free.
                    .padding(top = 64.dp, bottom = with(LocalDensity.current) { controlsHeight.toDp() })
            ) { footer(controlsHeight > 0) }
        }
        if (active && failed) {
            val reason = failure.orEmpty()
            ViewerRetry(
                if (attempt == 0) reason else stringResource(R.string.viewer_retry_failed, reason),
                Modifier.align(Alignment.Center),
                download = if (streaming == null) null else ({
                    downloadFirst = true
                    attempt++
                })
            ) { attempt++ }
        }
    }
}

@Composable
private fun ViewerRetry(error: String, modifier: Modifier, download: (() -> Unit)? = null, retry: () -> Unit) {
    Column(
        modifier.background(Color.Black.copy(alpha = 0.8f)).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(error, color = Color.White)
        if (download != null) TextButton(onClick = download) {
            Text(stringResource(R.string.viewer_download_first), color = Color.White)
        }
        TextButton(onClick = retry) { Text(stringResource(R.string.retry), color = Color.White) }
    }
}

@Composable
private fun ViewerThumbnail(image: MediaImage, path: String?, modifier: Modifier, onError: (Throwable) -> Unit = {}) {
    val description = stringResource(image.descriptionId)
    var loaded by remember(path) { mutableStateOf(false) }
    val mini = remember(image.minithumbnail) { image.minithumbnail?.coilData() }
    if (mini != null && !loaded) {
        AsyncImage(mini, description, modifier, contentScale = ContentScale.Fit)
    }
    if (path != null) {
        val file = remember(path) { path.coilMediaData() }
        AsyncImage(
            file, description, modifier, contentScale = ContentScale.Fit,
            onSuccess = { loaded = true }, onError = { onError(it.result.throwable) }
        )
    }
}

@Composable
private fun ViewerProgress(files: FileRepository, fileId: Int, modifier: Modifier) {
    val progress by remember(files, fileId) { files.downloadProgress(fileId) }.collectAsStateWithLifecycle()
    val percent = progress
    if (percent == null) CircularProgressIndicator(modifier.size(42.dp), color = Color.White)
    else CircularProgressIndicator({ percent / 100f }, modifier.size(42.dp), color = Color.White)
}

private class ViewerTransform {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var dismissOffset by mutableFloatStateOf(0f)

    fun changeZoom(value: Float, focus: Offset, pan: Offset, viewport: IntSize, aspect: Float) {
        val next = value.coerceIn(1f, 4f)
        val center = Offset(viewport.width / 2f, viewport.height / 2f)
        val moved = (offset + center - focus) * (next / scale) + focus - center + pan
        val width = min(viewport.width.toFloat(), viewport.height * aspect)
        val height = min(viewport.height.toFloat(), viewport.width / aspect)
        val x = ((width * next - viewport.width) / 2f).coerceAtLeast(0f)
        val y = ((height * next - viewport.height) / 2f).coerceAtLeast(0f)
        scale = next
        offset = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
    }
}

private fun android.content.Context.viewerError(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    val td = causes.filterIsInstance<TdException>().firstOrNull()
    return when {
        td?.code == 200 && td.message.contains("another downloadFile") -> getString(R.string.viewer_superseded)
        td != null -> getString(R.string.viewer_transfer_error, td.code, td.message.take(180))
        causes.any { it is java.io.FileNotFoundException || it is SecurityException } -> getString(R.string.viewer_missing)
        error is PlaybackException -> getString(
            if (error.errorCode in 4000..4999) R.string.viewer_codec_error else R.string.viewer_player_error,
            error.errorCodeName
        )
        else -> getString(R.string.viewer_image_error)
    }
}
