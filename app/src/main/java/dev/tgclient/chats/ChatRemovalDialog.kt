package dev.tgclient.chats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.R

/** What the user is asked to confirm. The chats stay as they were when it opened. */
internal class ChatRemoval(val selection: ChatSelection, val action: ChatAction) {
    val blocking = action == ChatAction.Block
    val leaving = !blocking && selection.rows.all { it.leavable }
    val leavesSome = !blocking && !leaving && selection.rows.any { it.leavable }
    val saved = !blocking && selection.rows.any { it.avatar.saved }
    val people = selection.rows.count { !it.leavable && !it.avatar.saved }
    val forAll = if (blocking) 0 else selection.rows.count { it.deletableForAll }

    /** The actions to run in order. [option] is the dialog's checkbox. */
    fun actions(option: Boolean): List<ChatAction> = when {
        blocking && option -> listOf(ChatAction.Block, ChatAction.Delete)
        option && forAll > 0 -> listOf(ChatAction.DeleteForAll)
        else -> listOf(action)
    }
}

@Composable
internal fun ChatRemovalDialog(removal: ChatRemoval, onDismiss: () -> Unit, onConfirm: (List<ChatAction>) -> Unit) {
    var option by remember(removal) { mutableStateOf(false) }
    val count = removal.selection.count
    val title = when {
        removal.blocking -> R.plurals.chat_block_title
        removal.leaving -> R.plurals.chat_leave_title
        else -> R.plurals.chat_delete_title
    }
    val confirm = when {
        removal.blocking -> R.string.chat_block
        removal.leaving -> R.string.chat_leave
        else -> R.string.chat_delete_confirm
    }
    val optionLabel = when {
        removal.blocking -> pluralStringResource(R.plurals.chat_block_and_delete, count)
        removal.forAll > 0 -> pluralStringResource(R.plurals.chat_delete_for_all, removal.forAll)
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(title, count, count)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    removal.selection.rows.joinToString { it.title }, color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold, maxLines = 4, overflow = TextOverflow.Ellipsis
                )
                if (removal.blocking) Text(stringResource(R.string.chat_block_notice))
                if (removal.leaving) Text(stringResource(R.string.chat_leave_notice))
                if (removal.leavesSome) Text(stringResource(R.string.chat_delete_groups))
                if (removal.saved) Text(stringResource(R.string.chat_delete_saved))
                if (removal.people > 0 && !removal.blocking) Text(stringResource(R.string.chat_delete_messages))
                if (optionLabel != null) Row(
                    Modifier.fillMaxWidth().toggleable(option, role = Role.Checkbox) { option = it }.heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(option, onCheckedChange = null)
                    Text(optionLabel)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(removal.actions(option)) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text(stringResource(confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_removal_cancel)) } }
    )
}
