package dev.tgclient.auth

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
                        AuthHeading("Нет ключей Telegram API")
                        AuthDescription("Добавьте TG_API_ID и TG_API_HASH в secrets.properties и пересоберите приложение.")
                    }
                    AuthStep.Starting -> {
                        AuthHeading("Подключение")
                        if (state.error == null) CircularProgressIndicator(Modifier.size(24.dp))
                        else AuthError(state.error)
                    }
                    AuthStep.SigningOut -> {
                        AuthHeading("Выход из аккаунта")
                        CircularProgressIndicator(Modifier.size(24.dp))
                    }
                    AuthStep.Phone -> {
                        var phone by rememberSaveable { mutableStateOf("") }
                        AuthHeading("Вход")
                        AuthDescription("Введите номер телефона в международном формате.")
                        AuthField(
                            label = "Номер телефона",
                            value = phone,
                            onValueChange = { phone = it.filter { char -> char in '0'..'9' } },
                            keyboard = KeyboardType.Phone,
                            prefix = { Text("+") },
                            buttonText = "Получить код",
                            valid = phone.isNotEmpty(),
                            state = state,
                            onSubmit = { auth.submitPhone(phone) }
                        )
                    }
                    is AuthStep.Code -> {
                        var code by remember { mutableStateOf("") }
                        AuthHeading("Код подтверждения")
                        val phone = step.phone.takeIf { it.isNotBlank() }
                            ?.let { " · +${it.removePrefix("+")}" }.orEmpty()
                        AuthDescription(step.destination + phone)
                        if (step.length > 0) AuthDescription("Длина кода: ${step.length}")
                        if (step.instruction.isNotBlank()) AuthDescription(step.instruction)
                        AuthField(
                            label = "Код",
                            value = code,
                            onValueChange = { text ->
                                code = if (step.numeric) text.filter { it in '0'..'9' } else text
                            },
                            keyboard = if (step.numeric) KeyboardType.Number else KeyboardType.Text,
                            buttonText = "Продолжить",
                            valid = code.isNotBlank() && (step.length == 0 || code.length == step.length),
                            state = state,
                            onSubmit = { auth.submitCode(code.trim()) }
                        )
                    }
                    is AuthStep.Password -> {
                        var password by remember { mutableStateOf("") }
                        AuthHeading("Двухэтапная аутентификация")
                        AuthDescription("Введите облачный пароль Telegram.")
                        if (step.hint.isNotBlank()) AuthDescription("Подсказка: ${step.hint}")
                        AuthField(
                            label = "Пароль",
                            value = password,
                            onValueChange = { password = it },
                            keyboard = KeyboardType.Password,
                            transformation = PasswordVisualTransformation(),
                            buttonText = "Войти",
                            valid = password.isNotEmpty(),
                            state = state,
                            onSubmit = { auth.submitPassword(password) }
                        )
                    }
                    is AuthStep.Unsupported -> {
                        AuthHeading("Требуется дополнительная проверка")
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
    Text(text, style = MaterialTheme.typography.headlineMedium)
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
    prefix: @Composable (() -> Unit)? = null,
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
        prefix = prefix,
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
