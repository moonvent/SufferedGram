package dev.tgclient.stickers

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.messages.SendMode
import dev.tgclient.messages.SendOptionsTarget
import dev.tgclient.td.TdException
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

@Composable
internal fun StickerPicker(
    library: StickerLibrary,
    files: FileRepository,
    enabled: Boolean,
    whenOnline: Boolean,
    gifs: GifLibrary,
    chatId: Long,
    gifTab: MutableState<Boolean>,
    onSearchGifs: () -> Unit,
    onSendGif: (GifItem, SendMode) -> Unit,
    onSend: (TdApi.Sticker, SendMode) -> Unit
) {
    var showGifs by gifTab
    var recommended by remember(library) { mutableStateOf(false) }
    var browse by remember(library) { mutableStateOf<Long?>(null) }
    var selected by remember(library) { mutableLongStateOf(0L) }
    var installedChanges by remember(library) { mutableIntStateOf(0) }
    var recentChanges by remember(library) { mutableIntStateOf(0) }
    var setChanges by remember(library) { mutableIntStateOf(0) }
    LaunchedEffect(library) {
        library.updates.collect { update ->
            when (update) {
                is TdApi.UpdateRecentStickers -> if (!update.isAttached) recentChanges++
                is TdApi.UpdateInstalledStickerSets -> if (update.stickerType is TdApi.StickerTypeRegular) installedChanges++
                is TdApi.UpdateStickerSet -> if (update.stickerSet.id == selected) setChanges++
            }
        }
    }
    Column(Modifier.fillMaxWidth().height(280.dp)) {
        StickerRequest(library, installedChanges, library::installed) { sets ->
            LaunchedEffect(sets) {
                if (selected != 0L && sets.none { it.id == selected }) selected = 0L
            }
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item(key = "gifs") {
                    FilterChip(showGifs, { showGifs = true }, label = { Text(stringResource(R.string.gifs)) })
                }
                item(key = 0L) {
                    FilterChip(
                        !showGifs && !recommended && selected == 0L, { selected = 0L; recommended = false; showGifs = false },
                        label = { Text(stringResource(R.string.stickers_recent)) }
                    )
                }
                item(key = "recommended") {
                    FilterChip(
                        !showGifs && recommended, { recommended = true; showGifs = false },
                        label = { Text(stringResource(R.string.stickers_recommended)) }
                    )
                }
                items(sets, key = { it.id }) { set ->
                    FilterChip(
                        !showGifs && !recommended && selected == set.id, { selected = set.id; recommended = false; showGifs = false },
                        label = { Text(set.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { StickerSetIcon(set, files) }
                    )
                }
            }
        }
        browse?.let { id ->
            StickerSetSheet(library, files, id, onDismiss = { browse = null })
        }
        val setId = selected
        if (showGifs) GifPanel(gifs, chatId, files, enabled, whenOnline, Modifier.weight(1f), onSearchGifs, onSendGif)
        else if (recommended) {
            StickerRequest(library, installedChanges, library::recommended) { sets ->
                if (sets.isEmpty()) Text(stringResource(R.string.stickers_set_empty), Modifier.padding(16.dp))
                LazyColumn(Modifier.weight(1f)) {
                    items(sets, key = { it.id }) { set ->
                        Column(Modifier.fillMaxWidth().clickable { browse = set.id }.padding(12.dp)) {
                            Text(set.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (cover in set.covers.take(5)) {
                                    val art = remember(cover, files) { cover.toStickerContent(files) }
                                    StickerArt(art, files, 54.dp, thumbnailOnly = true)
                                }
                            }
                        }
                    }
                }
            }
        } else key(setId) {
            StickerRequest(library, if (setId == 0L) recentChanges else setChanges, {
                if (setId == 0L) library.recent() else library.set(setId).stickers
            }) { stickers ->
                StickerGrid(
                    stickers, files, Modifier.weight(1f),
                    if (setId == 0L) R.string.stickers_recent_empty else R.string.stickers_set_empty
                ) { sticker, art ->
                    StickerSendTile(sticker, files, enabled, whenOnline, onSend, art)
                }
            }
        }
    }
}

@Composable
private fun StickerSetIcon(set: TdApi.StickerSetInfo, files: FileRepository) {
    val content = remember(set, files) {
        val cover = set.covers.firstOrNull()?.toStickerContent(files)
        val thumbnail = set.thumbnail
        val asset = thumbnail?.toStickerAsset(files)
        if (asset != null) {
            StickerContent(cover?.emoji.orEmpty(), thumbnail.width, thumbnail.height, set.id, asset, null)
        } else cover
    }
    content?.let { StickerArt(it, files, 22.dp, thumbnailOnly = true, description = set.title) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StickerSetSheet(
    library: StickerLibrary,
    files: FileRepository,
    setId: Long,
    onDismiss: () -> Unit,
    onSelectMessage: (() -> Unit)? = null
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().height(380.dp).padding(horizontal = 16.dp)) {
            if (onSelectMessage != null) TextButton(onClick = onSelectMessage) { Text(stringResource(R.string.message_select)) }
            StickerRequest(library, setId, { library.set(setId) }) { set ->
                val scope = rememberCoroutineScope()
                var installed by remember(set) { mutableStateOf(set.isInstalled && !set.isArchived) }
                var changing by remember(set) { mutableStateOf(false) }
                var failed by remember(set) { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        set.title, Modifier.weight(1f), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge
                    )
                    TextButton(enabled = !changing, onClick = {
                        changing = true
                        failed = false
                        scope.launch {
                            try {
                                library.change(setId, !installed)
                                installed = !installed
                            } catch (_: TdException) {
                                failed = true
                            } finally {
                                changing = false
                            }
                        }
                    }) {
                        Text(stringResource(if (installed) R.string.stickers_remove_set else R.string.stickers_add_set))
                    }
                }
                if (failed) Text(stringResource(R.string.stickers_change_error), color = MaterialTheme.colorScheme.error)
                var preview by remember(set) { mutableStateOf<TdApi.Sticker?>(null) }
                preview?.let { sticker ->
                    androidx.compose.ui.window.Dialog(onDismissRequest = { preview = null }) {
                        Box(Modifier.size(280.dp).clickable { preview = null }, contentAlignment = Alignment.Center) {
                            StickerArt(remember(sticker, files) { sticker.toStickerContent(files) }, files, 260.dp, play = true)
                        }
                    }
                }
                StickerGrid(set.stickers, files, Modifier.weight(1f), R.string.stickers_set_empty) { sticker, art ->
                    Box(Modifier.fillMaxSize().clickable(onClickLabel = stringResource(R.string.sticker_preview)) {
                        preview = sticker
                    }, contentAlignment = Alignment.Center) { art() }
                }
            }
        }
    }
}

@Composable
private fun StickerGrid(
    stickers: Array<TdApi.Sticker>,
    files: FileRepository,
    modifier: Modifier,
    emptyMessage: Int,
    tile: @Composable (TdApi.Sticker, @Composable () -> Unit) -> Unit
) {
    if (stickers.isEmpty()) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Text(stringResource(emptyMessage)) }
        return
    }
    val distinct = remember(stickers) { stickers.distinctBy { it.sticker.id } }
    LazyVerticalGrid(columns = GridCells.Adaptive(74.dp), modifier = modifier.fillMaxWidth()) {
        items(distinct, key = { it.sticker.id }) { sticker ->
            val content = remember(sticker, files) { sticker.toStickerContent(files) }
            Box(Modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
                tile(sticker) { StickerArt(content, files, 62.dp, thumbnailOnly = true) }
            }
        }
    }
}

@Composable
private fun <T> StickerRequest(
    library: StickerLibrary,
    revision: Any,
    load: suspend () -> T,
    content: @Composable (T) -> Unit
) {
    var result by remember(library) { mutableStateOf<T?>(null) }
    var retry by remember(library) { mutableIntStateOf(0) }
    var failed by remember(library) { mutableStateOf(false) }
    LaunchedEffect(library, revision, retry) {
        failed = false
        try {
            result = load()
        } catch (_: TdException) {
            failed = true
        }
    }
    val data = result
    when {
        data != null -> content(data)
        failed -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text(stringResource(R.string.stickers_load_error), Modifier.weight(1f))
            TextButton(onClick = { retry++ }) { Text(stringResource(R.string.retry)) }
        }
        else -> Box(Modifier.fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(22.dp))
        }
    }
}

private fun singleEmoji(text: String): String? {
    if (text.isEmpty() || text.length > 64) return null
    val emoji = text.trim()
    if (emoji.isEmpty() || !UCharacter.hasBinaryProperty(emoji.codePointAt(0), UProperty.EMOJI)) return null
    // Digits, # and * only count as emoji as part of a keycap sequence.
    if (emoji.first() in "0123456789#*" && !emoji.endsWith('\u20e3')) return null
    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
    boundaries.setText(emoji)
    return emoji.takeIf { boundaries.next() == emoji.length }
}

@Composable
internal fun StickerSuggestions(
    text: String,
    chatId: Long,
    library: StickerLibrary,
    files: FileRepository,
    enabled: Boolean,
    whenOnline: Boolean,
    onSend: (TdApi.Sticker, SendMode) -> Unit
) {
    val emoji = remember(text) { singleEmoji(text) } ?: return
    key(emoji, library, chatId) {
        var stickers by remember { mutableStateOf(emptyList<TdApi.Sticker>()) }
        LaunchedEffect(Unit) {
            delay(150)
            try {
                stickers = library.suggestions(emoji, chatId)
            } catch (_: TdException) {
                // Suggestions are optional. The emoji can still be sent as text.
            }
        }
        if (stickers.isNotEmpty()) LazyRow(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(stickers, key = { it.sticker.id }) { sticker ->
                Box(Modifier.size(76.dp)) {
                    StickerSendTile(sticker, files, enabled, whenOnline, onSend) {
                        val art = remember(sticker, files) { sticker.toStickerContent(files) }
                        StickerArt(art, files, 66.dp, thumbnailOnly = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun StickerSendTile(
    sticker: TdApi.Sticker,
    files: FileRepository,
    enabled: Boolean,
    whenOnline: Boolean,
    onSend: (TdApi.Sticker, SendMode) -> Unit,
    art: @Composable () -> Unit
) {
    SendOptionsTarget(enabled, whenOnline, onSend = { onSend(sticker, it) }, shape = RoundedCornerShape(10.dp), preview = {
        Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
            StickerArt(remember(sticker, files) { sticker.toStickerContent(files) }, files, 200.dp, play = true)
        }
    }) { gestures ->
        Box(gestures.fillMaxSize(), contentAlignment = Alignment.Center) { art() }
    }
}
