package dev.tgclient.settings

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.profile.ProfileTopBar
import dev.tgclient.td.TdException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Runs one change of a page at a time and tells about a failure in the page's snackbar. */
@Stable
internal class PageActions(private val context: Context, private val scope: CoroutineScope) {
    val snackbar = SnackbarHostState()
    var busy by mutableStateOf(false)
        private set

    fun run(@StringRes error: Int = R.string.settings_change_error, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            val message = try {
                action()
                null
            } catch (failure: TdException) {
                serverErrorText(failure) ?: error
            } finally {
                busy = false
            }
            if (message != null) snackbar.showSnackbar(context.getString(message))
        }
    }

    fun tell(@StringRes message: Int) {
        scope.launch { snackbar.showSnackbar(context.getString(message)) }
    }
}

@Composable
internal fun rememberPageActions(): PageActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) { PageActions(context, scope) }
}

private val serverErrors = listOf(
    "PASSWORD_HASH_INVALID" to R.string.server_error_password,
    "PHONE_CODE_INVALID" to R.string.server_error_code,
    "PHONE_CODE_EMPTY" to R.string.server_error_code,
    "PHONE_CODE_EXPIRED" to R.string.server_error_code_expired,
    "PHONE_NUMBER_INVALID" to R.string.server_error_phone,
    "PHONE_NUMBER_OCCUPIED" to R.string.server_error_phone_taken,
    "PHONE_NUMBER_BANNED" to R.string.server_error_phone_banned,
    "FRESH_CHANGE_PHONE_FORBIDDEN" to R.string.server_error_fresh_session,
    "FRESH_RESET_AUTHORISATION_FORBIDDEN" to R.string.server_error_fresh_session,
    "EMAIL_INVALID" to R.string.server_error_email,
    "EMAIL_NOT_ALLOWED" to R.string.server_error_email,
    "EMAIL_VERIFY_EXPIRED" to R.string.server_error_code_expired,
    "EMAIL_CODE_INVALID" to R.string.server_error_code,
    "CODE_INVALID" to R.string.server_error_code,
    "USERNAME_OCCUPIED" to R.string.new_chat_link_taken,
    "USERNAME_INVALID" to R.string.new_chat_link_invalid,
    "PREMIUM_ACCOUNT_REQUIRED" to R.string.server_error_premium,
    "DIALOG_FILTERS_TOO_MUCH" to R.string.folder_error_too_many
)

/** A plain explanation of the refusals a person can do something about, or null for the rest. */
@StringRes
internal fun serverErrorText(failure: TdException): Int? =
    if (failure.code == 429) R.string.profile_save_wait
    else serverErrors.firstOrNull { (code, _) -> failure.message.contains(code) }?.second

/** Something a page asks the server for: null [value] while it loads or after a failure. */
@Stable
internal class Remote<T : Any> {
    var value by mutableStateOf<T?>(null)
    var failed by mutableStateOf(false)
    var attempt by mutableIntStateOf(0)
        private set

    fun reload() {
        failed = false
        attempt++
    }
}

@Composable
internal fun <T : Any> rememberRemote(vararg keys: Any?, load: suspend () -> T): Remote<T> {
    val remote = remember(*keys) { Remote<T>() }
    LaunchedEffect(remote, remote.attempt) {
        try {
            remote.value = load()
        } catch (_: TdException) {
            remote.failed = true
        }
    }
    return remote
}

/** A page behind a settings row: the top bar with progress, a list of rows and a snackbar. */
@Composable
internal fun SettingsSubpage(
    title: String,
    onBack: () -> Unit,
    page: PageActions,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit
) {
    BackHandler(onBack = onBack)
    Scaffold(
        snackbarHost = { SnackbarHost(page.snackbar) },
        topBar = {
            ProfileTopBar(title, onBack) {
                if (page.busy) CircularProgressIndicator(Modifier.padding(horizontal = 16.dp).size(24.dp), strokeWidth = 2.dp)
                else actions()
            }
        }
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(insets).imePadding(),
            contentPadding = PaddingValues(bottom = 24.dp), content = content
        )
    }
}

/** Shows [content] once the value is there, and until then the progress or a retry. */
internal fun <T : Any> LazyListScope.remote(remote: Remote<T>, content: LazyListScope.(T) -> Unit) {
    val value = remote.value
    if (value != null) content(value)
    else item("loading") {
        Box(Modifier.fillParentMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
            if (remote.failed) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.settings_load_error))
                TextButton(onClick = remote::reload) { Text(stringResource(R.string.retry)) }
            } else CircularProgressIndicator()
        }
    }
}

internal fun LazyListScope.pageHeading(@StringRes title: Int) = item("heading:$title") { PageHeading(stringResource(title)) }

@Composable
internal fun PageHeading(title: String) {
    Text(
        title.uppercase(Locale.getDefault()),
        Modifier.padding(start = 16.dp, top = 24.dp, end = 16.dp, bottom = 8.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold
    )
}

/** An explanation under a group of rows. */
internal fun LazyListScope.pageNote(@StringRes text: Int) = item("note:$text") { PageNote(stringResource(text)) }

@Composable
internal fun PageNote(text: String) {
    Text(
        text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
    )
}

@Composable
internal fun RowDivider() = HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)

@Composable
internal fun PageRow(
    title: String,
    summary: String? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    val labels = SettingsLabels(AnnotatedString(title), summary?.let(::AnnotatedString))
    if (trailing == null) ActionSettingRow(labels, destructive, enabled, onClick)
    else SettingRow(
        labels, Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified, trailing = trailing
    )
    RowDivider()
}

@Composable
internal fun PageSwitch(title: String, checked: Boolean, enabled: Boolean = true, summary: String? = null, onChange: (Boolean) -> Unit) {
    SettingRow(
        SettingsLabels(AnnotatedString(title), summary?.let(::AnnotatedString)),
        Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        trailing = { Switch(checked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {}, enabled = enabled) }
    )
    RowDivider()
}

@Composable
internal fun PageField(
    value: String, onChange: (String) -> Unit, label: String, enabled: Boolean = true, keyboard: KeyboardType = KeyboardType.Text,
    error: Boolean = false, hint: String? = null, prefix: String? = null
) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), enabled = enabled, singleLine = true,
        label = { Text(label) }, isError = error, supportingText = hint?.let { { Text(it) } }, prefix = prefix?.let { { Text(it) } },
        visualTransformation = if (keyboard == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboard, imeAction = ImeAction.Next)
    )
}

@Composable
internal fun PageButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), enabled = enabled) { Text(text) }
}

@Composable
internal fun <T> PageChoice(
    title: String,
    current: T?,
    choices: List<T>,
    label: @Composable (T) -> String,
    enabled: Boolean = true,
    onChange: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        PageRow(
            title, current?.let { label(it) }, enabled = enabled,
            trailing = { Icon(painterResource(R.drawable.ic_down), null) }, onClick = { expanded = true }
        )
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for (choice in choices) DropdownMenuItem(
                text = { Text(label(choice)) },
                trailingIcon = if (choice == current) {
                    { Icon(painterResource(R.drawable.ic_tick), null) }
                } else null,
                modifier = Modifier.semantics { selected = choice == current },
                onClick = {
                    expanded = false
                    if (choice != current) onChange(choice)
                }
            )
        }
    }
}

@Composable
internal fun ConfirmDialog(text: String, confirm: String, destructive: Boolean = true, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(confirm, color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.message_actions_cancel)) } }
    )
}
