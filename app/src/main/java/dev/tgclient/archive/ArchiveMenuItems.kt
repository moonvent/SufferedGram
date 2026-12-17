package dev.tgclient.archive

import android.text.format.Formatter
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R

@Composable
internal fun ArchiveMenuItems() {
    val context = LocalContext.current
    val archive = context.messageArchive()
    val enabled by archive.enabled.collectAsStateWithLifecycle()
    val size by produceState<Long?>(null, archive) { value = archive.sizeOnDisk() }
    DropdownMenuItem(
        text = { Text(stringResource(R.string.archive_keep_messages)) },
        trailingIcon = { Switch(checked = enabled, onCheckedChange = null) },
        onClick = { archive.setEnabled(!enabled) }
    )
    DropdownMenuItem(
        text = {
            Text(size?.let { stringResource(R.string.archive_size, Formatter.formatFileSize(context, it)) }
                ?: stringResource(R.string.archive_loading))
        },
        enabled = false,
        onClick = {}
    )
}
