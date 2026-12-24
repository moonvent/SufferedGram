package dev.tgclient.account

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import dev.tgclient.R
import dev.tgclient.settings.ConfirmDialog
import dev.tgclient.settings.PageChoice
import dev.tgclient.settings.PageRow
import dev.tgclient.settings.PageSwitch
import dev.tgclient.settings.SettingsSubpage
import dev.tgclient.settings.pageHeading
import dev.tgclient.settings.pageNote
import dev.tgclient.settings.rememberPageActions
import dev.tgclient.settings.rememberRemote
import dev.tgclient.settings.remote
import org.drinkless.tdlib.TdApi

/** Days without activity after which the server signs a device out. */
private val sessionTtls = listOf(7, 30, 90, 180, 365)

private val TdApi.Session.app get() = "$applicationName $applicationVersion".trim()
private val TdApi.Session.device get() = deviceModel.ifBlank { platform }.ifBlank { app }

@Composable
internal fun DevicesScreen(account: AccountControls, onBack: () -> Unit) {
    val page = rememberPageActions()
    val sessions = rememberRemote(account) { account.sessions() }
    var opened by remember { mutableStateOf<TdApi.Session?>(null) }
    var endingAll by remember { mutableStateOf(false) }
    val change = { action: suspend () -> Unit ->
        page.run {
            action()
            sessions.value = account.sessions()
        }
    }
    SettingsSubpage(stringResource(R.string.devices_title), onBack, page) {
        remote(sessions) { value ->
            val (own, others) = value.sessions.partition { it.isCurrent }
            val (unconfirmed, known) = others.partition { it.isUnconfirmed }
            if (unconfirmed.isNotEmpty()) {
                pageHeading(R.string.devices_unconfirmed)
                pageNote(R.string.devices_unconfirmed_note)
                items(unconfirmed, key = { it.id }) { SessionRow(it) { opened = it } }
            }
            pageHeading(R.string.devices_current)
            items(own, key = { it.id }) { SessionRow(it) { opened = it } }
            if (others.isNotEmpty()) item("end_all") {
                PageRow(stringResource(R.string.devices_end_all), destructive = true, enabled = !page.busy) { endingAll = true }
            }
            if (known.isNotEmpty()) {
                pageHeading(R.string.devices_others)
                items(known, key = { it.id }) { SessionRow(it) { opened = it } }
            }
            pageHeading(R.string.devices_inactive)
            item("ttl") {
                val days = value.inactiveSessionTtlDays
                PageChoice(
                    stringResource(R.string.devices_ttl), days, (sessionTtls + days).filter { it > 0 }.distinct().sorted(), { daysText(it) }, !page.busy
                ) { next -> change { account.setSessionTtl(next) } }
            }
        }
    }
    opened?.let { session ->
        SessionDialog(
            session, onDismiss = { opened = null },
            onCalls = { accepts ->
                opened = null
                change { account.setAcceptsCalls(session.id, accepts) }
            },
            onConfirm = {
                opened = null
                change { account.confirm(session.id) }
            },
            onEnd = {
                opened = null
                change { account.terminate(session.id) }
            }
        )
    }
    if (endingAll) ConfirmDialog(
        stringResource(R.string.devices_end_all_question), stringResource(R.string.devices_end_all), onDismiss = { endingAll = false }
    ) { change { account.terminateOthers() } }
}

@Composable
private fun SessionRow(session: TdApi.Session, onClick: () -> Unit) {
    val state = when {
        session.isCurrent -> null
        session.isPasswordPending -> stringResource(R.string.devices_password_pending)
        else -> dateTimeText(session.lastActiveDate)
    }
    PageRow(session.device, listOfNotNull(session.app, session.location.ifBlank { null }, state).joinToString("\n"), onClick = onClick)
}

@Composable
private fun SessionDialog(
    session: TdApi.Session, onDismiss: () -> Unit, onCalls: (Boolean) -> Unit, onConfirm: () -> Unit, onEnd: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(session.device) },
        text = {
            Column {
                val lines = listOfNotNull(
                    session.app,
                    if (session.isOfficialApplication) null else stringResource(R.string.devices_unofficial),
                    "${session.platform} ${session.systemVersion}".trim().ifEmpty { null },
                    session.location.ifBlank { null }, session.ipAddress.ifBlank { null },
                    stringResource(R.string.devices_signed_in, dateTimeText(session.logInDate))
                )
                Text(lines.joinToString("\n"))
                PageSwitch(stringResource(R.string.devices_calls), session.canAcceptCalls, onChange = onCalls)
            }
        },
        confirmButton = {
            // This device signs out through Log out, which also clears its data.
            if (!session.isCurrent) TextButton(onClick = onEnd) {
                Text(stringResource(R.string.devices_end), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            if (session.isUnconfirmed) TextButton(onClick = onConfirm) { Text(stringResource(R.string.devices_confirm)) }
            else TextButton(onClick = onDismiss) { Text(stringResource(R.string.message_actions_cancel)) }
        }
    )
}
