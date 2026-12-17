package dev.tgclient.notifications

import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.TgApplication

@Composable
internal fun BackgroundConnectionMenuItem(onClose: () -> Unit) {
    val connection = (LocalContext.current.applicationContext as TgApplication).graph.backgroundConnection
    val enabled by connection.enabled.collectAsStateWithLifecycle()
    DropdownMenuItem(
        text = { Text(stringResource(R.string.notification_background_connection)) },
        trailingIcon = { Checkbox(checked = enabled, onCheckedChange = null) },
        onClick = {
            connection.setEnabled(!enabled)
            onClose()
        }
    )
}
