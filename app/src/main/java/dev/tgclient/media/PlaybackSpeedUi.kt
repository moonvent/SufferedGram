package dev.tgclient.media

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import java.text.NumberFormat

@Composable
internal fun speedNumber(speed: Float): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale, speed) {
        NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }.format(speed.toDouble())
    }
}

@Composable
internal fun speedLabel(speed: Float): String = stringResource(R.string.media_speed_value, speedNumber(speed))

@Composable
internal fun SpeedButton(speed: Float, playback: MediaPlaybackController) {
    var pickerOpen by remember { mutableStateOf(false) }
    val label = speedLabel(speed)
    val description = stringResource(R.string.media_speed_change, label)
    val pickerLabel = stringResource(R.string.media_speed_picker)
    Box(
        Modifier.height(30.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .semantics { contentDescription = description }
            .combinedClickable(
                role = Role.Button,
                onClick = playback::cycleSpeed,
                onLongClickLabel = pickerLabel,
                onLongClick = { pickerOpen = true }
            )
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.labelLarge)
    }
    if (pickerOpen) {
        val options by playback.speedOptions.collectAsStateWithLifecycle()
        val values = remember(options) { options.pickerValues() }
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (values.indexOf(speed) - 1).coerceAtLeast(0))
        AlertDialog(
            onDismissRequest = { pickerOpen = false },
            title = { Text(pickerLabel) },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp).selectableGroup(), state = list) {
                    items(values, key = { it }) { choice ->
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(choice == speed, role = Role.RadioButton) {
                                    playback.setSpeed(choice)
                                    pickerOpen = false
                                }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = choice == speed, onClick = null)
                            Text(speedLabel(choice), modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickerOpen = false }) { Text(stringResource(R.string.media_speed_close)) }
            }
        )
    }
}
