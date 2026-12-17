package dev.tgclient.stickers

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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

@Composable
internal fun StickerPicker(
    library: StickerLibrary,
    files: FileRepository,
    enabled: Boolean,
    whenOnline: Boolean,
    onSend: (TdApi.Sticker, SendMode) -> Unit
) {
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
                item(key = 0L) {
                    FilterChip(
                        selected == 0L, { selected = 0L },
                        label = { Text(stringResource(R.string.stickers_recent)) }
                    )
                }
                items(sets, key = { it.id }) { set ->
                    FilterChip(
                        selected == set.id, { selected = set.id },
                        label = { Text(set.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { StickerSetIcon(set, files) }
                    )
                }
            }
        }
        val setId = selected
        key(setId) {
            StickerRequest(library, if (setId == 0L) recentChanges else setChanges, {
                if (setId == 0L) library.recent() else library.set(setId).stickers
            }) { stickers ->
                StickerGrid(
                    stickers, files, Modifier.weight(1f),
                    if (setId == 0L) R.string.stickers_recent_empty else R.string.stickers_set_empty
                ) { sticker, art ->
                    SendOptionsTarget(enabled, whenOnline, onSend = { onSend(sticker, it) }) { gestures ->
                        Box(gestures.fillMaxSize(), contentAlignment = Alignment.Center) { art() }
                    }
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
    onSelectMessage: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().height(380.dp).padding(horizontal = 16.dp)) {
            TextButton(onClick = onSelectMessage) { Text(stringResource(R.string.message_select)) }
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
                StickerGrid(set.stickers, files, Modifier.weight(1f), R.string.stickers_set_empty) { _, art -> art() }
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
