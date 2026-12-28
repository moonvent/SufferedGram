package dev.tgclient.settings

import dev.tgclient.ui.grouped
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.tgclient.R
import dev.tgclient.accounts.ACCOUNT_LIMIT
import dev.tgclient.accounts.AccountManager
import dev.tgclient.accounts.AccountStatus
import dev.tgclient.files.FileRepository
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountSwitcherSheet(
    accounts: AccountManager,
    readyOnly: Boolean = false,
    onProfile: ((qr: Boolean) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            AccountSwitcher(accounts, readyOnly, onProfile, onDismiss)
        }
    }
}

@Composable
internal fun AccountSwitcher(
    accounts: AccountManager,
    readyOnly: Boolean = false,
    /** Shows the profile of the active account, or its QR code. */
    onProfile: ((qr: Boolean) -> Unit)? = null,
    onAction: () -> Unit = {}
) {
    val registry by accounts.registry.collectAsStateWithLifecycle()
    val unread by accounts.unread.collectAsStateWithLifecycle()
    val state = registry ?: return
    Text(
        stringResource(R.string.accounts_title),
        Modifier.padding(start = 16.dp, top = 12.dp),
        style = MaterialTheme.typography.titleSmall
    )
    for (entry in state.entries) {
        if (entry.status.cleaningUp || readyOnly && entry.status != AccountStatus.Ready &&
            entry.status != AccountStatus.Legacy
        ) continue
        val id = entry.slot.id
        val active = state.activeId == id
        val title = entry.title.ifBlank {
            entry.phone.takeIf { it.isNotBlank() }?.let { stringResource(R.string.accounts_phone, it.trimStart('+')) }
                ?: stringResource(R.string.accounts_numbered, id + 1)
        }
        val count = unread[id] ?: 0
        key(id) {
            ListItem(
                modifier = Modifier.clickable(
                    enabled = !active || onProfile != null,
                    onClickLabel = if (active) stringResource(R.string.profile_open) else null
                ) {
                    if (active) onProfile?.invoke(false) else accounts.switch(id)
                    onAction()
                }.semantics { selected = active },
                leadingContent = { AccountAvatar(accounts.graph(id)?.files, entry.avatarId, title) },
                headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = if (entry.phone.isNotBlank()) {
                    { Text(stringResource(R.string.accounts_phone, entry.phone.trimStart('+'))) }
                } else if (entry.status == AccountStatus.Login) {
                    { Text(stringResource(R.string.auth_sign_in)) }
                } else null,
                trailingContent = when {
                    active -> { {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.accounts_active))
                            if (onProfile != null) IconButton(onClick = { onProfile(true); onAction() }) {
                                Icon(painterResource(R.drawable.ic_qr), stringResource(R.string.profile_qr))
                            }
                        }
                    } }
                    count > 0 -> { {
                        val label = pluralStringResource(R.plurals.accounts_unread, count, count)
                        Badge(Modifier.semantics { contentDescription = label }) { Text(count.grouped()) }
                    } }
                    else -> null
                }
            )
        }
    }
    if (readyOnly) return
    val canAdd = state.entries.size < ACCOUNT_LIMIT
    ListItem(
        headlineContent = { Text(stringResource(R.string.accounts_add)) },
        supportingContent = if (canAdd) null else { { Text(stringResource(R.string.accounts_limit, ACCOUNT_LIMIT)) } },
        modifier = Modifier.clickable(enabled = canAdd) {
            accounts.add()
            onAction()
        }
    )
}

@Composable
internal fun AccountAvatar(files: FileRepository?, id: Int, title: String, diameter: Dp = 40.dp, lowPriority: Boolean = false) {
    val modifier = Modifier.size(diameter).clip(CircleShape)
    val path = if (files != null && id != 0) {
        val flow = remember(files, id) { files.localPath(id) }
        val localPath by flow.collectAsStateWithLifecycle()
        LaunchedEffect(files, id, lowPriority) {
            if (lowPriority) files.loadChatListAvatar(id) else files.loadVisible(id)
        }
        localPath
    } else null
    if (path != null) {
        AsyncImage(model = File(path), contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
            Text(title.take(1), color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}
