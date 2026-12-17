package dev.tgclient.messages

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.profile.SearchableProfileChatPicker
import dev.tgclient.td.TdException
import kotlinx.coroutines.launch

@Stable
internal class MessageSelection {
    private var selectedIds by mutableStateOf<Set<Long>>(emptySet())
    private val isActive = derivedStateOf { selectedIds.isNotEmpty() }
    val count get() = selectedIds.size
    val active get() = isActive.value

    fun contains(ids: List<Long>) = ids.any { it in selectedIds }

    fun toggle(row: MessageRow) {
        val ids = row.messageIds.toSet()
        selectedIds = if (contains(row.messageIds)) selectedIds - ids else selectedIds + ids
    }

    fun ids() = selectedIds.toList()
    fun clear() { selectedIds = emptySet() }
}

internal data class PinPrompt(val id: Long, val pinned: Boolean, val options: PinOptions)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MessageActionsSheet(
    row: MessageRow,
    session: MessageSession,
    files: FileRepository,
    canCompose: Boolean,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onForward: () -> Unit,
    onPin: (PinPrompt) -> Unit,
    onEdit: (MessageEdit) -> Unit,
    onDelete: () -> Unit,
    onSelect: () -> Unit
) {
    var actions by remember(row.actionId) { mutableStateOf<MessageActions?>(null) }
    var expanded by remember(row.actionId) { mutableStateOf(false) }
    var failed by remember(row.actionId) { mutableStateOf(false) }
    var retry by remember(row.actionId) { mutableIntStateOf(0) }
    LaunchedEffect(session, row.actionId, retry) {
        if (!row.actionable) return@LaunchedEffect
        failed = false
        try {
            actions = session.messageActions(row.actionId)
        } catch (_: TdException) {
            failed = true
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(max = 480.dp)
                .verticalScroll(rememberScrollState()).padding(bottom = 8.dp)
        ) {
            val available = actions?.reactions.orEmpty()
            if (available.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (choice in if (expanded) available else available.take(7)) key(choice.type) {
                        val chosen = row.reactions.any { it.messageId == row.actionId && it.type == choice.type && it.chosen }
                        IconButton(
                            onClick = { session.react(row.actionId, choice.type); onDismiss() },
                            enabled = chosen || !choice.needsPremium,
                            modifier = Modifier.size(42.dp)
                        ) {
                            ReactionSymbol(choice.type, session, files, large = true)
                        }
                    }
                    if (!expanded && available.size > 7) {
                        IconButton(onClick = { expanded = true }, modifier = Modifier.size(42.dp)) {
                            Icon(painterResource(R.drawable.ic_down), stringResource(R.string.message_reactions_expand))
                        }
                    }
                }
                HorizontalDivider()
            }
            if (row.actionable && actions == null) {
                if (failed) MessageActionRetry(R.string.message_action_load_error) { retry++ }
                else CircularProgressIndicator(Modifier.padding(10.dp).size(22.dp))
            }
            if (canCompose && !row.deleted && (actions?.canReply == true || !row.actionable)) {
                ActionLine(R.string.message_reply) { session.reply(row.actionId); onDismiss() }
            }
            if (row.canCopy) ActionLine(R.string.message_copy, onCopy)
            if (actions?.canForward == true) ActionLine(R.string.message_action_forward, onForward)
            actions?.pinOptions?.let { options ->
                val label = if (row.pinned) R.string.message_action_unpin else R.string.message_action_pin
                ActionLine(label) { onPin(PinPrompt(row.actionId, row.pinned, options)) }
            }
            actions?.edit?.let { edit ->
                ActionLine(R.string.message_edit) { onEdit(edit) }
            }
            if (actions?.canDelete == true) ActionLine(R.string.message_delete, onDelete)
            if (row.actionable) ActionLine(R.string.message_action_select, onSelect)
        }
    }
}

@Composable
private fun ActionLine(label: Int, onClick: () -> Unit) {
    Text(
        stringResource(label),
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 13.dp),
        style = MaterialTheme.typography.bodyLarge
    )
}

@Composable
internal fun PinMessageDialog(prompt: PinPrompt, session: MessageSession, onDismiss: () -> Unit) {
    var notify by remember(prompt) { mutableStateOf(false) }
    var saving by remember(prompt) { mutableStateOf(false) }
    var failed by remember(prompt) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val both = !prompt.pinned && prompt.options == PinOptions.Private
    val change: (Boolean) -> Unit = { onlyMe ->
        if (!saving) {
            saving = true
            failed = false
            scope.launch {
                try {
                    session.setPinned(prompt.id, !prompt.pinned, notify, onlyMe)
                    onDismiss()
                } catch (_: TdException) {
                    failed = true
                } finally {
                    saving = false
                }
            }
        }
    }
    val label = if (prompt.pinned) R.string.message_action_unpin else R.string.message_action_pin
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(label)) },
        text = if (failed || !prompt.pinned && prompt.options == PinOptions.Group) {
            {
                Column {
                    if (!prompt.pinned && prompt.options == PinOptions.Group) {
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !saving) { notify = !notify },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(notify, onCheckedChange = { notify = it }, enabled = !saving)
                            Text(stringResource(R.string.message_pin_notify))
                        }
                    }
                    if (failed) Text(stringResource(R.string.message_pin_error), color = MaterialTheme.colorScheme.error)
                }
            }
        } else null,
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (both) TextButton(onClick = { change(true) }, enabled = !saving) {
                    Text(stringResource(R.string.message_pin_for_me))
                }
                TextButton(onClick = { change(false) }, enabled = !saving) {
                    Text(stringResource(if (both) R.string.message_pin_for_both else label))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text(stringResource(R.string.message_actions_cancel))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MessageSelectionBar(
    selection: MessageSelection,
    preparing: Boolean,
    onClear: () -> Unit,
    onDelete: () -> Unit,
    onForward: () -> Unit
) {
    val count = selection.count
    TopAppBar(
        title = { Text(pluralStringResource(R.plurals.message_selection_count, count, count)) },
        navigationIcon = {
            IconButton(onClick = onClear) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.message_selection_close))
            }
        },
        actions = {
            if (preparing) CircularProgressIndicator(Modifier.padding(end = 14.dp).size(20.dp))
            else {
                IconButton(onClick = onForward) {
                    Icon(painterResource(R.drawable.ic_message_forward), stringResource(R.string.message_action_forward))
                }
                IconButton(onClick = onDelete) {
                    Icon(painterResource(R.drawable.ic_archive_trash), stringResource(R.string.message_delete))
                }
            }
        }
    )
}

@Composable
internal fun MessageForwardPicker(
    request: ForwardRequest,
    session: MessageSession,
    repository: ProfileRepository,
    files: FileRepository,
    onBack: () -> Unit,
    onComplete: () -> Unit
) {
    var targets by remember(request) { mutableStateOf<Set<Long>>(emptySet()) }
    var hideSender by remember(request) { mutableStateOf(false) }
    var sending by remember(request) { mutableStateOf(false) }
    var failed by remember(request) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    BackHandler { if (!sending) onBack() }
    SearchableProfileChatPicker(
        title = stringResource(R.string.message_forward_to),
        repository = repository,
        files = files,
        sending = sending,
        onBack = { if (!sending) onBack() },
        selected = targets,
        onTarget = { id -> targets = if (id in targets) targets - id else targets + id },
        header = {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    Modifier.weight(1f).clickable(enabled = request.canHideSender && !sending) { hideSender = !hideSender },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(hideSender, { hideSender = it }, enabled = request.canHideSender && !sending)
                    Text(stringResource(R.string.message_forward_hide_sender))
                }
                Button(
                    enabled = targets.isNotEmpty() && !sending,
                    onClick = {
                        if (!sending) {
                            sending = true
                            failed = false
                            scope.launch {
                                try {
                                    val result = session.forward(request, targets, hideSender)
                                    if (result.sent == 0) failed = true else {
                                        val message = if (result.sent == result.attempted) {
                                            context.getString(R.string.message_forward_success)
                                        } else context.getString(R.string.message_forward_partial, result.sent, result.attempted)
                                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                        onComplete()
                                    }
                                } finally {
                                    sending = false
                                }
                            }
                        }
                    }
                ) { Text(stringResource(R.string.message_action_forward)) }
            }
            if (sending) CircularProgressIndicator(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).size(22.dp))
            if (failed) Text(
                stringResource(R.string.message_forward_error),
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                color = MaterialTheme.colorScheme.error
            )
        }
    )
}
