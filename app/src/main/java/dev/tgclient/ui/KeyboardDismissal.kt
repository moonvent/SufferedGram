package dev.tgclient.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

/** Hides the keyboard at once. Without it the keyboard stays until the field leaves the screen, after all animations. */
@Composable
internal fun rememberKeyboardDismissal(): () -> Unit {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    return remember(focus, keyboard) {
        {
            keyboard?.hide()
            focus.clearFocus()
        }
    }
}
