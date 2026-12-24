package dev.tgclient.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.chats.chatInitials
import dev.tgclient.files.FileRepository
import dev.tgclient.sharing.ShareRequirements
import dev.tgclient.td.TdException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

@Composable
internal fun CommonGroups(
    repository: ProfileRepository,
    userId: Long,
    files: FileRepository,
    onBack: () -> Unit,
    onOpenChat: (Long) -> Unit
) {
    var rows by remember(userId) { mutableStateOf(emptyList<ProfileChatRow>()) }
    var cursor by remember(userId) { mutableLongStateOf(0L) }
    var more by remember(userId) { mutableStateOf(true) }
    var failed by remember(userId) { mutableStateOf(false) }
    var retry by remember(userId) { mutableIntStateOf(0) }
    Scaffold(topBar = { ProfileTopBar(stringResource(R.string.profile_groups), onBack) }) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets)) {
            items(rows, key = { it.id }) { row ->
                ProfileChatItem(row, files, onClick = { onOpenChat(row.id) })
            }
            if (more) {
                item {
                    LaunchedEffect(cursor, retry) {
                        failed = false
                        try {
                            val ids = repository.commonGroups(userId, cursor)
                            val next = ids.lastOrNull()
                            if (next == null || next == cursor) {
                                more = false
                            } else {
                                rows = (rows + repository.chatRows(ids)).distinctBy { it.id }
                                cursor = next
                            }
                        } catch (_: TdException) {
                            failed = true
                        }
                    }
                    if (failed) PickerError(R.string.profile_load_error) { retry++ }
                    else CircularProgressIndicator(Modifier.padding(16.dp))
                }
            } else if (rows.isEmpty()) {
                item { Text(stringResource(R.string.profile_no_groups), Modifier.padding(16.dp)) }
            }
        }
    }
}

@Composable
internal fun ShareContactPicker(
    repository: ProfileRepository,
    user: TdApi.User,
    files: FileRepository,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sendError by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    SearchableProfileChatPicker(
        title = stringResource(R.string.profile_share_contact),
        repository = repository,
        files = files,
        sending = sending,
        onBack = onBack,
        header = {
            if (sendError) Text(
                stringResource(R.string.profile_share_error), Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.error
            )
        },
        onTarget = { row ->
            if (!sending) {
                sending = true
                sendError = false
                scope.launch {
                    try {
                        repository.shareContact(user, row.id)
                        showShareResult(context)
                        onBack()
                    } catch (_: TdException) {
                        sendError = true
                    } finally {
                        sending = false
                    }
                }
            }
        }
    )
}

@Composable
internal fun SearchableProfileChatPicker(
    title: String,
    repository: ProfileRepository,
    files: FileRepository,
    sending: Boolean,
    onBack: () -> Unit,
    onTarget: (ProfileChatRow) -> Unit,
    header: @Composable () -> Unit,
    selected: Set<Long>? = null,
    incoming: ShareRequirements? = null,
    topBarActions: @Composable RowScope.() -> Unit = {},
    load: (suspend (String) -> List<ProfileChatRow>)? = null,
    modifier: Modifier = Modifier
) {
    var query by rememberSaveable { mutableStateOf("") }
    var rows by remember { mutableStateOf(emptyList<ProfileChatRow>()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val savedTitle = stringResource(R.string.saved_messages)
    LaunchedEffect(repository, query, retry, savedTitle, incoming) {
        loading = true
        loadError = false
        if (query.isNotBlank()) delay(180)
        try {
            rows = if (load != null) load(query.trim())
                else if (incoming == null) repository.shareTargets(query.trim(), savedTitle)
                else repository.incomingShareTargets(query.trim(), savedTitle, incoming)
        } catch (_: TdException) {
            loadError = true
        } finally {
            loading = false
        }
    }

    Scaffold(modifier = modifier, topBar = { ProfileTopBar(title, onBack, topBarActions) }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; loading = true },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                enabled = !sending,
                label = { Text(stringResource(R.string.profile_search_chats)) }, singleLine = true
            )
            header()
            when {
                loading -> CircularProgressIndicator(Modifier.padding(16.dp))
                loadError -> PickerError(R.string.profile_load_error) { retry++ }
                rows.isEmpty() -> Text(stringResource(R.string.profile_no_chats), Modifier.padding(16.dp))
                else -> LazyColumn {
                    items(rows, key = { it.id }) { row ->
                        ProfileChatItem(row, files, enabled = !sending, selected = selected?.contains(row.id)) {
                            onTarget(row)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProfileChatItem(
    row: ProfileChatRow,
    files: FileRepository,
    enabled: Boolean = true,
    selected: Boolean? = null,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val title = if (row.saved) stringResource(R.string.saved_messages)
        else row.title.ifBlank { stringResource(R.string.untitled_chat) }
    val avatar = remember(row, title) {
        ChatAvatar(row.photoId, chatInitials(context, title), Math.floorMod(row.id.hashCode(), 8), row.saved)
    }
    val action = if (selected == null) Modifier.clickable(enabled = enabled, onClick = onClick)
    else Modifier.toggleable(selected, enabled = enabled, role = Role.Checkbox) { onClick() }
    Row(
        Modifier.fillMaxWidth().then(action).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(avatar, files, 40.dp)
        Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (selected != null) Checkbox(checked = selected, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun PickerError(message: Int, retry: () -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(message), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = retry) { Text(stringResource(R.string.retry)) }
    }
}
