package dev.tgclient.messages

import dev.tgclient.ui.grouped
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.files.FileRepository

@Composable
internal fun MessageThreadFooter(footer: ThreadFooter, files: FileRepository, onClick: () -> Unit) {
    val label = when (footer.label) {
        ThreadFooterLabel.LeaveComment -> stringResource(R.string.comments_leave)
        ThreadFooterLabel.Comments -> pluralStringResource(R.plurals.comments_count, footer.count, footer.count.grouped())
        ThreadFooterLabel.Replies -> pluralStringResource(R.plurals.comments_replies_count, footer.count, footer.count.grouped())
    }
    val unread = if (footer.unread) stringResource(R.string.comments_unread) else null
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
            .semantics { if (unread != null) stateDescription = unread }
            .heightIn(min = 40.dp).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (footer.avatars.isNotEmpty()) {
            Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy((-4).dp)) {
                footer.avatars.forEach { Avatar(it, files, 22.dp, downloadPhoto = false) }
            }
        }
        Text(label, color = accent, style = MaterialTheme.typography.labelLarge)
        if (footer.unread) Box(Modifier.size(6.dp).background(accent, CircleShape))
    }
}
