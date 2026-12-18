package dev.tgclient.messages

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import dev.tgclient.ui.AccessibleDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.profile.ProfileTopBar
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun PinnedMessageBar(session: MessageSession, onAll: () -> Unit) {
    val current = remember(session) { session.pins.map { it.current }.distinctUntilChanged() }
    val pinned by current.collectAsStateWithLifecycle(session.pins.value.current)
    val message = pinned ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .clickable { session.openPin(message.id) }.padding(start = 16.dp, top = 7.dp, bottom = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(R.drawable.ic_pin), null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text(
                        stringResource(R.string.message_pinned_title), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(message.preview, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
            IconButton(onClick = onAll) {
                Icon(painterResource(R.drawable.ic_message_pinned_list), stringResource(R.string.message_pinned_all))
            }
        }
    }
    AccessibleDivider()
}

@Composable
internal fun PinnedMessageList(session: MessageSession, onBack: () -> Unit) {
    val pins by session.pins.collectAsStateWithLifecycle()
    Scaffold(topBar = { ProfileTopBar(stringResource(R.string.message_pinned_all), onBack) }) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), reverseLayout = true) {
            items(pins.messages, key = PinnedMessage::id) { message ->
                Row(
                    Modifier.fillMaxWidth().clickable { session.jump(message.id); onBack() }.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(painterResource(R.drawable.ic_pin), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(message.preview, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                AccessibleDivider()
            }
            when {
                pins.failed -> item {
                    Row(Modifier.padding(horizontal = 16.dp)) {
                        MessageActionRetry(R.string.message_pinned_load_error) { session.loadPins(retry = true) }
                    }
                }
                pins.loading || pins.hasMore -> item {
                    LaunchedEffect(pins.loading, pins.messages.size) {
                        if (!pins.loading) session.loadPins()
                    }
                    CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp))
                }
                pins.messages.isEmpty() -> item {
                    Text(stringResource(R.string.message_pinned_empty), Modifier.padding(16.dp))
                }
            }
        }
    }
}
