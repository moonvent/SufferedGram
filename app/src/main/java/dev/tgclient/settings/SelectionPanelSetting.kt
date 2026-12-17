package dev.tgclient.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R

internal val SelectionPanelSide.selectionPanelAlignment: Alignment
    get() = when (this) {
        SelectionPanelSide.Left -> AbsoluteAlignment.CenterLeft
        SelectionPanelSide.Right -> AbsoluteAlignment.CenterRight
        SelectionPanelSide.Center -> Alignment.Center
    }

internal fun Modifier.selectionSideDrag(settings: SettingsPreferences): Modifier = pointerInput(settings) {
    var distance = 0f
    detectHorizontalDragGestures(
        onDragStart = { distance = 0f },
        onDragEnd = {
            if (kotlin.math.abs(distance) >= 24.dp.toPx()) {
                settings.setSelectionPanelSide(if (distance < 0f) SelectionPanelSide.Left else SelectionPanelSide.Right)
            }
        }
    ) { _, amount -> distance += amount }
}

@Composable
internal fun SelectionPanelSetting(settings: SettingsPreferences) {
    val side by settings.selectionPanelSide.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    Box {
        ListItem(
            headlineContent = { Text(stringResource(R.string.selection_panel_setting)) },
            supportingContent = { Text(stringResource((side ?: SelectionPanelSide.Right).label)) },
            trailingContent = { Icon(painterResource(R.drawable.ic_down), null) },
            modifier = Modifier.clickable { expanded = true }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (choice in SelectionPanelSide.entries) {
                DropdownMenuItem(text = { Text(stringResource(choice.label)) }, onClick = {
                    settings.setSelectionPanelSide(choice)
                    expanded = false
                })
            }
        }
    }
}
