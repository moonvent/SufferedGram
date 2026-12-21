package dev.tgclient.settings

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.accounts.AccountManager
import dev.tgclient.archive.MessageArchive
import dev.tgclient.auth.AuthRepository
import dev.tgclient.files.ChannelMediaCache
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.VideoNoteCamera
import dev.tgclient.notifications.BackgroundConnection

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
    onFontLicenses: () -> Unit,
    onWhatsNew: () -> Unit,
    onContactDeveloper: (suspend (String) -> Boolean)?,
    onDemoLogout: (() -> Unit)? = null,
    onBack: () -> Unit
) {
    var accountsOpen by rememberSaveable { mutableStateOf(false) }
    if (accountsOpen) AccountSwitcherSheet(accounts) { accountsOpen = false }

    val entries = buildList {
        add(setting(
            "accounts", SettingsCategory.Account, R.string.accounts_title, R.string.settings_search_accounts,
            stringResource(R.string.settings_switch_accounts_hint)
        ) { ActionSettingRow(it) { accountsOpen = true } })
        if (onDemoLogout != null) {
            add(setting("logout", SettingsCategory.Account, R.string.demo_log_out, R.string.settings_search_log_out) {
                ActionSettingRow(it, onClick = onDemoLogout)
            })
            val hideDemoBadge by storagePreferences.hideDemoBadge.collectAsStateWithLifecycle()
            add(switchSetting(
                "demo_badge", SettingsCategory.Account, R.string.demo_hide_badge, R.string.settings_search_demo_badge,
                hideDemoBadge == true, onChange = storagePreferences::setHideDemoBadge
            ))
        }
        add(setting(
            "delete_account", SettingsCategory.Account, R.string.account_delete_title, R.string.settings_search_delete_account
        ) { ActionSettingRow(it, destructive = true, onClick = onDeleteAccount) })
        addAll(chatSettings(preferences))
        addAll(mediaSettings(preferences, storagePreferences, playback, videoNoteCamera))
        if (onDemoLogout == null) addAll(notificationSettings(connection))
        addAll(storageSettings(storagePreferences, archive, channelMediaCache, demo = onDemoLogout != null))
        add(databaseSetting(auth, archive))
        add(setting("disclaimer", SettingsCategory.Privacy, R.string.disclaimer_title, R.string.settings_search_disclaimer) {
            ActionSettingRow(it, onClick = onDisclaimer)
        })
        addAll(accessibilitySettings(preferences))
        if (onContactDeveloper != null) {
            val username = stringResource(R.string.developer_bot_username)
            var opening by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            val context = LocalContext.current
            add(setting(
                "contact_developer", SettingsCategory.About, R.string.contact_developer,
                R.string.settings_search_developer,
                if (opening) stringResource(R.string.developer_bot_opening)
                else stringResource(R.string.developer_bot_summary, username)
            ) { labels ->
                ActionSettingRow(labels, enabled = !opening) {
                    if (!opening) {
                        opening = true
                        scope.launch {
                            try {
                                if (!onContactDeveloper(username)) {
                                    Toast.makeText(context, R.string.developer_bot_error, Toast.LENGTH_SHORT).show()
                                }
                            } finally {
                                opening = false
                            }
                        }
                    }
                }
            })
        }
        add(setting("whats_new", SettingsCategory.About, R.string.whats_new_title, R.string.settings_search_whats_new) {
            ActionSettingRow(it, onClick = onWhatsNew)
        })
        add(setting("licenses", SettingsCategory.About, R.string.accessibility_licenses, R.string.settings_search_licenses) {
            ActionSettingRow(it, onClick = onFontLicenses)
        })
    }

    SettingsPage(entries, onBack)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsPage(entries: List<SettingsEntry>, onBack: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val allSettingsScroll = rememberLazyListState()
    val searchScroll = rememberLazyListState()
    val back = {
        if (query.isNotEmpty()) {
            query = ""
            focus.clearFocus()
        } else {
            onBack()
        }
    }
    BackHandler(enabled = query.isNotEmpty(), onBack = back)

    val terms = remember(query) { settingsSearchTerms(query) }
    val sections = remember(entries, terms) {
        entries.mapNotNull { entry -> entry.text.match(terms)?.let { entry to it } }
            .groupBy { (entry, _) -> entry.category }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.settings_title), Modifier.semantics { heading() }) },
            navigationIcon = {
                IconButton(onClick = back) {
                    Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                }
            }
        )
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).imePadding()) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    searchScroll.requestScrollToItem(0)
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                label = { Text(stringResource(R.string.settings_search_label)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.settings_search_clear))
                        }
                    }
                } else null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() })
            )

            LazyColumn(
                state = if (terms.isEmpty()) allSettingsScroll else searchScroll,
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.fillMaxWidth().weight(1f)
            ) {
                if (sections.isEmpty()) {
                    item(key = "empty", contentType = "status") {
                        Text(
                            stringResource(R.string.settings_search_empty),
                            Modifier.padding(horizontal = 16.dp, vertical = 24.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
                for (category in SettingsCategory.entries) {
                    val rows = sections[category] ?: continue
                    item(key = category.name, contentType = "heading") {
                        Text(
                            stringResource(category.title).uppercase(),
                            Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)
                                .semantics { heading() },
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    itemsIndexed(rows, key = { _, (entry, _) -> entry.id }, contentType = { _, _ -> "setting" }) {
                            index, (entry, match) ->
                        Column {
                            if (index > 0) {
                                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            val colors = MaterialTheme.colorScheme
                            val labels = remember(entry.text, match, colors.primaryContainer, colors.onPrimaryContainer) {
                                val highlight = SpanStyle(
                                    background = colors.primaryContainer,
                                    color = colors.onPrimaryContainer
                                )
                                SettingsLabels(
                                    highlighted(entry.text.title, match.title, highlight),
                                    entry.text.summary?.let { highlighted(it, match.summary, highlight) }
                                )
                            }
                            entry.content(labels)
                        }
                    }
                }
            }
        }
    }
}

private fun highlighted(text: String, ranges: List<IntRange>, style: SpanStyle): AnnotatedString =
    if (ranges.isEmpty()) AnnotatedString(text) else buildAnnotatedString {
        append(text)
        for (range in ranges) addStyle(style, range.first, range.last + 1)
    }
