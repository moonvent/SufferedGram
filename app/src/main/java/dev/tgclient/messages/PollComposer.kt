package dev.tgclient.messages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.tgclient.R

private data class DraftOption(val id: Int, val text: String = "")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PollComposerSheet(
    session: MessageSession, state: ComposerState, forcedQuiz: Boolean? = null, onDismiss: () -> Unit
) {
    var question by remember { mutableStateOf("") }
    var options by remember { mutableStateOf(listOf(DraftOption(0), DraftOption(1))) }
    var nextId by remember { mutableIntStateOf(2) }
    var correct by remember { mutableStateOf<Int?>(null) }
    var anonymous by remember { mutableStateOf(true) }
    var multiple by remember { mutableStateOf(false) }
    var quiz by remember(forcedQuiz) { mutableStateOf(forcedQuiz == true) }
    var explanation by remember { mutableStateOf("") }
    var timer by remember { mutableIntStateOf(0) }
    var addOptions by remember { mutableStateOf(false) }
    var submittingAt by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(session) { session.polls.loadLimits() }
    val enabled = !state.sending
    val draft = PollDraft(
        question, options.map(DraftOption::text), anonymous, multiple, quiz,
        options.indexOfFirst { it.id == correct }.takeIf { it >= 0 }, explanation, timer, addOptions
    )
    LaunchedEffect(state.sending, state.accepted, state.sendError, submittingAt) {
        val accepted = submittingAt ?: return@LaunchedEffect
        if (state.accepted > accepted) onDismiss()
        else if (!state.sending && state.sendError != null) submittingAt = null
    }
    ModalBottomSheet(onDismissRequest = { if (enabled) onDismiss() }, modifier = Modifier.imePadding()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.poll_create), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                SendOptionsButton(
                    enabled && state.pollsAllowed && draft.isValid(state.maxPollOptions, state.maxPollPeriod),
                    state.whenOnline
                ) { mode ->
                    submittingAt = state.accepted
                    session.outbox.sendPoll(draft, mode)
                }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                PollField(question, { question = it }, R.string.poll_question, pollQuestionLimit, enabled, singleLine = false)
                for ((index, option) in options.withIndex()) key(option.id) {
                    Column {
                        PollField(option.text, { value ->
                            options = options.map { if (it.id == option.id) it.copy(text = value) else it }
                        }, R.string.poll_option, pollOptionLimit, enabled)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (quiz) {
                                Row(
                                    Modifier.weight(1f).clickable(enabled, role = Role.RadioButton) { correct = option.id },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(selected = correct == option.id, onClick = null, enabled = enabled)
                                    Text(stringResource(R.string.poll_correct), Modifier.padding(start = 4.dp))
                                }
                            }
                            IconButton(enabled = enabled && index > 0, onClick = { options = options.moved(index, index - 1) }) {
                                Icon(painterResource(R.drawable.ic_down), stringResource(R.string.poll_move_up), Modifier.rotate(180f))
                            }
                            IconButton(
                                enabled = enabled && index < options.lastIndex,
                                onClick = { options = options.moved(index, index + 1) }
                            ) { Icon(painterResource(R.drawable.ic_down), stringResource(R.string.poll_move_down)) }
                            IconButton(enabled = enabled && options.size > 2, onClick = {
                                if (correct == option.id) correct = null
                                options = options.filterNot { it.id == option.id }
                            }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.poll_remove_option)) }
                        }
                    }
                }
                TextButton(enabled = enabled && options.size < state.maxPollOptions, onClick = {
                    options = options + DraftOption(nextId++)
                }) { Text(stringResource(R.string.poll_add_option)) }
                if (!state.channelPoll) PollSwitch(R.string.poll_anonymous_setting, anonymous, enabled) { anonymous = it }
                PollSwitch(R.string.poll_multiple, multiple && !quiz, enabled && !quiz) { multiple = it }
                PollSwitch(R.string.poll_quiz, quiz, enabled && forcedQuiz == null) { quiz = it }
                if (!state.channelPoll && !anonymous && !quiz) {
                    PollSwitch(R.string.poll_allow_adding, addOptions, enabled) { addOptions = it }
                }
                if (quiz) PollField(
                    explanation, { explanation = it }, R.string.poll_explanation, pollExplanationLimit,
                    enabled, singleLine = false,
                    supportingError = R.string.poll_explanation_lines.takeIf { explanation.trim().count { it == '\n' } > 2 }
                )
                Text(stringResource(R.string.poll_close_timer), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((duration, label) in pollTimers) {
                        if (duration > state.maxPollPeriod) continue
                        FilterChip(
                            selected = timer == duration, onClick = { timer = duration }, enabled = enabled,
                            label = { Text(stringResource(label)) }
                        )
                    }
                }
                state.sendError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

private val pollTimers = listOf(
    0 to R.string.poll_no_timer, 60 to R.string.poll_one_minute, 300 to R.string.poll_five_minutes,
    3600 to R.string.poll_one_hour, 86_400 to R.string.poll_one_day
)

private fun List<DraftOption>.moved(from: Int, to: Int) = toMutableList().apply { add(to, removeAt(from)) }

@Composable
private fun PollSwitch(label: Int, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 45.dp).toggleable(checked, enabled, Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
