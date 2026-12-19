package dev.tgclient.chats

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.accounts.AccountRegistry
import dev.tgclient.files.FileRepository
import dev.tgclient.settings.AccountAvatar
import dev.tgclient.td.TdEnvironment
import dev.tgclient.settings.LocalReduceMotion
import kotlinx.coroutines.flow.StateFlow

private data class FolderTitle(val name: String, val icon: Int?)

@Composable
internal fun ChatListHeader(
    folder: ChatFolderTab?,
    selected: ChatListId,
    connectionStatus: Int?,
    accountRegistry: StateFlow<AccountRegistry?>,
    accountId: Int,
    files: FileRepository,
    hideDemoBadge: StateFlow<Boolean?>,
    accountsEnabled: Boolean,
    onAccounts: () -> Unit
) {
    val registry = accountRegistry.collectAsStateWithLifecycle()
    val account by remember(registry, accountId) {
        derivedStateOf(structuralEqualityPolicy()) { registry.value?.headerAccount(accountId) }
    }
    val demo by remember(registry, accountId) {
        derivedStateOf { registry.value?.entry(accountId)?.slot?.environment == TdEnvironment.Demo }
    }
    val badgeHidden by hideDemoBadge.collectAsStateWithLifecycle()
    val switcherLabel = stringResource(R.string.accounts_title)
    val openAccounts by rememberUpdatedState(onAccounts)
    val titleGesture = if (accountsEnabled) {
        Modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { openAccounts() }) }
            .semantics {
                onLongClick(switcherLabel) {
                    openAccounts()
                    true
                }
            }
    } else Modifier
    val id = folder?.id ?: selected
    val title = FolderTitle(chatFolderLabel(id, folder?.label.orEmpty()), folder?.icon ?: id.builtInFolderIcon())
    Column(titleGesture) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (demo && badgeHidden == false) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        stringResource(R.string.demo_label),
                        Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Box(Modifier.weight(1f, fill = false)) {
                AccountFolderHeading(account, title, accountsEnabled, switcherLabel, files, onAccounts)
            }
        }
        connectionStatus?.let { status ->
            Text(
                stringResource(status),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AccountFolderHeading(
    active: dev.tgclient.accounts.AccountEntry?,
    title: FolderTitle,
    accountsEnabled: Boolean,
    switcherLabel: String,
    files: FileRepository,
    onAccounts: () -> Unit
) {
    if (active == null) {
        FolderHeading(title)
    } else {
        val name = active.firstName.ifBlank { active.title }
            .ifBlank { stringResource(R.string.accounts_numbered, active.slot.id + 1) }
        val avatarDiameter = 24.dp
        val accountSpacing = 4.dp
        val nameStyle = MaterialTheme.typography.titleMedium
        val minimumAccountWidth = avatarDiameter + accountSpacing + with(LocalDensity.current) { nameStyle.fontSize.toDp() }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f, fill = false)
                    .clickable(enabled = accountsEnabled, onClickLabel = switcherLabel, role = Role.Button, onClick = onAccounts),
                horizontalArrangement = Arrangement.spacedBy(accountSpacing),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.clearAndSetSemantics {}) {
                    ProvideTextStyle(MaterialTheme.typography.labelMedium) {
                        AccountAvatar(files, active.avatarId, name, avatarDiameter, lowPriority = true)
                    }
                }
                Text(name, style = nameStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            VerticalDivider(
                Modifier.padding(horizontal = 6.dp).height(16.dp),
                color = LocalContentColor.current.copy(alpha = 0.4f)
            )
            // Row gives the unweighted heading first pick of the available width.
            FolderHeading(title, Modifier.layout { measurable, constraints ->
                val heading = measurable.measure(constraints.offset(horizontal = -minimumAccountWidth.roundToPx()))
                layout(heading.width, heading.height) { heading.placeRelative(0, 0) }
            })
        }
    }
}

@Composable
private fun FolderHeading(title: FolderTitle, modifier: Modifier = Modifier) {
    if (LocalReduceMotion.current) {
        FolderHeadingContent(title, modifier)
    } else {
        Crossfade(title, modifier, animationSpec = tween(150), label = "folder title") { target ->
            FolderHeadingContent(target)
        }
    }
}

@Composable
private fun FolderHeadingContent(title: FolderTitle, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        title.icon?.let { icon ->
            val lineHeight = LocalTextStyle.current.lineHeight
            Icon(painterResource(icon), null, Modifier.size(with(LocalDensity.current) { lineHeight.toDp() }))
        }
        Text(title.name, Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
