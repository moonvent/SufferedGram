package dev.tgclient.sharing

import dev.tgclient.ui.grouped
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.AccountGraph
import dev.tgclient.R
import dev.tgclient.accounts.AccountStatus
import dev.tgclient.profile.ProfileTopBar
import dev.tgclient.profile.SearchableProfileChatPicker
import dev.tgclient.settings.AccountAvatar
import dev.tgclient.settings.AccountSwitcherSheet
import dev.tgclient.td.TdEnvironment

@Composable
internal fun IncomingSharePicker(
    graph: AccountGraph,
    request: ShareRequest,
    model: ShareViewModel,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(request.id) {
        focus.clearFocus()
        keyboard?.hide()
    }
    val draft = request.draft
    val shortcut = request.shortcut
    val slot = graph.slot.id
    var switcher by remember { mutableStateOf(false) }
    val accountAction: @Composable RowScope.() -> Unit = {
        val registry by graph.accounts.registry.collectAsStateWithLifecycle()
        val account = registry?.entry(slot)
        if (account != null && registry?.entries.orEmpty().count {
                it.status == AccountStatus.Ready || it.status == AccountStatus.Legacy
            } > 1
        ) {
            val name = account.title.ifBlank { stringResource(R.string.accounts_numbered, slot + 1) }
            Row(
                Modifier.widthIn(max = 146.dp).clickable(role = Role.Button) { switcher = true }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AccountAvatar(graph.files, account.avatarId, name, 28.dp)
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    if (switcher) AccountSwitcherSheet(graph.accounts, readyOnly = true) { switcher = false }

    LaunchedEffect(request.id, shortcut, draft, slot) {
        if (shortcut != null && draft != null && !draft.isEmpty) {
            val direct = parseShareShortcutId(shortcut)?.takeIf { it.first == slot }
            val chat = direct?.let { graph.profiles.incomingShareTarget(it.second, draft.requirements) }
            if (chat == null) model.shortcutUnavailable(request.id) else model.open(request.id, slot, chat.id, chat.title)
        }
    }

    val title = stringResource(R.string.incoming_share_title)
    val newestAtBottom by graph.settings.newestAtBottom.collectAsStateWithLifecycle()
    val pickerModifier = Modifier.fillMaxSize().pointerInput(Unit) {
        awaitEachGesture { awaitPointerEvent() }
    }
    if (draft != null && !draft.isEmpty && shortcut == null) {
        SearchableProfileChatPicker(
            title = title, repository = graph.profiles, files = graph.files, sending = false, onBack = onBack,
            onTarget = { row ->
                if (graph.accounts.active.value?.slot?.id == slot) model.open(request.id, slot, row.id, row.title)
            },
            header = {
                if (graph.slot.environment == TdEnvironment.Demo) SharePickerNotice(stringResource(R.string.incoming_share_demo))
                if (request.shortcutUnavailable) SharePickerNotice(stringResource(R.string.incoming_share_shortcut_unavailable))
                if (draft.failed > 0) SharePickerNotice(pluralStringResource(R.plurals.incoming_share_files_failed, draft.failed, draft.failed.grouped()))
            },
            incoming = draft.requirements, fromBottom = newestAtBottom != false, topBarActions = accountAction, modifier = pickerModifier
        )
    } else {
        Scaffold(
            modifier = pickerModifier,
            topBar = { ProfileTopBar(title, onBack, accountAction) }
        ) { insets ->
            Column(Modifier.fillMaxSize().padding(insets).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (draft == null || !draft.isEmpty) CircularProgressIndicator()
                Text(
                    when {
                        draft == null -> stringResource(R.string.incoming_share_copying)
                        !draft.isEmpty -> stringResource(R.string.incoming_share_opening)
                        draft.failed > 0 -> pluralStringResource(R.plurals.incoming_share_files_failed, draft.failed, draft.failed.grouped())
                        else -> stringResource(R.string.incoming_share_empty)
                    }
                )
            }
        }
    }
}

@Composable
private fun SharePickerNotice(message: String) {
    Text(
        message, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodyMedium
    )
}

@Composable
internal fun IncomingShareNotice(requestId: String, message: Int) {
    val context = LocalContext.current
    LaunchedEffect(requestId, message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
