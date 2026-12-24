package dev.tgclient.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.chatInitials
import dev.tgclient.files.FileRepository
import dev.tgclient.settings.PageHeading
import dev.tgclient.settings.PageRow

/** Names and photos for chat IDs. An ID that is absent is still loading, and one with null is unknown to TDLib. */
@Composable
internal fun rememberChatRows(ids: List<Long>, repository: ProfileRepository): Map<Long, ProfileChatRow?> {
    var rows by remember { mutableStateOf(emptyMap<Long, ProfileChatRow?>()) }
    LaunchedEffect(ids) {
        val missing = ids.filter { it !in rows }
        if (missing.isEmpty()) return@LaunchedEffect
        val found = repository.anyRows(missing).associateBy { it.id }
        rows = rows + missing.associateWith(found::get)
    }
    return rows
}

/** Chats and people chosen one by one, with a row that adds more and a cross on each. */
internal fun LazyListScope.pickedChats(
    title: Int?, add: Int, remove: Int, ids: List<Long>, rows: Map<Long, ProfileChatRow?>, files: FileRepository, enabled: Boolean,
    onAdd: () -> Unit, onRemove: (Long) -> Unit
) {
    if (title != null) item("chats:$title") { PageHeading(stringResource(title)) }
    item("add:$add") { PageRow(stringResource(add), enabled = enabled, onClick = onAdd) }
    items(ids, key = { "$add:$it" }) { id ->
        val context = LocalContext.current
        val row = rows[id]
        val name = when {
            row?.saved == true -> stringResource(R.string.saved_messages)
            row == null && id !in rows -> "…"
            else -> row?.title?.ifBlank { null } ?: stringResource(R.string.untitled_chat)
        }
        val avatar = remember(row, name) {
            ChatAvatar(row?.photoId, chatInitials(context, name), Math.floorMod(id.hashCode(), 8), row?.saved == true)
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).heightIn(min = 56.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Avatar(avatar, files, 40.dp)
            Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(enabled = enabled, onClick = { onRemove(id) }) {
                Icon(painterResource(R.drawable.ic_close), stringResource(remove, name), Modifier.size(20.dp))
            }
        }
    }
}
