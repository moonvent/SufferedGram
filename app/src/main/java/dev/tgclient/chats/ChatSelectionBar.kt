package dev.tgclient.chats

import dev.tgclient.ui.grouped
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.notifications.MuteDurationDialog
import dev.tgclient.settings.SelectionPanelSide
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.settings.selectionPanelAlignment
import dev.tgclient.settings.selectionSideDrag

@Composable
internal fun ChatSelectionBar(
    settings: SettingsPreferences,
    selection: ChatSelection,
    enabled: Boolean,
    onClear: () -> Unit,
    onFolders: () -> Unit,
    onPrompt: (ChatAction) -> Unit,
    onAction: (ChatAction, Int) -> Unit
) {
    var durationOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val count = selection.count
    val description = pluralStringResource(R.plurals.chat_selection_count, count, count)
    val side by settings.selectionPanelSide.collectAsStateWithLifecycle()
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).selectionSideDrag(settings).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SelectionButton(R.drawable.ic_close, R.string.chat_clear_selection, true, onClear)
            Text(count.grouped(), Modifier.clearAndSetSemantics { contentDescription = description })
            Box(Modifier.weight(1f), contentAlignment = (side ?: SelectionPanelSide.Right).selectionPanelAlignment) {
                Row {
                    SelectionButton(
                        if (selection.allMuted) R.drawable.ic_chat_unmute else R.drawable.ic_muted,
                        if (selection.allMuted) R.string.profile_unmute else R.string.profile_mute,
                        enabled
                    ) {
                        if (selection.allMuted) onAction(ChatAction.Mute, 0)
                        else durationOpen = true
                    }
                    val read = selection.readAction == ChatAction.MarkRead
                    SelectionButton(
                        if (read) R.drawable.ic_ticks else R.drawable.ic_chat_unread,
                        if (read) R.string.chat_mark_read else R.string.chat_mark_unread,
                        enabled
                    ) { onAction(selection.readAction, 0) }
                    val pin = selection.pinAction == ChatAction.Pin
                    SelectionButton(
                        if (pin) R.drawable.ic_pin else R.drawable.ic_chat_unpin,
                        if (pin) R.string.chat_pin else R.string.chat_unpin,
                        enabled
                    ) { onAction(selection.pinAction, 0) }
                    SelectionButton(R.drawable.ic_folder_custom, R.string.folder_add_to, enabled, onFolders)
                    val archive = selection.archiveAction == ChatAction.Archive
                    SelectionButton(
                        if (archive) R.drawable.ic_folder_archive else R.drawable.ic_chat_unarchive,
                        if (archive) R.string.folder_archive else R.string.chat_unarchive,
                        enabled
                    ) { onAction(selection.archiveAction, 0) }
                    Box {
                        SelectionButton(R.drawable.ic_overflow, R.string.chat_more_actions, enabled) { menuOpen = true }
                        DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                            selection.blockAction?.let { action ->
                                val block = action == ChatAction.Block
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (block) R.string.chat_block else R.string.chat_unblock)) },
                                    leadingIcon = { Icon(painterResource(R.drawable.ic_block), null, Modifier.size(24.dp)) },
                                    onClick = {
                                        menuOpen = false
                                        if (block) onPrompt(action) else onAction(action, 0)
                                    }
                                )
                            }
                            val error = MaterialTheme.colorScheme.error
                            val leave = selection.rows.all { it.leavable }
                            DropdownMenuItem(
                                text = { Text(stringResource(if (leave) R.string.chat_leave else R.string.chat_delete)) },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_archive_trash), null, Modifier.size(24.dp)) },
                                colors = MenuDefaults.itemColors(textColor = error, leadingIconColor = error),
                                onClick = {
                                    menuOpen = false
                                    onPrompt(ChatAction.Delete)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
    if (durationOpen) {
        MuteDurationDialog(
            onDismiss = { durationOpen = false },
            onSelect = { duration ->
                durationOpen = false
                onAction(ChatAction.Mute, duration.seconds)
            }
        )
    }
}

@Composable
private fun SelectionButton(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    enabled: Boolean,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(painterResource(icon), stringResource(label), Modifier.size(24.dp))
    }
}
