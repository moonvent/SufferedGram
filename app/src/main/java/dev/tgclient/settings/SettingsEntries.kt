package dev.tgclient.settings

import android.content.Intent
import android.database.sqlite.SQLiteException
import android.provider.Settings
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.account.AccountPage
import dev.tgclient.archive.MessageArchive
import dev.tgclient.auth.AuthRepository
import dev.tgclient.calls.CallsFeature
import dev.tgclient.crypto.DatabaseEncryption
import dev.tgclient.files.ChannelMediaCache
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.PlaybackSpeedOptions
import dev.tgclient.media.VoiceMicrophone
import dev.tgclient.media.SpeedStep
import dev.tgclient.media.VideoNoteCamera
import dev.tgclient.media.VideoNoteFrameRate
import dev.tgclient.media.VideoNoteFrontZoom
import dev.tgclient.media.zoomLabel
import dev.tgclient.media.speedLabel
import dev.tgclient.media.speedNumber
import dev.tgclient.notifications.BACKGROUND_CONNECTION_CHANNEL
import dev.tgclient.notifications.BackgroundConnection
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.td.TdException
import dev.tgclient.ui.ReadingScale
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Composable
internal fun serviceSettings(onOpen: (AccountPage) -> Unit): List<SettingsEntry> = listOf(
    pageSetting(AccountPage.Premium, SettingsCategory.Account, R.string.premium_title, R.string.settings_search_premium, onOpen),
    pageSetting(AccountPage.Stars, SettingsCategory.Account, R.string.stars_title, R.string.settings_search_stars, onOpen)
)

@Composable
internal fun privacySettings(onOpen: (AccountPage) -> Unit): List<SettingsEntry> = listOf(
    pageSetting(
        AccountPage.Privacy, SettingsCategory.Privacy, R.string.privacy_title, R.string.settings_search_privacy, onOpen,
        stringResource(R.string.privacy_summary)
    ),
    pageSetting(AccountPage.TwoStep, SettingsCategory.Privacy, R.string.password_title, R.string.settings_search_password, onOpen),
    pageSetting(AccountPage.LoginEmail, SettingsCategory.Privacy, R.string.login_email_title, R.string.settings_search_login_email, onOpen),
    pageSetting(AccountPage.AutoDelete, SettingsCategory.Privacy, R.string.auto_delete_title, R.string.settings_search_auto_delete, onOpen),
    pageSetting(AccountPage.Blocked, SettingsCategory.Privacy, R.string.blocked_title, R.string.settings_search_blocked, onOpen),
    pageSetting(AccountPage.Devices, SettingsCategory.Privacy, R.string.devices_title, R.string.settings_search_devices, onOpen)
)

@Composable
private fun pageSetting(
    page: AccountPage, category: SettingsCategory, @StringRes title: Int, @StringRes keywords: Int, onOpen: (AccountPage) -> Unit,
    summary: String? = null
): SettingsEntry = setting("page:${page.name}", category, title, keywords, summary) { ActionSettingRow(it) { onOpen(page) } }

/** The way to write to the developer: a chat with the support bot. Absent until the bot is known. */
@Composable
internal fun supportSetting(): SettingsEntry? {
    val bot = stringResource(R.string.developer_bot_username).ifBlank { return null }
    val uri = LocalUriHandler.current
    return setting(
        "support", SettingsCategory.About, R.string.contact_developer, R.string.settings_search_developer,
        stringResource(R.string.developer_bot_summary, bot)
    ) { ActionSettingRow(it) { uri.openUri("https://t.me/$bot") } }
}

@Composable
internal fun chatSettings(preferences: SettingsPreferences, onFolders: () -> Unit): List<SettingsEntry> {
    val position by preferences.folderPosition.collectAsStateWithLifecycle()
    val side by preferences.selectionPanelSide.collectAsStateWithLifecycle()
    val newestAtBottom by preferences.newestAtBottom.collectAsStateWithLifecycle()
    val keepArchived by preferences.keepArchivedWhenWriting.collectAsStateWithLifecycle()
    val forwardToArchived by preferences.forwardToArchived.collectAsStateWithLifecycle()
    val showLinkTargets by preferences.showLinkTargets.collectAsStateWithLifecycle()
    return listOf(
        setting("edit_folders", SettingsCategory.Chats, R.string.folders_title, R.string.settings_search_edit_folders) {
            ActionSettingRow(it, onClick = onFolders)
        },
        choiceSetting(
            "folders", SettingsCategory.Chats, R.string.settings_folders, R.string.settings_search_folders,
            position ?: FolderPosition.default, FolderPosition.entries, { stringResource(it.label) },
            onChange = preferences::setFolderPosition
        ),
        switchSetting(
            "newest_at_bottom", SettingsCategory.Chats, R.string.settings_newest_bottom, R.string.settings_search_newest_bottom,
            newestAtBottom != false, stringResource(R.string.settings_newest_bottom_summary), preferences::setNewestAtBottom
        ),
        choiceSetting(
            "selection_panel", SettingsCategory.Chats, R.string.selection_panel_setting, R.string.settings_search_selection,
            side ?: SelectionPanelSide.Right, SelectionPanelSide.entries, { stringResource(it.label) },
            onChange = preferences::setSelectionPanelSide
        ),
        switchSetting(
            "link_targets", SettingsCategory.Chats, R.string.settings_link_targets, R.string.settings_search_link_targets,
            showLinkTargets != false, stringResource(R.string.settings_link_targets_summary), preferences::setShowLinkTargets
        ),
        switchSetting(
            "keep_archived", SettingsCategory.Chats, R.string.settings_keep_archived, R.string.settings_search_keep_archived,
            keepArchived != false, stringResource(R.string.settings_keep_archived_summary), preferences::setKeepArchivedWhenWriting
        ),
        switchSetting(
            "forward_to_archived", SettingsCategory.Chats, R.string.settings_forward_archived, R.string.settings_search_forward_archived,
            forwardToArchived == true, stringResource(R.string.settings_forward_archived_summary), preferences::setForwardToArchived
        )
    )
}

@Composable
internal fun mediaSettings(
    preferences: SettingsPreferences,
    storage: AccountStoragePreferences,
    playback: MediaPlaybackController,
    camera: VideoNoteCamera
): List<SettingsEntry> {
    val speed by playback.speedOptions.collectAsStateWithLifecycle()
    val microphone by preferences.voiceMicrophone.collectAsStateWithLifecycle()
    val pauseForVoice by preferences.pauseMusicForVoice.collectAsStateWithLifecycle()
    val pauseForMedia by preferences.pauseMusicForMedia.collectAsStateWithLifecycle()
    val noteVolume by preferences.noteVolume.collectAsStateWithLifecycle()
    val autoplay by preferences.autoplayStickers.collectAsStateWithLifecycle()
    val gallery by storage.savePrivateMedia.collectAsStateWithLifecycle()
    val supportsSmooth by produceState(false, camera) { value = camera.supports60() }
    val hasFrontCamera by produceState(false, camera) { value = camera.hasFront() }
    return listOfNotNull(
        choiceSetting(
            "voice_microphone", SettingsCategory.Media, R.string.settings_voice_microphone,
            R.string.settings_search_voice_microphone, microphone ?: VoiceMicrophone.Automatic,
            VoiceMicrophone.entries, { stringResource(it.label) },
            preview = {
                Text(stringResource(R.string.settings_voice_microphone_reconnect), style = MaterialTheme.typography.bodySmall)
            },
            onChange = preferences::setVoiceMicrophone
        ),
        choiceSetting(
            "speed_step", SettingsCategory.Media, R.string.settings_speed_step, R.string.settings_search_speed,
            speed.step, SpeedStep.entries, { speedNumber(it.value) }, onChange = playback::setSpeedStep
        ),
        choiceSetting(
            "maximum_speed", SettingsCategory.Media, R.string.settings_maximum_speed, R.string.settings_search_speed,
            speed.maximum, PlaybackSpeedOptions.maximumChoices, { speedLabel(it) }, onChange = playback::setMaximumSpeed
        ),
        switchSetting(
            "note_volume", SettingsCategory.Media, R.string.settings_note_volume, R.string.settings_search_note_volume,
            noteVolume != false, stringResource(R.string.settings_note_volume_summary), preferences::setNoteVolume
        ),
        switchSetting(
            "pause_music_voice", SettingsCategory.Media, R.string.settings_pause_music_voice, R.string.settings_search_pause_music,
            pauseForVoice != false, stringResource(R.string.settings_pause_music_voice_summary), preferences::setPauseMusicForVoice
        ),
        switchSetting(
            "pause_music_media", SettingsCategory.Media, R.string.settings_pause_music_media, R.string.settings_search_pause_music,
            pauseForMedia != false, stringResource(R.string.settings_pause_music_media_summary), preferences::setPauseMusicForMedia
        ),
        switchSetting(
            "stickers", SettingsCategory.Media, R.string.stickers_autoplay, R.string.settings_search_stickers,
            autoplay != false, onChange = preferences::setAutoplayStickers
        ),
        if (supportsSmooth) {
            val rate by preferences.videoNoteFrameRate.collectAsStateWithLifecycle()
            choiceSetting(
                "video_frame_rate", SettingsCategory.Media, R.string.settings_video_note_frame_rate,
                R.string.settings_search_frame_rate, rate ?: VideoNoteFrameRate.Smooth, VideoNoteFrameRate.entries,
                { stringResource(R.string.settings_video_note_fps, it.fps) },
                onChange = preferences::setVideoNoteFrameRate
            )
        } else null,
        if (hasFrontCamera) {
            val zoom by preferences.videoNoteFrontZoom.collectAsStateWithLifecycle()
            choiceSetting(
                "video_front_zoom", SettingsCategory.Media, R.string.settings_video_note_front_zoom,
                R.string.settings_search_front_zoom, zoom ?: VideoNoteFrontZoom.Widest, VideoNoteFrontZoom.entries,
                { zoomLabel(it.ratio) },
                onChange = preferences::setVideoNoteFrontZoom
            )
        } else null,
        switchSetting(
            "gallery", SettingsCategory.Media, R.string.storage_save_private_gallery, R.string.settings_search_gallery,
            gallery != false, onChange = storage::setSavePrivateMedia
        )
    )
}

@Composable
internal fun notificationSettings(
    connection: BackgroundConnection, preferences: SettingsPreferences, profiles: ProfileRepository, demo: Boolean
): List<SettingsEntry> {
    val mentions by profiles.mentionAlerts.collectAsStateWithLifecycle()
    val inAppAlerts by preferences.inAppAlerts.collectAsStateWithLifecycle()
    val quietVoiceAlerts by preferences.quietVoiceAlerts.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val connected by connection.enabled.collectAsStateWithLifecycle()
    val inApp = switchSetting(
        "in_app_alerts", SettingsCategory.Notifications, R.string.settings_in_app_alerts, R.string.settings_search_in_app_alerts,
        inAppAlerts != false, stringResource(R.string.settings_in_app_alerts_summary), preferences::setInAppAlerts
    )
    if (demo) return listOf(inApp)
    return listOfNotNull(
        inApp,
        mentions?.let {
            switchSetting(
                "mentions", SettingsCategory.Notifications, R.string.settings_mentions, R.string.settings_search_mentions,
                it, stringResource(R.string.settings_mentions_hint), onChange = profiles::setMentionAlerts
            )
        },
        switchSetting(
            "quiet_voice_alerts", SettingsCategory.Notifications, R.string.notification_quiet_voice,
            R.string.settings_search_quiet_voice, quietVoiceAlerts != false, onChange = preferences::setQuietVoiceAlerts
        ),
        CallsFeature.lockScreenSetting(),
        switchSetting(
            "background_connection", SettingsCategory.Notifications, R.string.notification_background_connection,
            R.string.settings_search_connection, connected, onChange = connection::setEnabled
        ),
        if (connected) setting(
            "hide_connection", SettingsCategory.Notifications, R.string.notification_background_hide,
            R.string.settings_search_hide_connection, stringResource(R.string.notification_background_hide_hint)
        ) {
            ActionSettingRow(it) {
                context.startActivity(
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, BACKGROUND_CONNECTION_CHANNEL)
                )
            }
        } else null
    )
}

@Composable
internal fun storageSettings(
    preferences: AccountStoragePreferences,
    archive: MessageArchive,
    cache: ChannelMediaCache,
    demo: Boolean
): List<SettingsEntry> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keepDeleted by archive.enabled.collectAsStateWithLifecycle()
    val archiveSize by produceState<MessageArchive.StorageSize?>(null, archive) {
        archive.storageRevision.collectLatest { value = archive.sizeOnDisk() }
    }
    val retention by preferences.channelCache.collectAsStateWithLifecycle()
    val storage by produceState<Long?>(null, cache) {
        cache.revision.collectLatest { value = cache.storageUsed() }
    }
    var archiveDialog by rememberSaveable { mutableStateOf(false) }
    var clearing by remember(cache) { mutableStateOf(false) }
    var clearFailed by remember(cache) { mutableStateOf(false) }

    if (archiveDialog) ArchiveRetentionDialog(archive) { archiveDialog = false }

    val size = archiveSize
    return listOf(
        switchSetting(
            "keep_deleted", SettingsCategory.Storage, R.string.archive_keep_messages, R.string.settings_search_archive,
            keepDeleted
        ) { keep ->
            if (keep) archive.setEnabled(true) else archiveDialog = true
        },
        setting(
            "archive_size", SettingsCategory.Storage,
            if (size == null) R.string.settings_archive_size else R.string.archive_size,
            R.string.settings_search_archive_size,
            summary = size?.let { stringResource(R.string.archive_media_size, Formatter.formatFileSize(context, it.media)) }
                ?: stringResource(R.string.archive_loading),
            titleArgument = size?.let { Formatter.formatFileSize(context, it.total) }
        ),
        choiceSetting(
            "cache_retention", SettingsCategory.Storage, R.string.storage_channel_cache, R.string.settings_search_cache,
            retention ?: ChannelCache.TwoDays, ChannelCache.entries, { stringResource(it.label) },
            onChange = preferences::setChannelCache
        ),
        setting(
            "storage_used", SettingsCategory.Storage,
            when {
                demo && storage != null -> R.string.demo_storage_used
                demo -> R.string.demo_storage_unavailable
                storage != null -> R.string.storage_tdlib_used
                else -> R.string.storage_tdlib_unavailable
            },
            R.string.settings_search_cache_size,
            titleArgument = storage?.let { Formatter.formatFileSize(context, it) }
        ),
        setting(
            "clear_cache", SettingsCategory.Storage,
            if (clearing) R.string.storage_channel_clearing else R.string.storage_channel_clear,
            R.string.settings_search_clear_cache,
            if (clearFailed) stringResource(R.string.storage_channel_clear_failed) else null
        ) {
            ActionSettingRow(it, enabled = !clearing) {
                if (!clearing) {
                    clearing = true
                    clearFailed = false
                    scope.launch {
                        try {
                            cache.clearNow()
                        } catch (_: TdException) {
                            clearFailed = true
                        } catch (_: SQLiteException) {
                            clearFailed = true
                        } finally {
                            clearing = false
                        }
                    }
                }
            }
        }
    )
}

@Composable
private fun ArchiveRetentionDialog(archive: MessageArchive, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.storage_archive_dialog_title)) },
        text = { Text(stringResource(R.string.storage_archive_dialog_body)) },
        confirmButton = {
            TextButton(onClick = {
                archive.setEnabled(false, deleteMedia = true)
                onDismiss()
            }) {
                val tint = MaterialTheme.colorScheme.error
                Icon(painterResource(R.drawable.ic_archive_trash), null, tint = tint)
                Text(stringResource(R.string.storage_archive_delete), Modifier.padding(start = 6.dp), color = tint)
            }
        },
        dismissButton = {
            TextButton(onClick = {
                archive.setEnabled(false)
                onDismiss()
            }) { Text(stringResource(R.string.storage_archive_keep)) }
        }
    )
}

@Composable
internal fun databaseSetting(auth: AuthRepository, archive: MessageArchive): SettingsEntry {
    val td by auth.databaseEncryption.collectAsStateWithLifecycle()
    val local by archive.databaseEncryption.collectAsStateWithLifecycle()
    val status = when {
        td == DatabaseEncryption.Demo -> R.string.local_database_demo
        local == DatabaseEncryption.Unavailable -> R.string.local_database_archive_unavailable
        local == DatabaseEncryption.MigrationFailed -> R.string.local_database_archive_deferred
        td == DatabaseEncryption.MigrationFailed -> R.string.local_database_td_deferred
        local == DatabaseEncryption.Opening || td == DatabaseEncryption.Opening -> R.string.local_database_migrating
        td == DatabaseEncryption.RestartRequired -> R.string.local_database_restart
        else -> R.string.local_database_encrypted
    }
    return setting(
        "database", SettingsCategory.Privacy, status, R.string.settings_search_database
    )
}

@Composable
internal fun accessibilitySettings(preferences: SettingsPreferences): List<SettingsEntry> {
    val options by preferences.accessibility.collectAsStateWithLifecycle()
    val current = options ?: return emptyList()
    return listOf(
        choiceSetting(
            "font", SettingsCategory.Accessibility, R.string.accessibility_font, R.string.settings_search_font,
            current.font, ReadingFont.entries, { stringResource(it.label) },
            preview = {
                ReadingScale {
                    Text(stringResource(R.string.accessibility_font_preview), style = MaterialTheme.typography.bodyLarge)
                }
            }
        ) { preferences.updateAccessibility { copy(font = it) } },
        choiceSetting(
            "text_size", SettingsCategory.Accessibility, R.string.accessibility_text_size, R.string.settings_search_text_size,
            current.textScale, textScales, { stringResource(R.string.accessibility_percent, it) }
        ) { preferences.updateAccessibility { copy(textScale = it) } },
        switchSetting(
            "spacing", SettingsCategory.Accessibility, R.string.accessibility_spacing, R.string.settings_search_spacing,
            current.spacing
        ) { preferences.updateAccessibility { copy(spacing = it) } },
        switchSetting(
            "motion", SettingsCategory.Accessibility, R.string.accessibility_reduce_motion, R.string.settings_search_motion,
            current.reduceMotion,
            if (LocalSystemReduceMotion.current) stringResource(R.string.accessibility_system_motion) else null
        ) { preferences.updateAccessibility { copy(reduceMotion = it) } },
        choiceSetting(
            "palette", SettingsCategory.Accessibility, R.string.accessibility_palette, R.string.settings_search_palette,
            current.palette, ColourPalette.entries, { stringResource(it.label) }
        ) { preferences.updateAccessibility { copy(palette = it) } },
        switchSetting(
            "haptics", SettingsCategory.Accessibility, R.string.accessibility_haptics, R.string.settings_search_haptics,
            current.haptics
        ) { preferences.updateAccessibility { copy(haptics = it) } }
    )
}

private inline fun SettingsPreferences.updateAccessibility(change: AccessibilityOptions.() -> AccessibilityOptions) {
    accessibility.value?.let { setAccessibility(it.change()) }
}
