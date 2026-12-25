package dev.tgclient.messages

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.settings.ConfirmDialog

/** Offers the recordings that could not be sent once more. */
@Composable
internal fun UnsentRecordingsRow(outbox: MessageOutbox) {
    val count by outbox.unsent.collectAsStateWithLifecycle(0)
    var deleting by remember(outbox) { mutableStateOf(false) }
    if (count == 0) return
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            pluralStringResource(R.plurals.unsent_recordings, count, count), Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium
        )
        TextButton(onClick = { deleting = true }) {
            Text(stringResource(R.string.message_delete), color = MaterialTheme.colorScheme.error)
        }
        TextButton(onClick = { outbox.resendUnsent() }) { Text(stringResource(R.string.unsent_recordings_send)) }
    }
    if (deleting) ConfirmDialog(
        pluralStringResource(R.plurals.unsent_recordings_delete, count, count), stringResource(R.string.message_delete),
        onDismiss = { deleting = false }
    ) { outbox.deleteUnsent() }
}
