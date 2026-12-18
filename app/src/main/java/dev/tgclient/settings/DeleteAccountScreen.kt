package dev.tgclient.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.auth.ACCOUNT_DELETE_CONFIRMATION
import dev.tgclient.auth.AccountDeletionError
import dev.tgclient.auth.AccountDeletionFailure
import dev.tgclient.auth.AuthRepository
import dev.tgclient.auth.isAccountDeletionConfirmed

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeleteAccountScreen(auth: AuthRepository, onBack: () -> Unit) {
    val state by auth.state.collectAsStateWithLifecycle()
    val deletion by auth.deletion.collectAsStateWithLifecycle()
    var reason by rememberSaveable { mutableStateOf("") }
    var confirmation by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmOpen by remember { mutableStateOf(false) }
    var browserFailed by remember { mutableStateOf(false) }
    val busy = state.busy
    val canDelete = !busy && isAccountDeletionConfirmed(confirmation) &&
        (!deletion.passwordRequired || password.isNotEmpty())
    val uriHandler = LocalUriHandler.current
    val url = stringResource(R.string.account_delete_web_url)
    val focusManager = LocalFocusManager.current
    val errorColor = MaterialTheme.colorScheme.error
    BackHandler(enabled = busy) {}

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.account_delete_title), Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                }
            )
        }
    ) { insets ->
        Box(
            Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(stringResource(R.string.account_delete_consequences))
                Text(stringResource(R.string.account_delete_groups))
                TextButton(enabled = !busy, onClick = {
                    browserFailed = try {
                        uriHandler.openUri(url)
                        false
                    } catch (_: IllegalArgumentException) {
                        true
                    }
                }) { Text(stringResource(R.string.account_delete_web)) }
                if (browserFailed) Text(stringResource(R.string.account_delete_web_error), color = errorColor)
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text(stringResource(R.string.account_delete_reason)) },
                    enabled = !busy,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmation,
                    onValueChange = { confirmation = it },
                    label = { Text(stringResource(R.string.account_delete_type_confirmation, ACCOUNT_DELETE_CONFIRMATION)) },
                    enabled = !busy,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
                if (deletion.passwordRequired) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(stringResource(R.string.account_delete_password)) },
                        enabled = !busy,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                deletion.error?.let { error ->
                    Text(
                        deletionErrorText(error), color = errorColor,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                Button(
                    onClick = {
                        focusManager.clearFocus()
                        confirmOpen = true
                    },
                    enabled = canDelete,
                    colors = ButtonDefaults.buttonColors(containerColor = errorColor, contentColor = MaterialTheme.colorScheme.onError)
                ) { Text(stringResource(if (busy) R.string.account_delete_working else R.string.account_delete_title)) }
            }
        }
    }

    if (confirmOpen) {
        val cancelFocus = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { confirmOpen = false },
            title = { Text(stringResource(R.string.account_delete_confirm_title)) },
            confirmButton = {
                TextButton(enabled = canDelete, onClick = {
                    confirmOpen = false
                    auth.deleteAccount(confirmation, reason, password)
                    password = ""
                }) { Text(stringResource(R.string.account_delete_title), color = errorColor) }
            },
            dismissButton = {
                TextButton(onClick = { confirmOpen = false }, modifier = Modifier.focusRequester(cancelFocus)) {
                    Text(stringResource(R.string.account_delete_cancel))
                    LaunchedEffect(Unit) { cancelFocus.requestFocus() }
                }
            }
        )
    }
}

@Composable
private fun deletionErrorText(error: AccountDeletionError): String = when (error.failure) {
    AccountDeletionFailure.Password -> stringResource(
        if (error.triedPassword) R.string.account_delete_password_retry else R.string.account_delete_password_required
    )
    AccountDeletionFailure.Scheduled -> stringResource(R.string.account_delete_scheduled, error.detail.orEmpty())
    AccountDeletionFailure.TooRecent -> stringResource(R.string.account_delete_too_recent, error.detail.orEmpty())
    AccountDeletionFailure.Other -> error.detail?.let { stringResource(R.string.account_delete_server_error, it) }
        ?: stringResource(R.string.request_error, error.code)
}
