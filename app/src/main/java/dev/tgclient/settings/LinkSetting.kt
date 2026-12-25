package dev.tgclient.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.tgclient.R
import dev.tgclient.ui.officialClients

private const val LINK_HOST = "t.me"

private data class LinkHolder(val packageName: String, val label: String)

private data class LinkState(val opensHere: Boolean, val holders: List<LinkHolder>)

/** Whether t.me links from other apps open here. Only the user can change that, on a system page. */
@Composable
internal fun linkSetting(): SettingsEntry {
    val context = LocalContext.current
    var state by remember { mutableStateOf(context.linkState()) }
    var explaining by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        state = context.linkState()
        onPauseOrDispose {}
    }
    if (explaining) LinkDialog(state.holders, onOpen = context::openLinkSettings) { explaining = false }
    return setting(
        "links", SettingsCategory.Chats, R.string.links_setting, R.string.settings_search_links,
        stringResource(if (state.opensHere) R.string.links_setting_on else R.string.links_setting_off)
    ) {
        ActionSettingRow(it) { if (state.opensHere) context.openLinkSettings(context.packageName) else explaining = true }
    }
}

@Composable
private fun LinkDialog(holders: List<LinkHolder>, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.links_setting)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.links_dialog_intro))
                for (holder in holders) {
                    Text(stringResource(R.string.links_dialog_release, holder.label))
                    TextButton(onClick = { onOpen(holder.packageName) }) {
                        Text(stringResource(R.string.links_dialog_open, holder.label))
                    }
                }
                Text(stringResource(R.string.links_dialog_add))
                TextButton(onClick = { onOpen(context.packageName) }) {
                    Text(stringResource(R.string.links_dialog_open, stringResource(R.string.app_name)))
                }
                Text(stringResource(R.string.links_dialog_tg))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.links_dialog_done)) } }
    )
}

private fun Context.linkState(): LinkState {
    val domains = getSystemService(DomainVerificationManager::class.java)
    fun opensLinks(packageName: String): Boolean = try {
        domains.getDomainVerificationUserState(packageName)?.let {
            it.isLinkHandlingAllowed &&
                it.hostToStateMap[LINK_HOST].let { host -> host != null && host != DomainVerificationUserState.DOMAIN_STATE_NONE }
        } == true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
    // Android gives t.me to these apps without asking, and no other app can be chosen until the user turns that off.
    val holders = officialClients.filter(::opensLinks).map {
        LinkHolder(it, packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, 0)).toString())
    }
    return LinkState(opensLinks(packageName) && holders.isEmpty(), holders)
}

private fun Context.openLinkSettings(packageName: String) {
    val app = Uri.fromParts("package", packageName, null)
    try {
        startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, app))
    } catch (_: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
    }
}
