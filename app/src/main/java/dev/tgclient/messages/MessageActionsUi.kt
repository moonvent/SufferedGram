package dev.tgclient.messages

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import dev.tgclient.ui.AccessibleDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.settings.SelectionPanelSide
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.settings.selectionSideDrag
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.profile.SearchableProfileChatPicker
import dev.tgclient.td.TdException
import kotlinx.coroutines.launch

@Stable
internal class MessageSelection {
    private var selected by mutableStateOf<Map<Long, MessageRow>>(emptyMap())
    private val isActive = derivedStateOf { selected.isNotEmpty() }
    val active get() = isActive.value

    fun contains(row: MessageRow) = row.id in selected

    fun toggle(row: MessageRow) {
        selected = if (contains(row)) selected - row.id else selected + (row.id to row)
    }

    fun rows(feed: List<MessageRow>): List<MessageRow> {
        val current = feed.filter(::contains).associateBy(MessageRow::id)
        return selected.values.map { current[it.id] ?: it }.sortedBy { it.messageIds.firstOrNull() ?: it.id }
    }

    fun clear() { selected = emptyMap() }
}

internal data class PinPrompt(val id: Long, val pinned: Boolean, val options: PinOptions)

@Composable
internal fun MessageSelectionPanel(
    settings: SettingsPreferences,
    rows: List<MessageRow>,
    session: MessageSession,
    files: FileRepository,
    canCompose: Boolean,
    preparing: Boolean,
    savingMedia: Boolean,
    onClear: () -> Unit,
    onCopy: () -> Unit,
    onSaveMedia: () -> Unit,
    onForward: () -> Unit,
    onPin: (PinPrompt) -> Unit,
    onEdit: (MessageEdit) -> Unit,
    onDelete: (List<Long>, Boolean) -> Unit,
    onStopPoll: (Long) -> Unit
) {
    val row = rows.singleOrNull()
    val actionId = row?.actionId?.takeIf { row.actionable }
    var actions by remember(session, actionId) { mutableStateOf<MessageActions?>(null) }
    var expanded by remember(session, actionId) { mutableStateOf(false) }
    var failed by remember(session, actionId) { mutableStateOf(false) }
    var retry by remember(session, actionId) { mutableIntStateOf(0) }
    LaunchedEffect(session, actionId, retry) {
        if (actionId == null) return@LaunchedEffect
        failed = false
        try {
            actions = session.messageActions(actionId)
        } catch (_: TdException) {
            failed = true
        }
    }

    val deletionIds = remember(rows) {
        if (rows.all { it.actionable || (it.kind == MessageKind.Service && !it.deleted) }) {
            rows.flatMap(MessageRow::messageIds)
        } else emptyList()
    }
    var batchDeletion by remember(session, deletionIds) { mutableStateOf<MessageDeletionOptions?>(null) }
    var batchDeletionFailed by remember(session, deletionIds) { mutableStateOf(false) }
    LaunchedEffect(session, deletionIds, retry) {
        if (deletionIds.isEmpty() || deletionIds.singleOrNull() == actionId) return@LaunchedEffect
        batchDeletionFailed = false
        try {
            batchDeletion = session.deletionOptions(deletionIds)
        } catch (_: TdException) {
            batchDeletionFailed = true
        }
    }
    val deletion = if (deletionIds.isNotEmpty() && deletionIds.singleOrNull() == actionId) actions?.deletion
        else batchDeletion

    val side by settings.selectionPanelSide.collectAsStateWithLifecycle()
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val alignment = when (side ?: SelectionPanelSide.Right) {
        SelectionPanelSide.Center -> Alignment.CenterHorizontally
        SelectionPanelSide.Left -> if (ltr) Alignment.Start else Alignment.End
        SelectionPanelSide.Right -> if (ltr) Alignment.End else Alignment.Start
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().selectionSideDrag(settings).windowInsetsPadding(WindowInsets.navigationBars)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClear) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.message_selection_close))
                }
                Text(
                    pluralStringResource(R.plurals.message_selection_count, rows.size, rows.size),
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium
                )
                if (preparing) CircularProgressIndicator(Modifier.padding(end = 14.dp).size(20.dp))
            }
            Column(
                Modifier.fillMaxWidth().heightIn(max = 192.dp).verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                val available = actions?.reactions.orEmpty()
                if (row != null && available.isNotEmpty()) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp, alignment)) {
                        for (choice in if (expanded) available else available.take(7)) key(choice.type) {
                            val chosen = row.reactions.any {
                                it.messageId == row.actionId && it.type == choice.type && it.chosen
                            }
                            IconButton(
                                onClick = { session.react(row.actionId, choice.type); onClear() },
                                enabled = chosen || !choice.needsPremium,
                                modifier = Modifier.size(42.dp)
                            ) {
                                ReactionSymbol(choice.type, session, files, large = true)
                            }
                        }
                        if (available.size > 7) {
                            IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(42.dp)) {
                                val label = if (expanded) R.string.message_reactions_collapse else R.string.message_reactions_expand
                                Icon(
                                    painterResource(R.drawable.ic_down), stringResource(label),
                                    Modifier.rotate(if (expanded) 180f else 0f)
                                )
                            }
                        }
                    }
                    AccessibleDivider()
                }
                if (actionId != null && actions == null) {
                    if (failed) MessageActionRetry(R.string.message_action_load_error) { retry++ }
                    else CircularProgressIndicator(Modifier.padding(10.dp).size(22.dp))
                }
                if (batchDeletionFailed) MessageActionRetry(R.string.message_action_load_error) { retry++ }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp, alignment)) {
                    if (canCompose && row != null && !row.deleted && row.kind != MessageKind.Service &&
                        (actions?.canReply == true || !row.actionable)
                    ) {
                        SelectionAction(R.string.message_reply) { session.reply(row.actionId); onClear() }
                    }
                    if (rows.any(MessageRow::canCopy)) SelectionAction(R.string.message_copy, onClick = onCopy)
                    if (rows.any(MessageRow::hasMediaToSave)) {
                        SelectionAction(R.string.save_selected_media, enabled = !savingMedia, onClick = onSaveMedia)
                    }
                    if (actions?.canForward == true || rows.size > 1 && rows.all(MessageRow::actionable)) {
                        SelectionAction(R.string.message_action_forward, enabled = !preparing, onClick = onForward)
                    }
                    actions?.pinOptions?.let { options ->
                        val label = if (row?.pinned == true) R.string.message_action_unpin else R.string.message_action_pin
                        if (row != null) SelectionAction(label) { onPin(PinPrompt(row.actionId, row.pinned, options)) }
                    }
                    if (row != null && actionId != null) {
                        val poll = row.body.poll
                        if (poll?.canRetract == true) SelectionAction(R.string.poll_retract) {
                            session.answerPoll(actionId, intArrayOf())
                            onClear()
                        }
                        if (poll?.closed == false && actions?.canStopPoll == true) {
                            SelectionAction(R.string.poll_stop) { onStopPoll(actionId) }
                        }
                    }
                    actions?.edit?.let { edit -> SelectionAction(R.string.message_edit) { onEdit(edit) } }
                    if (deletion?.forSelf == true) {
                        val label = if (deletion.plainLabel) R.string.message_delete else R.string.message_delete_self
                        SelectionAction(label, enabled = !preparing, destructive = true) { onDelete(deletionIds, false) }
                    }
                    if (deletion?.forEveryone == true) {
                        val label = if (deletion.plainLabel) R.string.message_delete else R.string.message_delete_all
                        SelectionAction(label, enabled = !preparing, destructive = true) { onDelete(deletionIds, true) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SelectionAction(label: Int, enabled: Boolean = true, destructive: Boolean = false, onClick: () -> Unit) {
    val buttonColors = if (destructive) {
        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
    } else ButtonDefaults.textButtonColors()
    TextButton(onClick = onClick, enabled = enabled, colors = buttonColors) {
        if (destructive) {
            Icon(painterResource(R.drawable.ic_archive_trash), null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(stringResource(label))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumActionsSheet(savingMedia: Boolean, onSave: () -> Unit, onSelect: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        TextButton(onClick = onSave, enabled = !savingMedia, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.save_selected_media))
        }
        TextButton(onClick = onSelect, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.album_select))
        }
    }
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
    var comment by rememberSaveable(request) { mutableStateOf("") }
    var commented by remember(request) { mutableStateOf<Set<Long>>(emptySet()) }
    var hideSender by remember(request) { mutableStateOf(false) }
    var silent by rememberSaveable(request) { mutableStateOf(false) }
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
            OutlinedTextField(
                value = comment,
                onValueChange = { comment = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                label = { Text(stringResource(R.string.message_forward_comment)) },
                enabled = !sending && commented.isEmpty(),
                maxLines = 4
            )
            val canChangeSound = !sending && commented.isEmpty()
            Row(
                Modifier.fillMaxWidth()
                    .toggleable(silent, enabled = canChangeSound, role = Role.Switch) { silent = it }
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.send_without_sound), Modifier.weight(1f))
                Switch(checked = silent, onCheckedChange = null, enabled = canChangeSound)
            }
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
                                    val result = session.forward(request, targets, hideSender, silent, comment.trim(), commented)
                                    commented = result.commented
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
