package dev.tgclient.export

import dev.tgclient.ui.grouped
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.tgclient.R
import dev.tgclient.messages.utcDate
import dev.tgclient.td.TdException
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException

private enum class Period(val days: Int) { Day(1), Week(7), Fifteen(15), Month(30), HalfYear(180), Year(360), All(0), Custom(0) }

@Composable
internal fun ChatExportDialog(onDismiss: () -> Unit, export: suspend (ExportOptions, (Int) -> Unit) -> ExportResult) {
    val context = LocalContext.current
    val today = remember { LocalDate.now() }
    var period by remember { mutableStateOf(Period.Week) }
    var custom by remember { mutableStateOf<Pair<LocalDate, LocalDate>?>(null) }
    var picking by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf(ExportFormat.Html) }
    var media by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var requested by remember { mutableStateOf<ExportOptions?>(null) }
    var result by remember { mutableStateOf<ExportResult?>(null) }
    var count by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(requested) {
        val options = requested ?: return@LaunchedEffect
        failed = false
        count = 0
        try {
            result = export(options) { count = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            failed = true
        } catch (_: TdException) {
            failed = true
        } catch (_: SecurityException) {
            failed = true
        } catch (_: IllegalArgumentException) {
            failed = true
        } catch (_: android.database.sqlite.SQLiteException) {
            failed = true
        } finally {
            requested = null
        }
    }

    val saved = result
    when {
        saved != null -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.export_saved)) },
            text = { Text(saved.folder) },
            confirmButton = {
                TextButton(onClick = { openExport(context, saved, share = false) }) { Text(stringResource(R.string.export_open)) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.archive_close)) }
                TextButton(onClick = { openExport(context, saved, share = true) }) { Text(stringResource(R.string.export_share)) }
            }
        )
        requested != null -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.export_working)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.export_progress, count.grouped()))
                }
            },
            confirmButton = {
                TextButton(onClick = { requested = null }) { Text(stringResource(R.string.export_cancel)) }
            }
        )
        picking -> ExportDateRange(today, custom, { picking = false }) {
            custom = it
            period = Period.Custom
            picking = false
        }
        else -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.export_chat)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.export_period), style = MaterialTheme.typography.titleSmall)
                    for (choice in Period.entries) {
                        val label = when (choice) {
                            Period.Day -> stringResource(R.string.export_last_day)
                            Period.All -> stringResource(R.string.export_all)
                            Period.Custom -> custom?.let { (start, end) ->
                                stringResource(R.string.export_date_range, start.toString(), end.toString())
                            } ?: stringResource(R.string.export_custom)
                            else -> stringResource(R.string.export_last_days, choice.days)
                        }
                        ExportRadio(label, period == choice) {
                            if (choice == Period.Custom) picking = true else period = choice
                        }
                    }
                    Text(stringResource(R.string.export_format), style = MaterialTheme.typography.titleSmall)
                    Row {
                        for (choice in ExportFormat.entries) {
                            Row(
                                Modifier.weight(1f).selectable(format == choice, role = Role.RadioButton) { format = choice }
                                    .padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(format == choice, onClick = null, modifier = Modifier.padding(end = 8.dp))
                                Text(stringResource(if (choice == ExportFormat.Html) R.string.export_html else R.string.export_pdf))
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(media, { media = it })
                        Text(stringResource(R.string.export_include_media))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(history, { history = it })
                        Text(stringResource(R.string.export_include_history))
                    }
                    if (failed) Text(stringResource(R.string.export_failed), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val dates = when (period) {
                        Period.All -> null to today
                        Period.Custom -> checkNotNull(custom)
                        else -> today.minusDays(period.days.toLong() - 1) to today
                    }
                    requested = ExportOptions(dates.first, dates.second, format, media, history)
                }) { Text(stringResource(R.string.export_start)) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.export_cancel)) }
            }
        )
    }
}

@Composable
private fun ExportRadio(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected, onClick = null, modifier = Modifier.padding(end = 8.dp))
        Text(label)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportDateRange(
    today: LocalDate,
    initial: Pair<LocalDate, LocalDate>?,
    onDismiss: () -> Unit,
    onSelect: (Pair<LocalDate, LocalDate>) -> Unit
) {
    val picker = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initial?.first?.startUtcMillis(),
        initialSelectedEndDateMillis = initial?.second?.startUtcMillis(),
        initialDisplayedMonthMillis = (initial?.first ?: today).startUtcMillis(),
        yearRange = (minOf(2000, today.year))..today.year,
        selectableDates = remember(today) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcDate(utcTimeMillis) <= today
            }
        }
    )
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = { TopAppBar(title = { Text(stringResource(R.string.export_custom), Modifier.semantics { heading() }) }) },
            bottomBar = {
                Row(
                    Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.export_cancel)) }
                    Button(
                        enabled = picker.selectedStartDateMillis != null && picker.selectedEndDateMillis != null,
                        onClick = {
                            val start = utcDate(checkNotNull(picker.selectedStartDateMillis))
                            val end = utcDate(checkNotNull(picker.selectedEndDateMillis))
                            onSelect(start to end)
                        }
                    ) { Text(stringResource(R.string.export_use_dates)) }
                }
            }
        ) { padding ->
            DateRangePicker(state = picker, modifier = Modifier.padding(padding), title = null)
        }
    }
}

private fun LocalDate.startUtcMillis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun openExport(context: Context, result: ExportResult, share: Boolean) {
    val intent = if (share) Intent(Intent.ACTION_SEND).apply {
        type = result.mime
        putExtra(Intent.EXTRA_STREAM, result.uri)
    } else Intent(Intent.ACTION_VIEW).setDataAndType(result.uri, result.mime)
    intent.clipData = ClipData.newRawUri(context.getString(R.string.export_chat), result.uri)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(if (share) Intent.createChooser(intent, context.getString(R.string.export_share)) else intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.export_open_failed, Toast.LENGTH_SHORT).show()
    }
}
