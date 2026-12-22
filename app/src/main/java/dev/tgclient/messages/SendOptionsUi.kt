package dev.tgclient.messages

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.drinkless.tdlib.TdApi

@Composable
internal fun SendOptionsButton(
    enabled: Boolean,
    whenOnline: Boolean,
    modifier: Modifier = Modifier,
    onSend: (SendMode) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    SendOptionsTarget(enabled, whenOnline, modifier, onSend) { gestures ->
        Box(gestures.size(48.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(40.dp).background(
                    if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.12f), CircleShape
                ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(R.drawable.ic_send), stringResource(R.string.message_send),
                    tint = if (enabled) colors.onPrimary else colors.onSurface.copy(alpha = 0.38f)
                )
            }
        }
    }
}

// Filled like the Send button beside it, so it reads as a second send button and not as a label.
@Composable
internal fun TimecodeSendPill(seconds: Long, enabled: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val time = formatTimecode(seconds)
    val content = if (enabled) colors.onPrimary else colors.onSurface.copy(alpha = 0.38f)
    Box(modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.height(40.dp)
                .background(if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.12f), CircleShape)
                .padding(start = 10.dp, end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painterResource(R.drawable.ic_clock), stringResource(R.string.timecode_reply_send, time),
                Modifier.size(18.dp), tint = content
            )
            Text(time, Modifier.clearAndSetSemantics {}, color = content, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
internal fun TimecodeSendContent(seconds: Long, color: Color, modifier: Modifier = Modifier) {
    val time = formatTimecode(seconds)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(
            painterResource(R.drawable.ic_clock), stringResource(R.string.timecode_reply_send, time),
            Modifier.size(18.dp), tint = color
        )
        Text(time, Modifier.clearAndSetSemantics {}, color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

@Composable
internal fun SendOptionsTarget(
    enabled: Boolean,
    whenOnline: Boolean,
    modifier: Modifier = Modifier,
    onSend: (SendMode) -> Unit,
    preview: (@Composable () -> Unit)? = null,
    shape: Shape = CircleShape,
    extra: (@Composable (close: () -> Unit) -> Unit)? = null,
    content: @Composable (Modifier) -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    var schedule by remember { mutableStateOf(false) }
    Box(modifier) {
        content(Modifier.clip(shape).combinedClickable(
            enabled = enabled, role = Role.Button,
            onLongClickLabel = stringResource(R.string.send_options),
            onLongClick = { menu = true },
            onClick = { onSend(SendMode()) }
        ))
        if (menu) DropdownMenu(expanded = true, onDismissRequest = { menu = false }) {
            if (preview != null) {
                preview()
                DropdownMenuItem(text = { Text(stringResource(R.string.message_send)) }, onClick = {
                    menu = false
                    onSend(SendMode())
                })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.send_without_sound)) }, onClick = {
                menu = false
                onSend(SendMode(silent = true))
            })
            DropdownMenuItem(text = { Text(stringResource(R.string.schedule_message)) }, onClick = {
                menu = false
                schedule = true
            })
            extra?.invoke { menu = false }
        }
    }
    if (schedule) SchedulePicker(whenOnline, { schedule = false }) {
        schedule = false
        onSend(SendMode(schedule = it))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SchedulePicker(
    whenOnline: Boolean,
    dismiss: () -> Unit,
    onSelect: (TdApi.MessageSchedulingState) -> Unit
) {
    val now = remember { ZonedDateTime.now() }
    val today = now.toLocalDate()
    val latest = today.plusDays(367)
    val context = LocalContext.current
    var date by remember { mutableStateOf<LocalDate?>(null) }
    if (date == null) {
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = now.plusMinutes(5).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            yearRange = today.year..latest.year,
            initialDisplayMode = DisplayMode.Picker,
            selectableDates = remember(today) {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long) = utcDate(utcTimeMillis) in today..latest
                }
            }
        )
        DatePickerDialog(
            onDismissRequest = dismiss,
            confirmButton = {
                TextButton(enabled = picker.selectedDateMillis != null, onClick = {
                    date = picker.selectedDateMillis?.let(::utcDate)
                }) { Text(stringResource(R.string.schedule_choose_time)) }
            },
            dismissButton = {
                if (whenOnline) TextButton(onClick = { onSelect(TdApi.MessageSchedulingStateSendWhenOnline()) }) {
                    Text(stringResource(R.string.schedule_when_online))
                }
            }
        ) { DatePicker(picker) }
    } else {
        val initial = now.plusMinutes(5)
        val time = rememberTimePickerState(initial.hour, initial.minute, DateFormat.is24HourFormat(context))
        val instant = checkNotNull(date).atTime(LocalTime.of(time.hour, time.minute)).atZone(now.zone).toInstant()
        val current = Instant.now()
        val valid = instant > current && instant < current.plusSeconds(367L * 86_400) &&
            instant.epochSecond <= Int.MAX_VALUE
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.schedule_choose_time)) },
            text = {
                Box(Modifier.heightIn(min = 90.dp), contentAlignment = Alignment.Center) {
                    TimePicker(time)
                }
            },
            confirmButton = {
                TextButton(enabled = valid, onClick = {
                    onSelect(TdApi.MessageSchedulingStateSendAtDate(instant.epochSecond.toInt(), 0))
                }) { Text(stringResource(R.string.schedule_message)) }
            },
            dismissButton = {
                TextButton(onClick = { date = null }) { Text(stringResource(R.string.back)) }
            }
        )
    }
}

internal fun utcDate(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
