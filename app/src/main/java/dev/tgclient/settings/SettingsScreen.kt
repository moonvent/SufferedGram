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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.archive.MessageArchive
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
    connection: BackgroundConnection,
    archive: MessageArchive,
    channelMediaCache: ChannelMediaCache,
    playback: MediaPlaybackController,
    videoNoteCamera: VideoNoteCamera,
    onDisclaimer: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val position by preferences.folderPosition.collectAsStateWithLifecycle()
    val connected by connection.enabled.collectAsStateWithLifecycle()
    val keepDeleted by archive.enabled.collectAsStateWithLifecycle()
    val archiveRevision by archive.storageRevision.collectAsStateWithLifecycle()
    val size by produceState<MessageArchive.StorageSize?>(null, archive, archiveRevision) { value = archive.sizeOnDisk() }
    var archiveDialog by remember { mutableStateOf(false) }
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
            SelectionPanelSetting(preferences)
            SettingsSwitch(R.string.notification_background_connection, connected, connection::setEnabled)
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
            MediaStorageSettings(preferences, channelMediaCache)
            PlaybackSpeedSettings(playback)
            val autoplay by preferences.autoplayStickers.collectAsStateWithLifecycle()
            SettingsSwitch(R.string.stickers_autoplay, autoplay != false, preferences::setAutoplayStickers)
            VideoNoteFrameRateSetting(preferences, videoNoteCamera)
            ListItem(
                headlineContent = { Text(stringResource(R.string.disclaimer_title)) },
                modifier = Modifier.clickable(onClick = onDisclaimer)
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
                }) { Text(stringResource(R.string.storage_archive_delete)) }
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
private fun <T> ChoiceSetting(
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
private fun MediaStorageSettings(preferences: SettingsPreferences, cache: ChannelMediaCache) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gallery by preferences.savePrivateMedia.collectAsStateWithLifecycle()
    val retention by preferences.channelCache.collectAsStateWithLifecycle()
    var cacheMenuOpen by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var clearFailed by remember { mutableStateOf(false) }
    val cacheRevision by cache.revision.collectAsStateWithLifecycle()
    val storage by produceState<Long?>(null, cache, cacheRevision) { value = cache.storageUsed() }

    SettingsSwitch(R.string.storage_save_private_gallery, gallery != false, preferences::setSavePrivateMedia)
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
            Text(storage?.let { stringResource(R.string.storage_tdlib_used, Formatter.formatFileSize(context, it)) }
                ?: stringResource(R.string.storage_tdlib_unavailable))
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
private fun SettingsSwitch(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)
    )
}
