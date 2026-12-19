package dev.tgclient.settings

import android.content.Intent
import android.provider.Settings
import dev.tgclient.notifications.BACKGROUND_CONNECTION_CHANNEL
import androidx.compose.material3.MaterialTheme
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.accounts.AccountManager
import dev.tgclient.archive.MessageArchive
import dev.tgclient.auth.AuthRepository
import dev.tgclient.crypto.DatabaseEncryption
import dev.tgclient.files.ChannelMediaCache
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.PlaybackSpeedOptions
import dev.tgclient.media.SpeedStep
import dev.tgclient.media.VideoNoteCamera
import dev.tgclient.media.VideoNoteFrameRate
import dev.tgclient.media.speedLabel
import dev.tgclient.media.speedNumber
import dev.tgclient.notifications.BackgroundConnection
import dev.tgclient.td.TdException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    preferences: SettingsPreferences,
    storagePreferences: AccountStoragePreferences,
    auth: AuthRepository,
    connection: BackgroundConnection,
    archive: MessageArchive,
    channelMediaCache: ChannelMediaCache,
    playback: MediaPlaybackController,
    videoNoteCamera: VideoNoteCamera,
    accounts: AccountManager,
    onDisclaimer: () -> Unit,
    onDeleteAccount: () -> Unit,
    onDemoLogout: (() -> Unit)? = null,
    onBack: () -> Unit
) {
    var accessibilityOpen by rememberSaveable { mutableStateOf(false) }
    if (accessibilityOpen) {
        AccessibilityScreen(preferences) { accessibilityOpen = false }
        return
    }
    val context = LocalContext.current
    val position by preferences.folderPosition.collectAsStateWithLifecycle()
    val keepDeleted by archive.enabled.collectAsStateWithLifecycle()
    val archiveRevision by archive.storageRevision.collectAsStateWithLifecycle()
    val size by produceState<MessageArchive.StorageSize?>(null, archive, archiveRevision) { value = archive.sizeOnDisk() }
    var archiveDialog by remember { mutableStateOf(false) }
    var folderMenuOpen by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title), Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                }
            )
        }
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())) {
            AccountSwitcher(accounts)
            Box {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_folders)) },
                    supportingContent = { Text(stringResource((position ?: FolderPosition.default).label)) },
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
            ListItem(
                headlineContent = { Text(stringResource(R.string.accessibility_title)) },
                modifier = Modifier.clickable { accessibilityOpen = true }
            )
            SelectionPanelSetting(preferences)
            if (onDemoLogout == null) {
                val connected by connection.enabled.collectAsStateWithLifecycle()
                SettingsSwitch(R.string.notification_background_connection, connected, onChange = connection::setEnabled)
                if (connected) ListItem(
                    headlineContent = { Text(stringResource(R.string.notification_background_hide)) },
                    supportingContent = { Text(stringResource(R.string.notification_background_hide_hint)) },
                    modifier = Modifier.clickable {
                        context.startActivity(
                            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                .putExtra(Settings.EXTRA_CHANNEL_ID, BACKGROUND_CONNECTION_CHANNEL)
                        )
                    }
                )
            }
            SettingsSwitch(R.string.archive_keep_messages, keepDeleted) { keep ->
                if (keep) archive.setEnabled(true) else archiveDialog = true
            }
            ListItem(
                headlineContent = {
                    Text(size?.let { stringResource(R.string.archive_size, Formatter.formatFileSize(context, it.total)) }
                        ?: stringResource(R.string.archive_loading))
                },
                supportingContent = {
                    size?.let { Text(stringResource(R.string.archive_media_size, Formatter.formatFileSize(context, it.media))) }
                }
            )
            LocalDatabaseStatus(auth, archive)
            MediaStorageSettings(storagePreferences, channelMediaCache, demo = onDemoLogout != null)
            PlaybackSpeedSettings(playback)
            val autoplay by preferences.autoplayStickers.collectAsStateWithLifecycle()
            SettingsSwitch(R.string.stickers_autoplay, autoplay != false, onChange = preferences::setAutoplayStickers)
            VideoNoteFrameRateSetting(preferences, videoNoteCamera)
            ListItem(
                headlineContent = { Text(stringResource(R.string.disclaimer_title)) },
                modifier = Modifier.clickable(onClick = onDisclaimer)
            )
            if (onDemoLogout != null) {
                val hideDemoBadge by storagePreferences.hideDemoBadge.collectAsStateWithLifecycle()
                SettingsSwitch(R.string.demo_hide_badge, hideDemoBadge == true, onChange = storagePreferences::setHideDemoBadge)
                ListItem(
                    headlineContent = { Text(stringResource(R.string.demo_log_out)) },
                    modifier = Modifier.clickable(onClick = onDemoLogout)
                )
            }
            ListItem(
                headlineContent = {
                    Text(stringResource(R.string.account_delete_title), color = MaterialTheme.colorScheme.error)
                },
                modifier = Modifier.clickable(onClick = onDeleteAccount)
            )
        }
    }
    if (archiveDialog) {
        AlertDialog(
            onDismissRequest = { archiveDialog = false },
            title = { Text(stringResource(R.string.storage_archive_dialog_title)) },
            text = { Text(stringResource(R.string.storage_archive_dialog_body)) },
            confirmButton = {
                TextButton(onClick = {
                    archive.setEnabled(false, deleteMedia = true)
                    archiveDialog = false
                }) {
                    val tint = MaterialTheme.colorScheme.error
                    Icon(painterResource(R.drawable.ic_archive_trash), null, tint = tint)
                    Text(stringResource(R.string.storage_archive_delete), Modifier.padding(start = 6.dp), color = tint)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    archive.setEnabled(false)
                    archiveDialog = false
                }) { Text(stringResource(R.string.storage_archive_keep)) }
            }
        )
    }
}

@Composable
private fun PlaybackSpeedSettings(playback: MediaPlaybackController) {
    val options by playback.speedOptions.collectAsStateWithLifecycle()
    ChoiceSetting(R.string.settings_speed_step, options.step, SpeedStep.entries, { speedNumber(it.value) }, playback::setSpeedStep)
    ChoiceSetting(R.string.settings_maximum_speed, options.maximum, PlaybackSpeedOptions.maximumChoices, { speedLabel(it) }, playback::setMaximumSpeed)
}

@Composable
private fun VideoNoteFrameRateSetting(preferences: SettingsPreferences, camera: VideoNoteCamera) {
    val supported by produceState(false, camera) { value = camera.supports60() }
    if (!supported) return
    val rate by preferences.videoNoteFrameRate.collectAsStateWithLifecycle()
    ChoiceSetting(
        R.string.settings_video_note_frame_rate, rate ?: VideoNoteFrameRate.Smooth, VideoNoteFrameRate.entries,
        { stringResource(R.string.settings_video_note_fps, it.fps) }, preferences::setVideoNoteFrameRate
    )
}

@Composable
internal fun <T> ChoiceSetting(
    title: Int,
    current: T,
    choices: List<T>,
    label: @Composable (T) -> String,
    onChange: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        ListItem(
            headlineContent = { Text(stringResource(title)) },
            supportingContent = { Text(label(current)) },
            trailingContent = { Icon(painterResource(R.drawable.ic_down), null) },
            modifier = Modifier.clickable { expanded = true }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (choice in choices) {
                DropdownMenuItem(
                    text = { Text(label(choice)) },
                    trailingIcon = if (choice == current) {
                        { Icon(painterResource(R.drawable.ic_tick), null) }
                    } else null,
                    modifier = Modifier.semantics { selected = choice == current },
                    onClick = {
                        onChange(choice)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun LocalDatabaseStatus(auth: AuthRepository, archive: MessageArchive) {
    val td by auth.databaseEncryption.collectAsStateWithLifecycle()
    val local by archive.databaseEncryption.collectAsStateWithLifecycle()
    val label = when {
        td == DatabaseEncryption.Demo -> R.string.local_database_demo
        local == DatabaseEncryption.Unavailable -> R.string.local_database_archive_unavailable
        local == DatabaseEncryption.MigrationFailed -> R.string.local_database_archive_deferred
        td == DatabaseEncryption.MigrationFailed -> R.string.local_database_td_deferred
        local == DatabaseEncryption.Opening || td == DatabaseEncryption.Opening -> R.string.local_database_migrating
        td == DatabaseEncryption.RestartRequired -> R.string.local_database_restart
        else -> R.string.local_database_encrypted
    }
    ListItem(headlineContent = { Text(stringResource(label)) })
}

@Composable
private fun MediaStorageSettings(preferences: AccountStoragePreferences, cache: ChannelMediaCache, demo: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gallery by preferences.savePrivateMedia.collectAsStateWithLifecycle()
    val retention by preferences.channelCache.collectAsStateWithLifecycle()
    var cacheMenuOpen by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var clearFailed by remember { mutableStateOf(false) }
    val cacheRevision by cache.revision.collectAsStateWithLifecycle()
    val storage by produceState<Long?>(null, cache, cacheRevision) { value = cache.storageUsed() }

    SettingsSwitch(R.string.storage_save_private_gallery, gallery != false, onChange = preferences::setSavePrivateMedia)
    Box {
        ListItem(
            headlineContent = { Text(stringResource(R.string.storage_channel_cache)) },
            supportingContent = { Text(stringResource((retention ?: ChannelCache.TwoDays).label)) },
            trailingContent = { Icon(painterResource(R.drawable.ic_down), null) },
            modifier = Modifier.clickable { cacheMenuOpen = true }
        )
        DropdownMenu(expanded = cacheMenuOpen, onDismissRequest = { cacheMenuOpen = false }) {
            for (choice in ChannelCache.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(choice.label)) },
                    onClick = {
                        preferences.setChannelCache(choice)
                        cacheMenuOpen = false
                    }
                )
            }
        }
    }
    ListItem(
        headlineContent = {
            val label = if (demo) R.string.demo_storage_used else R.string.storage_tdlib_used
            val unavailable = if (demo) R.string.demo_storage_unavailable else R.string.storage_tdlib_unavailable
            Text(storage?.let { stringResource(label, Formatter.formatFileSize(context, it)) }
                ?: stringResource(unavailable))
        }
    )
    ListItem(
        headlineContent = {
            Text(stringResource(if (clearing) R.string.storage_channel_clearing else R.string.storage_channel_clear))
        },
        supportingContent = if (clearFailed) {
            { Text(stringResource(R.string.storage_channel_clear_failed)) }
        } else null,
        modifier = Modifier.clickable(enabled = !clearing) {
            clearing = true
            clearFailed = false
            scope.launch {
                try {
                    cache.clearNow()
                } catch (_: TdException) {
                    clearFailed = true
                } catch (_: android.database.sqlite.SQLiteException) {
                    clearFailed = true
                } finally {
                    clearing = false
                }
            }
        }
    )
}

@Composable
internal fun SettingsSwitch(
    label: Int, checked: Boolean, supporting: Int? = null, onChange: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        supportingContent = supporting?.let { { Text(stringResource(it)) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)
    )
}
