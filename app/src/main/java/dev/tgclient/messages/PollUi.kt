package dev.tgclient.messages

import dev.tgclient.ui.grouped
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.ui.LocalSemanticColours
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.files.FileRepository
import dev.tgclient.td.TdException
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class PollVotesTarget(val messageId: Long, val optionKey: String?)

@Composable
internal fun PollBubble(
    row: MessageRow,
    poll: PollState,
    session: MessageSession,
    files: FileRepository,
    width: Dp,
    foreground: Color,
    onMenu: (() -> Unit)?,
    onVotes: (PollVotesTarget) -> Unit,
    onAdd: (Long) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val enabled = row.actionable && poll.canVote
    var selectedOptions by remember(poll.id) { mutableStateOf(emptySet<String>()) }
    val voted = poll.options.any { it.chosen }
    LaunchedEffect(voted, poll.closed) {
        if (voted || poll.closed) selectedOptions = emptySet()
    }
    val canOpenVotes = row.actionable && poll.canGetVoters
    Column(
        Modifier.widthIn(max = width).widthIn(min = minOf(width, 254.dp)),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        PollText(poll.question, foreground, session, files)
        PollText(poll.description, foreground, session, files)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val visibility = stringResource(if (poll.anonymous) R.string.poll_anonymous else R.string.poll_public)
            val type = when {
                poll.quiz -> stringResource(R.string.poll_quiz)
                poll.multiple -> stringResource(R.string.poll_multiple)
                else -> null
            }
            Text(
                if (type == null) visibility else stringResource(R.string.poll_type_line, type, visibility),
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (poll.closed) {
                Text(stringResource(R.string.poll_closed), style = MaterialTheme.typography.labelMedium)
            } else if (poll.closeDate > 0) PollCountdown(poll.closeDate)
        }
        Column {
            for (option in poll.options) key(option.key) {
                val checked = option.key in selectedOptions
                val showVotes = poll.showResults && canOpenVotes
                val click: (() -> Unit)? = when {
                    showVotes -> { { onVotes(PollVotesTarget(row.actionId, option.key)) } }
                    enabled && poll.multiple -> {
                        { selectedOptions = if (checked) selectedOptions - option.key else selectedOptions + option.key }
                    }
                    enabled -> { { session.polls.answer(row.actionId, intArrayOf(option.position)) } }
                    else -> null
                }
                val optionModifier = if (click != null || onMenu != null) Modifier.combinedClickable(
                    role = if (poll.multiple && enabled) Role.Checkbox else Role.Button,
                    onClick = click ?: {}, onLongClick = onMenu
                ) else Modifier
                val tint = when {
                    poll.quiz && option.correct -> LocalSemanticColours.current.success
                    poll.quiz && option.chosen -> colors.error
                    else -> colors.primary
                }
                val progress = animateFloatAsState(
                    if (poll.showResults) option.percent / 100f else 0f,
                    animationSpec = if (LocalReduceMotion.current) snap() else spring(),
                    label = "poll result"
                )
                Column(
                    Modifier.fillMaxWidth().then(optionModifier)
                        .semantics {
                            if (poll.multiple && enabled) toggleableState = ToggleableState(checked)
                            else if (poll.showResults) selected = option.chosen
                        }
                        .heightIn(min = 40.dp).padding(horizontal = 2.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val wrong = poll.quiz && option.chosen && !option.correct && poll.showResults
                        val filled = option.chosen || checked || poll.showResults && option.correct
                        PollMark(
                            filled = filled,
                            wrong = wrong,
                            colour = if (filled) tint else colors.onSurfaceVariant.copy(alpha = if (poll.showResults) 0.35f else 0.8f),
                            description = if (!filled) null else stringResource(when {
                                poll.quiz && option.correct && poll.showResults -> R.string.poll_correct
                                wrong -> R.string.poll_incorrect
                                else -> R.string.poll_your_vote
                            })
                        )
                        Box(Modifier.weight(1f)) { PollText(option.blocks, foreground, session, files) }
                        if (poll.showResults) Text(
                            stringResource(R.string.poll_result, option.percent, option.voters.grouped()),
                            style = MaterialTheme.typography.labelMedium, color = tint
                        )
                    }
                    if (poll.showResults) Box(
                        Modifier.padding(top = 5.dp).fillMaxWidth().height(4.dp).drawBehind {
                            val radius = CornerRadius(size.height / 2)
                            drawRoundRect(tint.copy(alpha = 0.15f), cornerRadius = radius)
                            drawRoundRect(tint, size = Size(size.width * progress.value, size.height), cornerRadius = radius)
                        }
                    )
                }
            }
        }
        if (poll.showResults) PollText(poll.explanation, foreground, session, files)
        if (poll.multiple && enabled) TextButton(
            enabled = poll.options.any { it.key in selectedOptions },
            onClick = {
                val positions = poll.options.filter { it.key in selectedOptions }.map { it.position }.sorted()
                session.polls.answer(row.actionId, positions.toIntArray())
            }
        ) { Text(stringResource(R.string.poll_vote)) }
        if (poll.voting) CircularProgressIndicator(Modifier.size(18.dp))
        Text(
            pluralStringResource(R.plurals.poll_voters, poll.totalVoters, poll.totalVoters.grouped()),
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant
        )
        if (canOpenVotes || row.actionable && poll.canAddOption) FlowRow {
            if (canOpenVotes) TextButton(onClick = { onVotes(PollVotesTarget(row.actionId, null)) }) {
                Text(stringResource(R.string.poll_view_votes))
            }
            if (row.actionable && poll.canAddOption) TextButton(onClick = { onAdd(row.actionId) }) {
                Text(stringResource(R.string.poll_add_option))
            }
        }
    }
}

/** A plain ring before a choice; a filled disc with a tick (or a cross for a wrong quiz answer) after it. */
@Composable
private fun PollMark(filled: Boolean, wrong: Boolean, colour: Color, description: String?) {
    Box(
        Modifier.size(20.dp).then(
            if (filled) Modifier.background(colour, CircleShape)
            else Modifier.border(1.5.dp, colour, CircleShape)
        ),
        contentAlignment = Alignment.Center
    ) {
        if (filled) Icon(
            painterResource(if (wrong) R.drawable.ic_close else R.drawable.ic_check),
            description, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.surface
        )
    }
}

@Composable
private fun PollText(blocks: List<TextBlock>, foreground: Color, session: MessageSession, files: FileRepository) {
    for (block in blocks) {
        val emojis = remember(block) { block.text.getStringAnnotations(CUSTOM_EMOJI_ENTITY, 0, block.text.length) }
        if (emojis.isEmpty() || block.isCode) {
            MessageTextBlocks(remember(block) { listOf(block) }, foreground)
            continue
        }
        val text = remember(block, emojis) {
            buildAnnotatedString {
                var cursor = 0
                for (emoji in emojis.sortedBy { it.start }) {
                    if (emoji.start < cursor) continue
                    append(block.text.subSequence(cursor, emoji.start))
                    appendInlineContent(emoji.item, block.text.text.substring(emoji.start, emoji.end))
                    cursor = emoji.end
                }
                append(block.text.subSequence(cursor, block.text.length))
            }
        }
        val inline = remember(emojis, session, files) {
            emojis.mapNotNull { it.item.toLongOrNull() }.distinct().associate { id ->
                id.toString() to InlineTextContent(Placeholder(1.15.em, 1.15.em, PlaceholderVerticalAlign.TextCenter)) { fallback ->
                    ReactionSymbol(Reaction.Custom(id), session, files, fallbackEmoji = fallback)
                }
            }
        }
        Text(text.withMessageTagLinks(), color = foreground, style = MaterialTheme.typography.bodyLarge, inlineContent = inline)
    }
}

@Composable
private fun PollCountdown(closeDate: Int) {
    fun remaining() = (closeDate.toLong() - Instant.now().epochSecond).coerceAtLeast(0)
    val seconds by produceState(remaining(), closeDate) {
        value = remaining()
        while (value > 0) {
            delay(1_000)
            value = remaining()
        }
    }
    val label = when {
        seconds == 0L -> stringResource(R.string.poll_closing)
        seconds >= 3600 -> stringResource(R.string.poll_countdown_hours, seconds / 3600, seconds / 60 % 60, seconds % 60)
        else -> stringResource(R.string.poll_countdown, seconds / 60, seconds % 60)
    }
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PollVotesSheet(
    target: PollVotesTarget,
    poll: PollState,
    session: MessageSession,
    files: FileRepository,
    onProfile: (Reactor) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedKey by remember(target) { mutableStateOf(target.optionKey) }
    val option = poll.options.firstOrNull { it.key == selectedKey } ?: poll.options.firstOrNull()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text(stringResource(R.string.poll_view_votes), style = MaterialTheme.typography.titleLarge)
            if (option != null && poll.canGetVoters) {
                val state = remember(target, option.key, option.position) { PollVoterListState() }
                LaunchedEffect(state, state.request) {
                    val offset = state.offset ?: return@LaunchedEffect
                    state.loading = true
                    state.failed = false
                    try {
                        val page = session.polls.voters(target.messageId, option.position, offset)
                        state.voters = (state.voters + page.voters).distinctBy(Reactor::key)
                        state.offset = page.nextOffset
                    } catch (_: TdException) {
                        state.failed = true
                    } finally {
                        state.loading = false
                    }
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (choice in poll.options) key(choice.key) {
                                FilterChip(selected = choice.key == option.key, onClick = { selectedKey = choice.key },
                                    label = { Text(choice.text, maxLines = 2) })
                            }
                        }
                    }
                    items(state.voters, key = { "${it.key.user}:${it.key.id}" }) { voter ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onProfile(voter) }.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Avatar(voter.person.avatar, files, 36.dp)
                            Text(voter.person.name)
                        }
                    }
                    item {
                        when {
                            state.loading -> CircularProgressIndicator(Modifier.padding(10.dp).size(22.dp))
                            state.failed -> MessageActionRetry(R.string.poll_voters_failed) { state.request++ }
                            state.offset != null -> TextButton(onClick = { state.request++ }) {
                                Text(stringResource(R.string.poll_load_more))
                            }
                            state.voters.isEmpty() -> Text(stringResource(R.string.poll_no_votes), Modifier.padding(vertical = 12.dp))
                        }
                    }
                }
            } else Text(stringResource(R.string.poll_votes_unavailable), Modifier.padding(vertical = 12.dp))
        }
    }
}

private class PollVoterListState {
    var voters by mutableStateOf(emptyList<Reactor>())
    var offset by mutableStateOf<Int?>(0)
    var loading by mutableStateOf(true)
    var failed by mutableStateOf(false)
    var request by mutableIntStateOf(0)
}

@Composable
internal fun AddPollOptionDialog(id: Long, session: MessageSession, onDismiss: () -> Unit) {
    var text by remember(id) { mutableStateOf("") }
    var busy by remember(id) { mutableStateOf(false) }
    var failed by remember(id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.poll_add_option)) },
        text = {
            Column {
                PollField(text, { text = it; failed = false }, R.string.poll_option, pollOptionLimit, !busy)
                if (failed) Text(stringResource(R.string.poll_add_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && text.trim().fitsPollText(pollOptionLimit), onClick = {
                busy = true
                scope.launch {
                    if (session.polls.addOption(id, text)) onDismiss() else failed = true
                    busy = false
                }
            }) { Text(stringResource(R.string.poll_add_option)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.message_actions_cancel)) } }
    )
}

@Composable
internal fun PollField(
    text: String, onChange: (String) -> Unit, label: Int, limit: Int, enabled: Boolean,
    singleLine: Boolean = true, supportingError: Int? = null
) {
    val length = text.trim().codePointsCount()
    OutlinedTextField(
        value = text, onValueChange = onChange, enabled = enabled,
        label = { Text(stringResource(label)) },
        supportingText = {
            Text(if (supportingError == null) stringResource(R.string.poll_character_count, length.grouped(), limit.grouped())
                else stringResource(supportingError))
        },
        modifier = Modifier.fillMaxWidth(), isError = length > limit || supportingError != null,
        singleLine = singleLine, maxLines = if (singleLine) 1 else 4
    )
}
