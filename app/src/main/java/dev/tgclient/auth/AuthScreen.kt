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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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

@Composable
fun AuthScreen(state: AuthState, auth: AuthRepository) {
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
                    }
                    AuthStep.Starting -> {
                        AuthHeading(stringResource(R.string.auth_connecting))
                        if (state.error == null) CircularProgressIndicator(Modifier.size(24.dp))
                        else AuthError(state.error)
                    }
                    AuthStep.SigningOut -> {
                        AuthHeading(stringResource(R.string.auth_signing_out))
                        CircularProgressIndicator(Modifier.size(24.dp))
                    }
                    AuthStep.Phone -> {
                        var phone by rememberSaveable { mutableStateOf("") }
                        AuthHeading(stringResource(R.string.auth_sign_in_title))
                        AuthDescription(stringResource(R.string.auth_phone_instruction))
                        AuthField(
                            label = stringResource(R.string.auth_phone),
                            value = phone,
                            onValueChange = { phone = it.filter { char -> char in '0'..'9' } },
                            keyboard = KeyboardType.Phone,
                            placeholder = stringResource(R.string.phone_placeholder),
                            buttonText = stringResource(R.string.auth_get_code),
                            valid = phone.isNotEmpty(),
                            state = state,
                            onSubmit = { auth.submitPhone(phone) }
                        )
                    }
                    is AuthStep.Code -> {
                        var code by remember { mutableStateOf("") }
                        AuthHeading(stringResource(R.string.auth_code_title))
                        val phone = step.phone
                        AuthDescription(
                            if (phone.isBlank()) step.destination else stringResource(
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
                    is AuthStep.Unsupported -> {
                        AuthHeading(stringResource(R.string.auth_verification_required))
                        AuthDescription(step.message)
                    }
                    AuthStep.Ready -> Unit
                }
            }
        }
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
    state.error?.let { AuthError(it) }
    Button(onClick = onSubmit, enabled = canSubmit, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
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
