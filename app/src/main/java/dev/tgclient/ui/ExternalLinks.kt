package dev.tgclient.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
import androidx.core.net.toUri
import dev.tgclient.MainActivity
import dev.tgclient.R
import kotlinx.coroutines.launch

/** Apps that own t.me links. Listed in the manifest's queries, so that they are visible here. */
internal val officialClients = listOf(
    "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.messenger.beta", "org.thunderdog.challegram"
)

/**
 * Opens a t.me or tg: link in an official client, or else in a browser. A plain intent will not do: when the user has given
 * t.me to this app, Android offers it to no other, browsers included.
 */
internal fun openInOtherApp(context: Context, uri: String) {
    val view = Intent(Intent.ACTION_VIEW, uri.toUri())
    val client = officialClients.map { Intent(view).setPackage(it) }.firstOrNull { it.resolveActivity(context.packageManager) != null }
    val intent = client ?: if (uri.startsWith("tg:", ignoreCase = true)) {
        Intent.createChooser(view, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
    } else {
        Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER).setData(view.data)
    }
    try {
        context.startActivity(intent)
    } catch (failure: ActivityNotFoundException) {
        throw IllegalArgumentException("No app opens $uri", failure) // As the system's UriHandler does.
    }
}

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
