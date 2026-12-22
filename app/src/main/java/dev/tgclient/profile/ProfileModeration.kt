package dev.tgclient.profile

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.preview
import dev.tgclient.td.TdException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

private const val ReportTextLimit = 1024

private data class ReportRequest(
    val option: ByteArray = byteArrayOf(),
    val messages: LongArray = longArrayOf(),
    val text: String = ""
)

private sealed interface ReportStep {
    data object Confirm : ReportStep
    data object Loading : ReportStep
    data class Options(val request: ReportRequest, val result: TdApi.ReportChatResultOptionRequired) : ReportStep
    data class Messages(val request: ReportRequest, val candidates: List<TdApi.Message>) : ReportStep
    data class Details(val request: ReportRequest, val optional: Boolean) : ReportStep
    data class Error(val noMessages: Boolean = false) : ReportStep
}

@Composable
internal fun ProfileModerationActions(profile: ProfileSession, chat: ProfileChat, user: TdApi.User, title: String) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var menu by remember(profile) { mutableStateOf(false) }
    var blockPrompt by remember(profile) { mutableStateOf<Boolean?>(null) }
    var blockBusy by remember(profile) { mutableStateOf(false) }
    var report by remember(profile) { mutableStateOf<ReportStep?>(null) }
    var reportJob by remember(profile) { mutableStateOf<Job?>(null) }

    fun submit(request: ReportRequest = ReportRequest(), chooseMessages: Boolean = false) {
        if (report == ReportStep.Loading) return
        report = ReportStep.Loading
        reportJob = scope.launch {
            suspend fun messages(): ReportStep {
                val candidates = profile.reportableMessages()
                return if (candidates.isEmpty()) ReportStep.Error(noMessages = true)
                else ReportStep.Messages(request, candidates)
            }
            report = try {
                if (chooseMessages) messages()
                else when (val result = profile.report(request.option, request.messages, request.text)) {
                    is TdApi.ReportChatResultOk -> {
                        val resultLabel = if (profile.demo) R.string.profile_report_demo else R.string.profile_report_sent
                        Toast.makeText(context, resultLabel, Toast.LENGTH_SHORT).show()
                        null
                    }
                    is TdApi.ReportChatResultOptionRequired -> ReportStep.Options(request, result)
                    is TdApi.ReportChatResultTextRequired ->
                        ReportStep.Details(request.copy(option = result.optionId), result.isOptional)
                    is TdApi.ReportChatResultMessagesRequired ->
                        if (request.messages.isEmpty()) messages() else ReportStep.Error()
                    else -> ReportStep.Error()
                }
            } catch (_: TdException) {
                ReportStep.Error()
            }
        }
    }

    Box {
        IconButton(onClick = { menu = true }) {
            Icon(painterResource(R.drawable.ic_media_more), stringResource(R.string.profile_actions))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (chat.blocked) R.string.profile_unblock else R.string.profile_block)) },
                enabled = !blockBusy,
                onClick = { menu = false; blockPrompt = !chat.blocked }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.profile_report)) },
                onClick = {
                    menu = false
                    if (chat.canReportProfile) report = ReportStep.Confirm else submit(chooseMessages = true)
                }
            )
        }
    }

    blockPrompt?.let { block ->
        val label = stringResource(if (block) R.string.profile_block else R.string.profile_unblock)
        AlertDialog(
            onDismissRequest = { blockPrompt = null },
            title = { Text(label) },
            text = { Text(stringResource(if (block) R.string.profile_block_confirm else R.string.profile_unblock_confirm, title)) },
            dismissButton = { TextButton(onClick = { blockPrompt = null }) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = {
                TextButton(onClick = {
                    blockPrompt = null
                    blockBusy = true
                    scope.launch {
                        try {
                            profile.setBlocked(block)
                        } catch (_: TdException) {
                            Toast.makeText(context, R.string.profile_block_error, Toast.LENGTH_SHORT).show()
                        } finally {
                            blockBusy = false
                        }
                    }
                }) { Text(label) }
            }
        )
    }

    val dismiss = { reportJob?.cancel(); report = null }
    when (val step = report) {
        ReportStep.Confirm -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.profile_report)) },
            text = {
                Column {
                    val confirm = if (chat.canReportSpam) R.string.profile_report_spam_confirm else R.string.profile_report_confirm
                    Text(stringResource(confirm, title))
                    if (user.emojiStatus != null) {
                        Text(stringResource(R.string.profile_report_emoji_status), Modifier.padding(top = 8.dp))
                    }
                }
            },
            dismissButton = { ReportCancel(dismiss) },
            confirmButton = { TextButton(onClick = { submit() }) { Text(stringResource(R.string.profile_report_submit)) } }
        )
        ReportStep.Loading -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.profile_report)) },
            text = { CircularProgressIndicator() },
            confirmButton = { ReportCancel(dismiss) }
        )
        is ReportStep.Options -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(step.result.title.ifBlank { stringResource(R.string.profile_report) }) },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(step.result.options.asList()) { choice ->
                        DropdownMenuItem(
                            text = { Text(choice.text) },
                            onClick = { submit(step.request.copy(option = choice.id, text = "")) }
                        )
                    }
                }
            },
            confirmButton = { ReportCancel(dismiss) }
        )
        is ReportStep.Details -> {
            var detail by remember(step) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(stringResource(R.string.profile_report)) },
                text = {
                    OutlinedTextField(
                        value = detail, onValueChange = { if (it.length <= ReportTextLimit) detail = it },
                        label = { Text(stringResource(R.string.profile_report_details)) }, minLines = 2, maxLines = 5
                    )
                },
                dismissButton = { ReportCancel(dismiss) },
                confirmButton = {
                    TextButton(
                        onClick = { submit(step.request.copy(text = detail.trim())) },
                        enabled = step.optional || detail.isNotBlank()
                    ) { Text(stringResource(R.string.profile_report_submit)) }
                }
            )
        }
        is ReportStep.Messages -> ReportMessages(step.candidates, profile.demo, dismiss) { messages ->
            submit(step.request.copy(messages = messages))
        }
        is ReportStep.Error -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.profile_report)) },
            text = { Text(stringResource(if (step.noMessages) R.string.profile_report_no_messages else R.string.profile_report_error)) },
            confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.ok)) } }
        )
        null -> Unit
    }
}

@Composable
private fun ReportCancel(dismiss: () -> Unit) {
    TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
}

@Composable
private fun ReportMessages(candidates: List<TdApi.Message>, demo: Boolean, dismiss: () -> Unit, onContinue: (LongArray) -> Unit) {
    val context = LocalContext.current
    var selected by remember(candidates) { mutableStateOf<Set<Long>>(emptySet()) }
    val selectedEphemeral = candidates.any { it.id in selected && it.selfDestructType != null }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.profile_report_select_messages)) },
        text = {
            Column {
                val notice = if (demo) R.string.profile_report_demo_notice else R.string.profile_report_message_notice
                Text(stringResource(notice), style = MaterialTheme.typography.bodyMedium)
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 8.dp)) {
                    items(candidates, key = { it.id }) { message ->
                        val checked = message.id in selected
                        val enabled = checked || selected.isEmpty() || (!selectedEphemeral && message.selfDestructType == null)
                        ListItem(
                            headlineContent = {
                                Text(message.content.preview(context), maxLines = 3, overflow = TextOverflow.Ellipsis)
                            },
                            leadingContent = { Checkbox(checked, onCheckedChange = null, enabled = enabled) },
                            modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox) {
                                selected = if (it) selected + message.id else selected - message.id
                            }
                        )
                    }
                }
            }
        },
        dismissButton = { ReportCancel(dismiss) },
        confirmButton = {
            TextButton(onClick = { onContinue(selected.toLongArray()) }, enabled = selected.isNotEmpty()) {
                Text(stringResource(R.string.continue_action))
            }
        }
    )
}
