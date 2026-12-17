package dev.tgclient.settings

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.archive.MessageArchive
import dev.tgclient.notifications.BackgroundConnection

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    preferences: SettingsPreferences,
    connection: BackgroundConnection,
    archive: MessageArchive,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val position by preferences.folderPosition.collectAsStateWithLifecycle()
    val connected by connection.enabled.collectAsStateWithLifecycle()
    val keepDeleted by archive.enabled.collectAsStateWithLifecycle()
    val size by produceState<Long?>(null, archive) { value = archive.sizeOnDisk() }
    var folderMenuOpen by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                }
            )
        }
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())) {
            Box {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_folders)) },
                    supportingContent = { Text(stringResource((position ?: FolderPosition.LeftRail).label)) },
                    trailingContent = { Icon(painterResource(R.drawable.ic_down), null) },
                    modifier = Modifier.clickable { folderMenuOpen = true }
                )
                DropdownMenu(expanded = folderMenuOpen, onDismissRequest = { folderMenuOpen = false }) {
                    for (choice in FolderPosition.entries) {
                        DropdownMenuItem(
                            text = { Text(stringResource(choice.label)) },
                            onClick = {
                                preferences.setFolderPosition(choice)
                                folderMenuOpen = false
                            }
                        )
                    }
                }
            }
            SettingsSwitch(R.string.notification_background_connection, connected, connection::setEnabled)
            SettingsSwitch(R.string.archive_keep_messages, keepDeleted, archive::setEnabled)
            ListItem(
                headlineContent = {
                    Text(size?.let { stringResource(R.string.archive_size, Formatter.formatFileSize(context, it)) }
                        ?: stringResource(R.string.archive_loading))
                }
            )
        }
    }
}

@Composable
private fun SettingsSwitch(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)
    )
}
