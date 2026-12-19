package dev.tgclient.settings

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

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
