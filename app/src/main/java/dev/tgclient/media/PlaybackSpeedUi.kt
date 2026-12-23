package dev.tgclient.media

import androidx.compose.foundation.background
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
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
    var dialSpeed by remember { mutableStateOf<Float?>(null) }
    var anchor by remember { mutableStateOf(IntRect.Zero) }
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val shown = dialSpeed ?: speed
    val label = speedLabel(shown)
    val description = stringResource(R.string.media_speed_change, label)
    val pickerLabel = stringResource(R.string.media_speed_picker)
    val options by playback.speedOptions.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val scale = remember(options.maximum, locale, context) {
        val format = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }
        DialScale(0.5f, options.maximum, 0.25f, majorEvery = 2, degreesPerStep = 18f, dragPerStep = 24.dp) {
            context.getString(R.string.media_speed_value, format.format(it.toDouble()))
        }
    }
    val current by rememberUpdatedState(speed)
    Box(
        Modifier.height(30.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .onGloballyPositioned { anchor = it.boundsInWindow().roundToIntRect() }
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick { playback.cycleSpeed(); true }
                onLongClick(pickerLabel) { pickerOpen = true; true }
            }
            .holdForDial(
                scale, windowHeight, { anchor }, { current },
                onTap = playback::cycleSpeed,
                onOpen = { dialSpeed = it },
                onChange = {
                    dialSpeed = it
                    playback.previewSpeed(it)
                },
                onRelease = {
                    dialSpeed = null
                    playback.setSpeed(it)
                }
            )
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.labelLarge)
        dialSpeed?.let { ArcDial(anchor, scale, it, pickerLabel) }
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
