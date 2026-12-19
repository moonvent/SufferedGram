package dev.tgclient.ui

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import kotlinx.coroutines.launch

// Every link the app opens outside itself goes through this: the user sees the full address
// and confirms, since a link text or preview can hide where it really leads.
@Composable
internal fun rememberGuardedUriHandler(target: UriHandler): UriHandler {
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val handler = remember(target) {
        object : UriHandler {
            override fun openUri(uri: String) {
                pending = uri
            }
        }
    }
    pending?.let { uri ->
        val clipboard = LocalClipboard.current
        val scope = rememberCoroutineScope()
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.external_link_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.external_link_warning))
                    SelectionContainer {
                        Text(uri, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    try {
                        target.openUri(uri)
                    } catch (_: IllegalArgumentException) {
                        // No app can open this address.
                    }
                }) { Text(stringResource(R.string.external_link_open)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        pending = null
                        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(uri, uri))) }
                    }) { Text(stringResource(R.string.external_link_copy)) }
                    TextButton(onClick = { pending = null }) { Text(stringResource(R.string.external_link_cancel)) }
                }
            }
        )
    }
    return handler
}
