package dev.tgclient.chats

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.account.PickChatsScreen
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.profile.pickedChats
import dev.tgclient.profile.rememberChatRows
import dev.tgclient.settings.ConfirmDialog
import dev.tgclient.settings.PageActions
import dev.tgclient.settings.PageRow
import dev.tgclient.settings.PageSwitch
import dev.tgclient.settings.SettingsSubpage
import dev.tgclient.settings.pageHeading
import dev.tgclient.settings.pageNote
import dev.tgclient.settings.rememberPageActions
import dev.tgclient.settings.rememberRemote
import dev.tgclient.settings.remote
import dev.tgclient.ui.LimitedTextField
import kotlinx.collections.immutable.ImmutableList

/** The folders that can be edited: everything but All chats and Archive. */
internal fun ImmutableList<ChatFolderTab>.editable(): List<ChatFolderTab> = filter { it.id.value > 0 }

@Composable
internal fun FoldersScreen(folders: ImmutableList<ChatFolderTab>, onOpen: (Int) -> Unit, onCreate: () -> Unit, onBack: () -> Unit) {
    val page = rememberPageActions()
    SettingsSubpage(stringResource(R.string.folders_title), onBack, page) {
        item("create") { PageRow(stringResource(R.string.folder_new), onClick = onCreate) }
        items(folders.editable(), key = { it.id.value }) { tab ->
            PageRow(
                tab.label, trailing = {
                    Icon(painterResource(tab.icon ?: R.drawable.ic_folder_custom), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            ) { onOpen(tab.id.value) }
        }
        pageNote(R.string.folders_hint)
    }
}

private enum class FolderPicker { Included, Excluded }

/** Creates a folder when [id] is null, with [addChats] already in it, or edits an existing one. */
@Composable
internal fun FolderEditScreen(
    id: Int?, addChats: LongArray, folders: ChatFolders, profiles: ProfileRepository, files: FileRepository, onBack: () -> Unit
) {
    val page = rememberPageActions()
    val original = rememberRemote(id) { if (id == null) FolderDraft() else folders.load(id) }
    var edited by remember(id) { mutableStateOf(if (id == null) FolderDraft(included = addChats.toList()) else null) }
    val draft = edited ?: original.value
    var picking by remember { mutableStateOf<FolderPicker?>(null) }
    var choosingIcon by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    val changed = draft != null && draft != original.value
    val back = { if (changed && !page.busy) discarding = true else onBack() }

    val rows = rememberChatRows(draft?.let { it.chats + it.excluded }.orEmpty(), profiles)

    val target = picking
    if (target != null && draft != null) {
        PickChatsScreen(
            stringResource(if (target == FolderPicker.Included) R.string.folder_included else R.string.folder_excluded),
            if (target == FolderPicker.Included) draft.chats else draft.excluded, profiles, files, profiles::anyChats,
            onBack = { picking = null }
        ) { ids ->
            edited = if (target == FolderPicker.Included) draft.withChats(ids) else draft.withExcluded(ids)
            picking = null
        }
        return
    }

    BackHandler(onBack = back)
    SettingsSubpage(
        stringResource(if (id == null) R.string.folder_new else R.string.folder_edit), back, page,
        actions = {
            TextButton(enabled = changed && draft?.valid == true, onClick = {
                val value = draft ?: return@TextButton
                page.run(R.string.folder_save_error) {
                    folders.save(id, value)
                    onBack()
                }
            }) { Text(stringResource(R.string.profile_save)) }
        }
    ) {
        val value = draft
        if (value == null) {
            remote(original) {}
            return@SettingsSubpage
        }
        item("name") {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val label = stringResource(R.string.folder_icon)
                Box(
                    Modifier.padding(top = 8.dp).size(56.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                        .clickable(role = Role.Button) { choosingIcon = true }.semantics { contentDescription = label },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painterResource(folderIcon(value.icon) ?: R.drawable.ic_folder_custom), null, Modifier.size(26.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                LimitedTextField(
                    value.name.text, { edited = value.named(it) }, FolderNameLimit, stringResource(R.string.folder_name),
                    Modifier.weight(1f), enabled = !page.busy, singleLine = true
                )
            }
        }
        pickedChats(
            R.string.folder_included, R.string.folder_add_chats, R.string.folder_remove_chat, value.chats, rows, files, !page.busy,
            onAdd = { picking = FolderPicker.Included }, onRemove = { edited = value.withChats(value.chats - it) }
        )
        // A folder with invite links can't fill itself: the server allows it chosen chats only.
        if (!value.shareable) {
            pageHeading(R.string.folder_types)
            filterRow(FolderFilter.Contacts, R.string.folder_contacts, value, page) { edited = it }
            filterRow(FolderFilter.NonContacts, R.string.folder_non_contacts, value, page) { edited = it }
            filterRow(FolderFilter.Groups, R.string.folder_groups, value, page) { edited = it }
            filterRow(FolderFilter.Channels, R.string.folder_channels, value, page) { edited = it }
            filterRow(FolderFilter.Bots, R.string.folder_bots, value, page) { edited = it }
            pageHeading(R.string.folder_leave_out)
            filterRow(FolderFilter.NoMuted, R.string.folder_muted, value, page) { edited = it }
            filterRow(FolderFilter.NoRead, R.string.folder_read, value, page) { edited = it }
            filterRow(FolderFilter.NoArchived, R.string.folder_archived, value, page) { edited = it }
            pickedChats(
                R.string.folder_excluded, R.string.folder_exclude_chats, R.string.folder_remove_chat, value.excluded, rows, files, !page.busy,
                onAdd = { picking = FolderPicker.Excluded }, onRemove = { edited = value.withExcluded(value.excluded - it) }
            )
        }
        if (!value.hasContent) pageNote(R.string.folder_empty_hint)
        if (id != null) item("delete") {
            Box(Modifier.padding(top = 24.dp)) {
                PageRow(stringResource(R.string.folder_delete), destructive = true, enabled = !page.busy) { deleting = true }
            }
        }
    }

    if (choosingIcon && draft != null) FolderIconDialog(draft.icon, { choosingIcon = false }) {
        choosingIcon = false
        edited = draft.copy(icon = it)
    }
    if (deleting && id != null) ConfirmDialog(
        stringResource(R.string.folder_delete_question), stringResource(R.string.folder_delete), onDismiss = { deleting = false }
    ) {
        page.run(R.string.folder_save_error) {
            folders.delete(id)
            onBack()
        }
    }
    if (discarding) ConfirmDialog(
        stringResource(R.string.profile_discard_question), stringResource(R.string.profile_discard),
        onDismiss = { discarding = false }, onConfirm = onBack
    )
}

private fun LazyListScope.filterRow(filter: FolderFilter, title: Int, draft: FolderDraft, page: PageActions, onChange: (FolderDraft) -> Unit) {
    item(filter.name) {
        PageSwitch(stringResource(title), filter in draft.filters, !page.busy) { onChange(draft.with(filter, it)) }
    }
}

@Composable
private fun FolderIconDialog(current: String?, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_icon)) },
        text = {
            LazyVerticalGrid(GridCells.Adaptive(52.dp), Modifier.heightIn(max = 360.dp)) {
                items(folderIconNames) { name ->
                    val selected = name == current
                    Box(
                        Modifier.padding(4.dp).size(44.dp)
                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, CircleShape)
                            .selectable(selected, role = Role.RadioButton) { onSelect(name) }
                            .semantics { contentDescription = name },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(painterResource(checkNotNull(folderIcon(name))), null, Modifier.size(24.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.message_actions_cancel)) } }
    )
}

/** Puts the chosen chats into folders or takes them out: a tick means that all of them are in the folder. */
@Composable
internal fun AddToFolderDialog(
    chatIds: Set<Long>, tabs: List<ChatFolderTab>, folders: ChatFolders,
    onDismiss: () -> Unit, onCreate: () -> Unit, onApply: (into: Set<Int>, outOf: Set<Int>) -> Unit
) {
    val held = rememberRemote(chatIds, tabs.map { it.id }) { folders.holding(chatIds, tabs.map { it.id.value }) }
    var chosen by remember(held) { mutableStateOf<Set<Int>?>(null) }
    val before = held.value
    val now = chosen ?: before.orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_add_to)) },
        text = {
            LazyColumn {
                if (before == null) item {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        if (held.failed) TextButton(onClick = held::reload) { Text(stringResource(R.string.retry)) }
                        else CircularProgressIndicator()
                    }
                } else items(tabs, key = { it.id.value }) { tab ->
                    val id = tab.id.value
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(id in now, role = Role.Checkbox) { on -> chosen = if (on) now + id else now - id }
                            .heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(painterResource(tab.icon ?: R.drawable.ic_folder_custom), null, Modifier.size(22.dp))
                        Text(tab.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Checkbox(id in now, onCheckedChange = null)
                    }
                }
                item("new") {
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onCreate).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) { Text(stringResource(R.string.folder_new), color = MaterialTheme.colorScheme.primary) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = before != null && now != before, onClick = {
                onApply(now - before.orEmpty(), before.orEmpty() - now)
            }) { Text(stringResource(R.string.profile_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.message_actions_cancel)) } }
    )
}
