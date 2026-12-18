package dev.tgclient.auth

import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.tgclient.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.normalizePhoneNumber

@Composable
internal fun AuthScreen(state: AuthState, auth: AuthRepository, onCancel: (() -> Unit)? = null) {
    var phone by rememberSaveable { mutableStateOf("") }
    Box(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            val step = state.step
            key(step) {
                when (step) {
                    AuthStep.MissingCredentials -> {
                        AuthHeading(stringResource(R.string.auth_missing_keys))
                        AuthDescription(stringResource(R.string.auth_add_keys))
                        state.error?.let { AuthError(it) }
                    }
                    AuthStep.Starting -> {
                        AuthHeading(stringResource(R.string.auth_connecting))
                        if (state.error == null) CircularProgressIndicator(Modifier.size(24.dp))
                        else AuthError(state.error)
                    }
                    AuthStep.LocalKeyUnavailable -> {
                        var confirm by rememberSaveable { mutableStateOf(false) }
                        AuthHeading(stringResource(R.string.local_database_key_lost_title))
                        AuthDescription(stringResource(R.string.local_database_key_lost_body))
                        Button(onClick = { confirm = true }) { Text(stringResource(R.string.local_database_sign_in_again)) }
                        if (confirm) AlertDialog(
                            onDismissRequest = { confirm = false },
                            title = { Text(stringResource(R.string.local_database_sign_in_again)) },
                            text = { Text(stringResource(R.string.local_database_reset_body)) },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirm = false
                                    auth.signInAfterKeyLoss()
                                }) { Text(stringResource(R.string.local_database_sign_in_again)) }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.account_delete_cancel)) }
                            }
                        )
                    }
                    AuthStep.SigningOut -> {
                        AuthHeading(stringResource(R.string.auth_signing_out))
                        CircularProgressIndicator(Modifier.size(24.dp))
                    }
                    AuthStep.CleanupFailed -> {
                        AuthHeading(stringResource(R.string.account_delete_cleanup_title))
                        AuthError(stringResource(R.string.account_delete_cleanup_error))
                        Button(onClick = auth::retryAccountCleanup) { Text(stringResource(R.string.retry)) }
                    }
                    AuthStep.Phone -> {
                        AuthHeading(stringResource(R.string.auth_sign_in_title))
                        AuthDescription(stringResource(R.string.auth_phone_instruction))
                        AuthField(
                            label = stringResource(R.string.auth_phone),
                            value = phone,
                            onValueChange = { phone = it },
                            keyboard = KeyboardType.Phone,
                            placeholder = stringResource(R.string.phone_placeholder),
                            buttonText = stringResource(R.string.auth_get_code),
                            valid = normalizePhoneNumber(phone).isNotEmpty(),
                            state = state,
                            onSubmit = { auth.submitPhone(phone) }
                        )
                    }
                    is AuthStep.Code -> {
                        var code by remember { mutableStateOf("") }
                        AuthHeading(stringResource(R.string.auth_code_title))
                        val phone = step.phone
                        AuthDescription(
                            if (state.environment == TdEnvironment.Test || phone.isBlank()) {
                                step.destination
                            } else stringResource(
                                R.string.phone_with_destination, step.destination, phone.trimStart('+')
                            )
                        )
                        if (step.length > 0) {
                            AuthDescription(pluralStringResource(R.plurals.auth_code_length, step.length, step.length))
                        }
                        if (step.instruction.isNotBlank()) AuthDescription(step.instruction)
                        AuthField(
                            label = stringResource(R.string.auth_code),
                            value = code,
                            onValueChange = { text ->
                                code = if (step.numeric) text.filter { it in '0'..'9' } else text
                            },
                            keyboard = if (step.numeric) KeyboardType.Number else KeyboardType.Text,
                            buttonText = stringResource(R.string.continue_action),
                            valid = code.isNotBlank() && (step.length == 0 || code.length == step.length),
                            state = state,
                            onSubmit = { auth.submitCode(code.trim()) }
                        )
                    }
                    is AuthStep.Password -> {
                        var password by remember { mutableStateOf("") }
                        AuthHeading(stringResource(R.string.auth_password_title))
                        AuthDescription(stringResource(R.string.auth_password_instruction))
                        if (step.hint.isNotBlank()) AuthDescription(stringResource(R.string.auth_password_hint, step.hint))
                        AuthField(
                            label = stringResource(R.string.auth_password),
                            value = password,
                            onValueChange = { password = it },
                            keyboard = KeyboardType.Password,
                            transformation = PasswordVisualTransformation(),
                            buttonText = stringResource(R.string.auth_sign_in),
                            valid = password.isNotEmpty(),
                            state = state,
                            onSubmit = { auth.submitPassword(password) }
                        )
                    }
                    is AuthStep.Registration -> AuthRegistration(step, state, auth::register)
                    is AuthStep.Unsupported -> {
                        AuthHeading(stringResource(R.string.auth_verification_required))
                        AuthDescription(step.message)
                        state.error?.let { AuthError(it) }
                    }
                    AuthStep.Ready -> Unit
                }
            }
            if (step == AuthStep.Phone || step == AuthStep.MissingCredentials) {
                TextButton(onClick = auth::tryDemo, enabled = !state.busy) {
                    Text(stringResource(R.string.demo_try))
                }
            }
            if (state.environment == TdEnvironment.Demo && step == AuthStep.Starting && state.error != null) {
                TextButton(onClick = auth::logout) { Text(stringResource(R.string.demo_log_out)) }
            }
            if (onCancel != null) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.accounts_cancel_login)) }
            }
            if (state.canUseRegularServers) {
                AuthDescription(stringResource(R.string.auth_test_servers))
                TextButton(onClick = {
                    phone = ""
                    auth.useRegularServers()
                }, enabled = !state.busy) {
                    Text(stringResource(R.string.auth_use_regular_servers))
                }
            }
        }
    }
}

@Composable
private fun AuthRegistration(
    step: AuthStep.Registration,
    state: AuthState,
    onRegister: (String, String) -> Unit
) {
    var firstName by rememberSaveable { mutableStateOf("") }
    var lastName by rememberSaveable { mutableStateOf("") }
    AuthHeading(stringResource(R.string.auth_sign_up))
    OutlinedTextField(
        value = firstName,
        onValueChange = { firstName = it },
        modifier = Modifier.fillMaxWidth(),
        enabled = !state.busy,
        singleLine = true,
        label = { Text(stringResource(R.string.auth_first_name)) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
    )
    OutlinedTextField(
        value = lastName,
        onValueChange = { lastName = it },
        modifier = Modifier.fillMaxWidth(),
        enabled = !state.busy,
        singleLine = true,
        label = { Text(stringResource(R.string.auth_last_name_optional)) }
    )
    if (step.terms.isNotBlank()) {
        Text(stringResource(R.string.auth_terms_of_service), style = MaterialTheme.typography.titleSmall)
        AuthDescription(step.terms)
    }
    if (step.minAge > 0) AuthDescription(stringResource(R.string.auth_minimum_age, step.minAge))
    AuthSubmit(state, firstName.isNotBlank(), stringResource(R.string.auth_sign_up)) {
        onRegister(firstName, lastName)
    }
}

@Composable
private fun AuthHeading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
}

@Composable
private fun AuthDescription(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun AuthError(message: String) {
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun AuthField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboard: KeyboardType,
    buttonText: String,
    valid: Boolean,
    state: AuthState,
    onSubmit: () -> Unit,
    placeholder: String? = null,
    transformation: VisualTransformation = VisualTransformation.None
) {
    val canSubmit = valid && !state.busy
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        enabled = !state.busy,
        singleLine = true,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        visualTransformation = transformation,
        isError = state.error != null,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (canSubmit) onSubmit() })
    )
    AuthSubmit(state, valid, buttonText, onSubmit)
}

@Composable
private fun AuthSubmit(state: AuthState, valid: Boolean, buttonText: String, onSubmit: () -> Unit) {
    state.error?.let { AuthError(it) }
    Button(onClick = onSubmit, enabled = valid && !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        if (state.busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.dp
            )
        } else {
            Text(buttonText)
        }
    }
}
