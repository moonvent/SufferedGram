package dev.tgclient.messages

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.media.AudioPlayButton
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.MiniPlayer
import dev.tgclient.media.PlaybackItem
import dev.tgclient.media.PlaybackKind
import dev.tgclient.media.SoundBubble
import dev.tgclient.profile.ProfileTopBar
import dev.tgclient.ui.AccessibleDivider
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.ui.grouped
import kotlinx.coroutines.launch

private val gridGap = 2.dp
private val smallestTile = 130.dp

/** All media of the chat over its messages, a tab for each kind. [onShow] leads to the message that holds an item. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SharedMediaScreen(
    session: MessageSession,
    files: FileRepository,
    playback: MediaPlaybackController,
    onMedia: (MediaTap) -> Unit,
    onShow: (Long) -> Unit,
    onOpenPlayback: (chatId: Long, messageId: Long) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val state by session.sharedMedia.state.collectAsStateWithLifecycle()
    val kinds = SharedMediaKind.entries
    val pager = rememberPagerState { kinds.size }
    val scope = rememberCoroutineScope()
    val reduceMotion = LocalReduceMotion.current
    Scaffold(
        topBar = { ProfileTopBar(stringResource(R.string.chat_media_title), onBack) },
        bottomBar = { Column(Modifier.navigationBarsPadding()) { MiniPlayer(playback, onOpenPlayback) } }
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            PrimaryScrollableTabRow(pager.currentPage, edgePadding = 8.dp) {
                kinds.forEachIndexed { index, kind ->
                    val label = stringResource(kind.label)
                    val count = state.counts[kind]?.takeIf { it > 0 }
                    Tab(
                        selected = pager.currentPage == index,
                        onClick = {
                            scope.launch { if (reduceMotion) pager.scrollToPage(index) else pager.animateScrollToPage(index) }
                        },
                        text = {
                            Text(
                                if (count == null) label else stringResource(R.string.chat_media_tab_count, label, count.grouped()),
                                maxLines = 1
                            )
                        },
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            HorizontalPager(pager, Modifier.fillMaxSize(), key = { kinds[it] }) { index ->
                val kind = kinds[index]
                val page = state.page(kind)
                if (page.items.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { SharedMediaEnd(session, kind, page) }
                } else if (kind.grid) {
                    SharedMediaGrid(session, kind, page, files, playback, onMedia, onShow)
                } else {
                    // Playback goes on to the newer messages, as it does in the chat.
                    val queue = remember(page.items) { page.items.asReversed().mapNotNull { it.playback } }
                    LazyColumn(Modifier.fillMaxSize()) {
                        sharedMediaRows(kind, page, files, playback, { queue }, onMedia, onShow)
                        item(key = "end") {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SharedMediaEnd(session, kind, page) }
                        }
                    }
                }
            }
        }
    }
}

/** What follows the last item: the next page as soon as this comes into view, an error, or the note that there is nothing. */
@Composable
private fun SharedMediaEnd(session: MessageSession, kind: SharedMediaKind, page: SharedMediaPage) {
    when {
        page.failed -> MessageActionRetry(R.string.chat_media_error) { session.sharedMedia.load(kind) }
        page.next != null -> {
            LaunchedEffect(page.loading, page.next) { if (!page.loading) session.sharedMedia.load(kind) }
            CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp))
        }
        page.items.isEmpty() -> Text(
            stringResource(kind.empty), Modifier.padding(24.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun SharedMediaGrid(
    session: MessageSession,
    kind: SharedMediaKind,
    page: SharedMediaPage,
    files: FileRepository,
    playback: MediaPlaybackController,
    onMedia: (MediaTap) -> Unit,
    onShow: (Long) -> Unit
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val columns = (maxWidth / smallestTile).toInt().coerceAtLeast(3)
    val tile = (maxWidth - gridGap * (columns - 1)) / columns
    val months = remember(page.items) { page.items.groupBy { it.month } }
    val queue = remember(page.items) { page.items.asReversed().mapNotNull { it.playback } }
    LazyVerticalGrid(
        GridCells.Fixed(columns), Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(gridGap), verticalArrangement = Arrangement.spacedBy(gridGap)
    ) {
        for ((month, items) in months) {
            item(key = month, span = { GridItemSpan(maxLineSpan) }, contentType = "month") { SharedMediaMonth(month) }
            items(items, key = { it.id }, contentType = { kind }) { item ->
                SharedMediaTile(item, tile, files, playback, { queue }, onMedia, onShow)
            }
        }
        item(key = "end", span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SharedMediaEnd(session, kind, page) }
        }
    }
}

@Composable
private fun SharedMediaMonth(month: String) = Text(
    month, Modifier.padding(horizontal = 16.dp, vertical = 10.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall
)

@Composable
private fun SharedMediaTile(
    item: SharedMediaItem,
    size: Dp,
    files: FileRepository,
    playback: MediaPlaybackController,
    queue: () -> List<PlaybackItem>,
    onMedia: (MediaTap) -> Unit,
    onShow: (Long) -> Unit
) {
    var menu by remember(item.id) { mutableStateOf(false) }
    val note = item.body.videoNote
    val image = note?.thumbnail ?: item.body.image ?: return
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        if (note != null && item.playback != null) {
            // A circle this small only plays in full size. The chat below keeps its own player out of the way then.
            MessageImage(
                image.copy(duration = null), size, files, ratio = 1f, circle = true, showPlay = true,
                modifier = Modifier.padding(4.dp).combinedClickable(
                    role = Role.Button, onClickLabel = stringResource(R.string.media_play),
                    onLongClickLabel = stringResource(R.string.media_actions), onLongClick = { menu = true },
                    onClick = {
                        playback.play(item.playback, queue())
                        playback.openFullscreen(image)
                    }
                )
            )
        } else MessageImage(
            image, size, files, ratio = 1f, corner = 0.dp,
            onOpen = { shown, path -> onMedia(MediaTap(item.id, listOf(item.id), shown, path)) },
            onMenu = { menu = true }
        )
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_media_show)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_show_in_chat), null) },
                onClick = { menu = false; onShow(item.id) }
            )
        }
    }
}

private fun LazyListScope.sharedMediaRows(
    kind: SharedMediaKind,
    page: SharedMediaPage,
    files: FileRepository,
    playback: MediaPlaybackController,
    queue: () -> List<PlaybackItem>,
    onMedia: (MediaTap) -> Unit,
    onShow: (Long) -> Unit
) = items(page.items, key = { it.id }, contentType = { kind }) { item ->
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BoxWithConstraints(Modifier.weight(1f)) {
            val width = maxWidth
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (kind == SharedMediaKind.Links) SharedLink(item, files)
                val voice = item.body.voice
                if (voice != null && item.playback != null) SoundBubble(
                    item.playback, voice.waveform, !item.outgoing && !voice.listened, width, playback, queue,
                    onLongClick = null, onDoubleClick = null, title = item.sender
                )
                if (kind != SharedMediaKind.Links) item.body.attachment?.let { attachment ->
                    val audio = item.playback?.takeIf { it.key.kind == PlaybackKind.Audio }
                    FileAttachmentRow(
                        attachment, files, MaterialTheme.colorScheme.onSurface, Modifier.fillMaxWidth(),
                        playbackControl = audio?.let { { AudioPlayButton(it, playback, queue) } }
                    )
                }
                Text(
                    if (voice != null) item.date else stringResource(R.string.chat_media_by, item.sender, item.date),
                    Modifier.padding(start = if (kind == SharedMediaKind.Links) 0.dp else if (voice != null) 56.dp else 50.dp),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(onClick = { onShow(item.id) }) {
            Icon(
                painterResource(R.drawable.ic_show_in_chat), stringResource(R.string.chat_media_show), Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    AccessibleDivider()
}

@Composable
private fun SharedLink(item: SharedMediaItem, files: FileRepository) {
    val uri = LocalUriHandler.current
    val web = item.body.web
    val first = item.links.first()
    val site = remember(first) { first.substringAfter("://").substringBefore('/').removePrefix("www.") }
    val text = remember(item.body.copyText) { item.body.copyText.replace(Regex("\\s+"), " ").trim() }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.padding(top = 2.dp).clickable { uri.openUri(first) }) {
            val picture = web?.image
            if (picture != null) MessageImage(picture.copy(duration = null), 52.dp, files, ratio = 1f)
            else Box(
                Modifier.size(52.dp).background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    site.take(1).uppercase(), style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
        Column {
            Text(
                web?.title?.ifBlank { null } ?: site, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (text.isNotEmpty() && text !in item.links) Text(
                text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            for (link in item.links) Text(
                link, Modifier.fillMaxWidth().clickable { uri.openUri(link) }.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}
