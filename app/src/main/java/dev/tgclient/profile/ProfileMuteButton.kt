package dev.tgclient.profile

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.tgclient.R
import dev.tgclient.notifications.MuteDurationDialog
import kotlinx.coroutines.launch

@Composable
internal fun ProfileMuteButton(
    profile: ProfileSession,
    muted: Boolean,
    busy: Boolean,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var durationOpen by remember(profile) { mutableStateOf(false) }
    Button(
        onClick = {
            if (muted) scope.launch { profile.setMute(0) }
            else durationOpen = true
        },
        enabled = !busy,
        modifier = modifier
    ) {
        Text(stringResource(if (muted) R.string.profile_unmute else R.string.profile_mute))
    }
    if (durationOpen) {
        MuteDurationDialog(onDismiss = { durationOpen = false }, onSelect = { duration ->
            durationOpen = false
            scope.launch { profile.setMute(duration.seconds) }
        })
    }
}
