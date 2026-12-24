package dev.tgclient.messages

import dev.tgclient.ui.grouped
import dev.tgclient.ui.LocalSemanticColours
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.tgclient.R

@Composable
internal fun JumpToUnreadReaction(count: Int, onClick: () -> Unit, onMarkRead: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val semantic = LocalSemanticColours.current
    JumpToUnread(
        count, pluralStringResource(R.plurals.unread_reactions_jump, count, count),
        stringResource(R.string.unread_reactions_mark_read), colors.errorContainer, semantic.reaction, semantic.onReaction,
        onClick, onMarkRead
    ) { Icon(painterResource(R.drawable.ic_unread_reaction), it, tint = colors.onErrorContainer) }
}

@Composable
internal fun JumpToUnreadMention(count: Int, onClick: () -> Unit, onMarkRead: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    JumpToUnread(
        count, pluralStringResource(R.plurals.unread_mentions_jump, count, count),
        stringResource(R.string.unread_mentions_mark_read), colors.primaryContainer, colors.primary, colors.onPrimary,
        onClick, onMarkRead
    ) { description ->
        Text(
            stringResource(R.string.mention_badge), Modifier.clearAndSetSemantics { contentDescription = description },
            color = colors.onPrimaryContainer, style = MaterialTheme.typography.titleLarge
        )
    }
}

@Composable
private fun JumpToUnread(
    count: Int, description: String, markReadLabel: String, container: Color, badge: Color, onBadge: Color,
    onClick: () -> Unit, onMarkRead: () -> Unit, symbol: @Composable (String) -> Unit
) {
    Box(contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier.padding(top = 8.dp).size(48.dp).clip(CircleShape)
                .background(container)
                .combinedClickable(
                    role = Role.Button,
                    onClick = onClick,
                    onLongClick = onMarkRead,
                    onLongClickLabel = markReadLabel
                ),
            contentAlignment = Alignment.Center
        ) {
            symbol(description)
        }
        Text(
            stringResource(R.string.message_count, count.grouped()),
            modifier = Modifier.clearAndSetSemantics {}
                .background(badge, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
            color = onBadge, style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
internal fun JumpToLatest(unread: UnreadBadge?, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val description = unread?.jumpDescription ?: stringResource(R.string.message_jump_latest)
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        FilledIconButton(onClick = onClick, modifier = Modifier.padding(top = 8.dp)) {
            Icon(painterResource(R.drawable.ic_down), description)
        }
        if (unread != null) {
            Text(
                unread.count,
                modifier = Modifier.clearAndSetSemantics {}
                    .background(colors.tertiaryContainer, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
                color = colors.onTertiaryContainer, style = MaterialTheme.typography.labelSmall
            )
        }
    }
}
