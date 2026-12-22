package dev.tgclient.stickers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.layoutBounds
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.media.FeedPlayback
import dev.tgclient.media.LocalFeedPlayback
import dev.tgclient.media.loopingMedia
import dev.tgclient.messages.MediaImage
import dev.tgclient.messages.MessageImage
import dev.tgclient.messages.MiniImage
import dev.tgclient.messages.SendMode
import dev.tgclient.messages.SendOptionsTarget
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import dev.tgclient.settings.LocalReduceMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/** A GIF to send. One found by the search bot is sent as that bot's result, a saved one as a file. */
@Immutable
internal data class GifItem(val animation: TdApi.Animation, val queryId: Long = 0L, val resultId: String = "")

internal data class GifPage(val items: List<GifItem>, val next: String)

internal class GifLibrary(private val client: TdClient) {
    val updates get() = client.updates
    private var searchBot = 0L

    suspend fun saved(): List<GifItem> = client.send(TdApi.GetSavedAnimations()).animations.map { GifItem(it) }

    suspend fun remove(gif: GifItem) {
        client.send(TdApi.RemoveSavedAnimation(TdApi.InputFileId(gif.animation.animation.id)))
    }

    /** What Telegram's own GIF bot finds in this chat; an empty query gives what is popular now. */
    suspend fun search(query: String, offset: String, chatId: Long): GifPage {
        val found = client.send(TdApi.GetInlineQueryResults(bot(), chatId, null, query, offset))
        return GifPage(found.results.filterIsInstance<TdApi.InlineQueryResultAnimation>().map {
            GifItem(it.animation, found.inlineQueryId, it.id)
        }, found.nextOffset.orEmpty())
    }

    private suspend fun bot(): Long {
        if (searchBot != 0L) return searchBot
        val name = (client.send(TdApi.GetOption("animation_search_bot_username")) as? TdApi.OptionValueString)?.value
        val chat = client.send(TdApi.SearchPublicChat(name?.takeIf(String::isNotBlank) ?: "gif"))
        return ((chat.type as? TdApi.ChatTypePrivate)?.userId ?: throw TdException(404, "GIF_BOT_NOT_FOUND")).also { searchBot = it }
    }
}

private fun TdApi.Animation.tile(files: FileRepository): MediaImage {
    val still = thumbnail?.takeIf { it.format !is TdApi.ThumbnailFormatMpeg4 }?.file?.also(files::track)
    val ratio = width.coerceAtLeast(1).toFloat() / height.coerceAtLeast(1)
    return MediaImage(
        still?.id, minithumbnail?.let { MiniImage(it.data) }, ratio.coerceIn(0.6f, 2f), R.string.animation,
        loop = loopingMedia(files)
    )
}

/** Saved GIFs, then the popular ones. [onSearch] opens [GifSearchSheet] outside: the keyboard replaces this panel. */
@Composable
internal fun GifPanel(
    library: GifLibrary, chatId: Long, files: FileRepository, enabled: Boolean, whenOnline: Boolean, modifier: Modifier,
    onSearch: () -> Unit, onSend: (GifItem, SendMode) -> Unit
) {
    var saved by remember(library) { mutableStateOf<List<GifItem>?>(null) }
    var changes by remember(library) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(library) { library.updates.collect { if (it is TdApi.UpdateSavedAnimations) changes++ } }
    LaunchedEffect(library, changes) {
        saved = try {
            library.saved()
        } catch (_: TdException) {
            saved.orEmpty()
        }
    }
    Column(modifier) {
        TextButton(onClick = onSearch, modifier = Modifier.padding(horizontal = 8.dp)) {
            Icon(painterResource(R.drawable.ic_search), null, Modifier.padding(end = 6.dp).size(18.dp))
            Text(stringResource(R.string.gifs_search))
        }
        GifGrid(library, "", chatId, saved, files, enabled, whenOnline, Modifier.weight(1f), onSend) { gif ->
            scope.launch {
                try {
                    library.remove(gif)
                } catch (_: TdException) {
                    // The list keeps showing it, so it is clear that nothing changed.
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GifSearchSheet(
    library: GifLibrary, chatId: Long, files: FileRepository, enabled: Boolean, whenOnline: Boolean,
    onDismiss: () -> Unit, onSend: (GifItem, SendMode) -> Unit
) {
    var text by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(text) {
        delay(350)
        query = text.trim()
    }
    val focus = remember { FocusRequester() }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().height(560.dp).imePadding()) {
            OutlinedTextField(
                text, { text = it }, Modifier.focusRequester(focus).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), singleLine = true,
                label = { Text(stringResource(R.string.gifs_search)) }
            )
            LaunchedEffect(focus) { focus.requestFocus() }
            GifGrid(library, query, chatId, emptyList(), files, enabled, whenOnline, Modifier.weight(1f), onSend, null)
        }
    }
}

@Composable
private fun GifGrid(
    library: GifLibrary, query: String, chatId: Long, saved: List<GifItem>?, files: FileRepository,
    enabled: Boolean, whenOnline: Boolean, modifier: Modifier,
    onSend: (GifItem, SendMode) -> Unit, onRemove: ((GifItem) -> Unit)?
) {
    var found by remember(library, query, chatId) { mutableStateOf<GifPage?>(null) }
    var failed by remember(library, query, chatId) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val grid = rememberLazyStaggeredGridState()
    LaunchedEffect(library, query, chatId, attempt) {
        failed = false
        try {
            val first = library.search(query, "", chatId)
            found = first.copy(items = first.items.distinctBy { it.animation.animation.id })
            snapshotFlow { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) to grid.layoutInfo.totalItemsCount }
                .collect { (last, total) ->
                    val page = found ?: return@collect
                    if (page.next.isEmpty() || last < total - 12) return@collect
                    val more = library.search(query, page.next, chatId)
                    found = GifPage((page.items + more.items).distinctBy { it.animation.animation.id }, more.next)
                }
        } catch (_: TdException) {
            failed = true
        }
    }
    val viewport = remember { StickerViewport() }
    val reduceMotion = LocalReduceMotion.current
    val playback = remember(viewport, reduceMotion) { FeedPlayback(viewport, !reduceMotion) }
    val popular = found?.items.orEmpty()
    CompositionLocalProvider(LocalFeedPlayback provides playback) {
        LazyVerticalStaggeredGrid(
            StaggeredGridCells.Adaptive(112.dp), modifier.fillMaxWidth().layoutBounds(viewport.bounds), grid,
            contentPadding = PaddingValues(6.dp), verticalItemSpacing = 4.dp, horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            fun tiles(gifs: List<GifItem>, group: String, remove: ((GifItem) -> Unit)?) =
                items(gifs, key = { "$group${it.animation.animation.id}" }, contentType = { "gif" }) { gif ->
                    GifTile(gif, files, enabled, whenOnline, onSend, remove)
                }

            fun title(text: Int) = item(key = text, span = StaggeredGridItemSpan.FullLine) {
                Text(
                    stringResource(text), Modifier.padding(horizontal = 4.dp, vertical = 2.dp).semantics { heading() },
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge
                )
            }
            if (!saved.isNullOrEmpty()) {
                title(R.string.gifs_saved)
                tiles(saved, "saved", onRemove)
                if (popular.isNotEmpty()) title(R.string.gifs_popular)
            }
            tiles(popular, "found", null)
            if (failed || found == null || found?.items.isNullOrEmpty() && saved.isNullOrEmpty()) {
                // Without a key, or the grid would stay with this row when the GIFs are put above it.
                item(span = StaggeredGridItemSpan.FullLine) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp), Arrangement.Center, Alignment.CenterHorizontally
                    ) {
                        when {
                            failed -> {
                                Text(stringResource(R.string.gifs_error))
                                TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) }
                            }
                            found == null -> CircularProgressIndicator(Modifier.size(22.dp))
                            else -> Text(stringResource(R.string.gifs_empty))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GifTile(
    gif: GifItem, files: FileRepository, enabled: Boolean, whenOnline: Boolean,
    onSend: (GifItem, SendMode) -> Unit, onRemove: ((GifItem) -> Unit)?
) {
    val image = remember(gif, files) { gif.animation.tile(files) }
    SendOptionsTarget(
        enabled, whenOnline, onSend = { onSend(gif, it) }, shape = RoundedCornerShape(8.dp),
        extra = onRemove?.let { remove ->
            { close ->
                DropdownMenuItem({ Text(stringResource(R.string.gifs_remove)) }, onClick = { close(); remove(gif) })
            }
        }
    ) { gestures ->
        androidx.compose.foundation.layout.BoxWithConstraints(gestures.fillMaxWidth()) {
            MessageImage(image, maxWidth, files, loadOnVisibility = true)
        }
    }
}
