package dev.tgclient.messages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.chats.preview
import dev.tgclient.chats.previewText
import dev.tgclient.archive.archiveContent
import dev.tgclient.td.TdException
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduledMessagesSheet(
    session: MessageSession,
    dismiss: () -> Unit
) {
    val state by session.scheduled.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clock = remember(context) { MessageClock(context) }
    val scope = rememberCoroutineScope()
    var openingEdit by remember { mutableStateOf(false) }
    var editFailed by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Long?>(null) }
    var sending by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(session) { session.refreshScheduled() }
    ModalBottomSheet(onDismissRequest = dismiss) {
        LazyColumn(Modifier.heightIn(max = 540.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item { Text(stringResource(R.string.scheduled_messages), style = MaterialTheme.typography.titleLarge) }
            if (editFailed) item {
                Text(stringResource(R.string.message_edit_error), color = MaterialTheme.colorScheme.error)
            }
            if (state.loading && state.messages.isEmpty()) item { CircularProgressIndicator() }
            if (state.failed) item {
                TextButton(onClick = { session.refreshScheduled() }) { Text(stringResource(R.string.retry)) }
            }
            if (state.messages.isEmpty() && !state.loading && !state.failed) item {
                Text(stringResource(R.string.scheduled_empty))
            }
            items(state.messages, key = { it.id }) { message ->
                Column {
                    val label = when (val schedule = message.schedulingState) {
                        is TdApi.MessageSchedulingStateSendAtDate -> clock.dateTime(schedule.sendDate)
                        is TdApi.MessageSchedulingStateSendWhenOnline -> stringResource(R.string.schedule_when_online)
                        is TdApi.MessageSchedulingStateSendWhenVideoProcessed -> stringResource(R.string.scheduled_processing)
                        else -> clock.dateTime(message.date)
                    }
                    Text(label, style = MaterialTheme.typography.labelLarge)
                    Text(message.content.archiveContent().text?.previewText(context)?.takeIf(String::isNotBlank)
                        ?: message.content.preview(context), maxLines = 4)
                    Row {
                        if (message.editTarget() != null) {
                            TextButton(enabled = !openingEdit, onClick = {
                                openingEdit = true
                                editFailed = false
                                scope.launch {
                                    try {
                                        if (session.beginScheduledEdit(message)) dismiss()
                                        else editFailed = true
                                    } catch (_: TdException) {
                                        editFailed = true
                                    } finally {
                                        openingEdit = false
                                    }
                                }
                            }) { Text(stringResource(R.string.message_edit)) }
                        }
                        if (message.sendingState == null) {
                            TextButton(onClick = { sending = message.id }) { Text(stringResource(R.string.scheduled_send_now)) }
                        }
                        TextButton(onClick = { deleting = message.id }) { Text(stringResource(R.string.scheduled_delete)) }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    val target = deleting ?: sending
    if (target != null) {
        val delete = deleting != null
        val label = if (delete) R.string.scheduled_delete else R.string.scheduled_send_now
        val close = { deleting = null; sending = null }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(if (delete) R.string.scheduled_delete_title else R.string.scheduled_send_now_title)) },
            confirmButton = {
                TextButton(onClick = {
                    if (delete) session.deleteScheduled(target) else session.sendScheduledNow(target)
                    close()
                }) { Text(stringResource(label)) }
            },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.scheduled_cancel)) } }
        )
    }
}
