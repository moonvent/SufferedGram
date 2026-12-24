package dev.tgclient.messages

import dev.tgclient.ui.grouped
import androidx.compose.foundation.layout.widthIn
import dev.tgclient.settings.LocalReduceMotion
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdException
import java.io.File
import kotlinx.collections.immutable.ImmutableList

@Composable
internal fun MessageReactionChips(
    reactions: ImmutableList<ReactionChip>,
    session: MessageSession,
    files: FileRepository,
    onWho: (ReactionChip) -> Unit
) {
    if (reactions.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (chip in reactions) key(chip.messageId, chip.type) {
            val scheme = MaterialTheme.colorScheme
            val showPeople = stringResource(R.string.message_reaction_show_people)
            val interactive = if (chip.type == Reaction.Paid) Modifier else Modifier
                .combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = showPeople,
                    onLongClick = { onWho(chip) },
                    onClick = { session.reactions.react(chip.messageId, chip.type) }
                ).semantics { selected = chip.chosen }
            val reduceMotion = LocalReduceMotion.current
            val scale = if (reduceMotion) null else remember(chip.pulseAt) {
                if (chip.pulseAt != 0L && SystemClock.elapsedRealtime() - chip.pulseAt < 200L) Animatable(1f)
                else null
            }
            val pulse = if (scale == null) Modifier else {
                LaunchedEffect(scale) {
                    scale.animateTo(1.18f, tween(130))
                    scale.animateTo(1f, tween(230))
                }
                Modifier.graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                }
            }
            Row(
                pulse.clip(CircleShape)
                    .background(if (chip.chosen) scheme.secondaryContainer else scheme.surfaceContainerHighest)
                    .then(interactive).heightIn(min = 48.dp).widthIn(min = 48.dp).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ReactionSymbol(chip.type, session, files)
                if (chip.chosen) Icon(painterResource(R.drawable.ic_tick), null, Modifier.size(12.dp))
                Text(
                    chip.count.grouped(),
                    color = if (chip.chosen) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
internal fun ReactionSymbol(
    type: Reaction, session: MessageSession, files: FileRepository, large: Boolean = false,
    fallbackEmoji: String? = null
) {
    val style = MaterialTheme.typography.bodyLarge.let { if (large) it.copy(fontSize = 32.sp, lineHeight = 38.sp) else it }
    when (type) {
        is Reaction.Emoji -> Text(type.value, style = style)
        is Reaction.Custom -> {
            val fileId by produceState<Int?>(null, session, type.id) { value = session.reactions.emojiThumbnail(type.id) }
            val id = fileId
            val path = if (id == null) null else {
                val flow = remember(id, files) { files.localPath(id) }
                val local by flow.collectAsStateWithLifecycle()
                if (local == null) LaunchedEffect(files, id) { files.loadVisible(id) }
                local
            }
            val description = fallbackEmoji ?: stringResource(R.string.message_reaction_custom)
            var decoded by remember(path) { mutableStateOf(false) }
            Box(
                Modifier.size(if (large) 32.dp else 20.dp).semantics { contentDescription = description },
                contentAlignment = Alignment.Center
            ) {
                if (!decoded) Text(fallbackEmoji ?: stringResource(R.string.message_reaction_placeholder), style = style)
                if (path != null && id != null) {
                    val model = remember(path) { File(path) }
                    AsyncImage(
                        model, null, Modifier.matchParentSize(),
                        onSuccess = { decoded = true },
                        onError = { files.invalidateMissing(id, path) }
                    )
                }
            }
        }
        Reaction.Paid -> {
            val description = stringResource(R.string.message_reaction_paid)
            Text(
                stringResource(R.string.message_reaction_star),
                Modifier.semantics { this.contentDescription = description },
                style = style
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MessageReactorsSheet(
    chip: ReactionChip,
    session: MessageSession,
    files: FileRepository,
    onDismiss: () -> Unit
) {
    var rows by remember(chip) { mutableStateOf(emptyList<Reactor>()) }
    var cursor by remember(chip) { mutableStateOf<String?>(if (chip.canListSenders) "" else null) }
    var failed by remember(chip) { mutableStateOf(false) }
    var denied by remember(chip) { mutableStateOf(!chip.canListSenders) }
    var retry by remember(chip) { mutableIntStateOf(0) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(R.string.message_reaction_who), style = MaterialTheme.typography.titleLarge)
                ReactionSymbol(chip.type, session, files)
                if (chip.chosen) Icon(painterResource(R.drawable.ic_tick), null, Modifier.size(12.dp))
            }
            if (denied) {
                Text(stringResource(R.string.message_reaction_people_unavailable), Modifier.padding(vertical = 16.dp))
            } else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(rows, key = { (key) -> "${key.user}:${key.id}" }) { (_, person) ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Avatar(person.avatar, files, 36.dp)
                        Text(person.name)
                    }
                }
                val token = cursor
                if (token != null) {
                    item {
                        LaunchedEffect(token, retry) {
                            failed = false
                            try {
                                val page = session.reactions.reactors(chip, token)
                                rows = (rows + page.reactors).distinctBy(Reactor::key)
                                cursor = page.next.ifEmpty { null }
                            } catch (error: TdException) {
                                if (error.code == 400 || error.code == 403 || error.code == 404) denied = true
                                else failed = true
                            }
                        }
                        if (failed) {
                            MessageActionRetry(R.string.message_reaction_people_error) { retry++ }
                        } else CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp))
                    }
                } else if (rows.isEmpty()) {
                    item { Text(stringResource(R.string.message_reaction_people_empty), Modifier.padding(vertical = 16.dp)) }
                }
            }
        }
    }
}

@Composable
internal fun MessageActionRetry(message: Int, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(message), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}
