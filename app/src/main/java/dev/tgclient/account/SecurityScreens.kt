package dev.tgclient.account

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.profile.SearchableProfileChatPicker
import dev.tgclient.profile.pickedChats
import dev.tgclient.profile.rememberChatRows
import dev.tgclient.settings.ConfirmDialog
import dev.tgclient.settings.PageActions
import dev.tgclient.settings.PageButton
import dev.tgclient.settings.PageField
import dev.tgclient.settings.PageNote
import dev.tgclient.settings.PageRow
import dev.tgclient.settings.SettingsSubpage
import dev.tgclient.settings.pageNote
import dev.tgclient.settings.rememberPageActions
import dev.tgclient.settings.rememberRemote
import dev.tgclient.settings.remote
import dev.tgclient.ui.ClockFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.drinkless.tdlib.TdApi

private enum class PasswordForm(val title: Int) {
    Set(R.string.password_set), Change(R.string.password_change), Email(R.string.password_email),
    TurnOff(R.string.password_turn_off), Recover(R.string.password_recover)
}

private enum class PasswordQuestion { NoEmail, Reset }

/** The password asked for after the login code. Passwords stay in this page's memory only. */
@Composable
internal fun TwoStepScreen(account: AccountControls, onBack: () -> Unit) {
    val page = rememberPageActions()
    val password = rememberRemote(account) { account.password() }
    var form by remember { mutableStateOf<PasswordForm?>(null) }
    var recovery by remember { mutableStateOf<TdApi.EmailAddressAuthenticationCodeInfo?>(null) }
    var asking by remember { mutableStateOf<PasswordQuestion?>(null) }
    // A form starts empty every time it is opened.
    var old by remember(form) { mutableStateOf("") }
    var new by remember(form) { mutableStateOf("") }
    var repeated by remember(form) { mutableStateOf("") }
    var hint by remember(form) { mutableStateOf("") }
    var email by remember(form) { mutableStateOf("") }
    var code by remember(form) { mutableStateOf("") }
    val state = password.value
    val submit = { kind: PasswordForm ->
        page.run {
            password.value = when (kind) {
                PasswordForm.Set -> account.setPassword("", new, hint.trim(), email.trim().ifEmpty { null })
                PasswordForm.Change -> account.setPassword(old, new, hint.trim(), null)
                PasswordForm.Email -> account.setRecoveryEmail(old, email.trim())
                PasswordForm.TurnOff -> account.setPassword(old, "", "", null)
                PasswordForm.Recover -> account.recoverPassword(code.trim(), new, hint.trim())
            }
            form = null
        }
    }
    val current = form
    SettingsSubpage(
        stringResource(current?.title ?: R.string.password_title), { if (current == null) onBack() else if (!page.busy) form = null }, page
    ) {
        if (current != null && state != null) {
            val creating = current == PasswordForm.Set || current == PasswordForm.Change || current == PasswordForm.Recover
            if (current == PasswordForm.Recover) {
                item("sent") { PageNote(stringResource(R.string.password_recover_sent, recovery?.emailAddressPattern.orEmpty())) }
                item("code") { PageField(code, { code = it }, stringResource(R.string.auth_code), !page.busy, KeyboardType.Number) }
            }
            if (current == PasswordForm.Change || current == PasswordForm.Email || current == PasswordForm.TurnOff) item("old") {
                PageField(
                    old, { old = it }, stringResource(R.string.password_current), !page.busy, KeyboardType.Password,
                    hint = state.passwordHint?.ifEmpty { null }?.let { stringResource(R.string.password_hint_is, it) }
                )
            }
            val differs = repeated.isNotEmpty() && repeated != new
            val hintTells = hint.isNotBlank() && hint.trim() == new
            if (creating) {
                item("new") { PageField(new, { new = it }, stringResource(R.string.password_new), !page.busy, KeyboardType.Password) }
                item("repeat") {
                    PageField(
                        repeated, { repeated = it }, stringResource(R.string.password_repeat), !page.busy, KeyboardType.Password,
                        error = differs, hint = if (differs) stringResource(R.string.password_differs) else null
                    )
                }
                item("hint") {
                    PageField(
                        hint, { hint = it }, stringResource(R.string.password_hint), !page.busy, error = hintTells,
                        hint = if (hintTells) stringResource(R.string.password_hint_same) else null
                    )
                }
            }
            if (current == PasswordForm.Set || current == PasswordForm.Email) {
                item("email") { PageField(email, { email = it }, stringResource(R.string.password_email), !page.busy, KeyboardType.Email) }
                pageNote(R.string.password_email_note)
            }
            if (current == PasswordForm.TurnOff && state.hasPassportData) pageNote(R.string.password_passport_note)
            val ready = (!creating || new.isNotEmpty() && repeated == new && !hintTells) &&
                (current != PasswordForm.Recover || code.isNotBlank()) &&
                (current == PasswordForm.Set || current == PasswordForm.Recover || old.isNotEmpty()) &&
                (current != PasswordForm.Email || email.isNotBlank())
            item("submit") {
                PageButton(stringResource(if (current == PasswordForm.TurnOff) R.string.password_turn_off else R.string.profile_save), ready && !page.busy) {
                    if (current == PasswordForm.Set && email.isBlank()) asking = PasswordQuestion.NoEmail else submit(current)
                }
            }
            return@SettingsSubpage
        }
        remote(password) { value ->
            pageNote(if (value.hasPassword) R.string.password_on_note else R.string.password_off_note)
            val pending = value.recoveryEmailAddressCodeInfo
            if (pending != null) emailCode(pending, page, onResend = { password.value = account.resendRecoveryEmail() }) {
                password.value = account.confirmRecoveryEmail(it)
            }
            if (pending != null) item("cancel_email") {
                PageRow(stringResource(R.string.password_email_cancel), destructive = true, enabled = !page.busy) {
                    page.run { password.value = account.cancelRecoveryEmail() }
                }
            }
            if (!value.hasPassword) {
                if (pending == null) item("set") {
                    PageRow(stringResource(R.string.password_set), enabled = !page.busy) { form = PasswordForm.Set }
                }
                return@remote
            }
            item("change") { PageRow(stringResource(R.string.password_change), enabled = !page.busy) { form = PasswordForm.Change } }
            item("email") {
                PageRow(
                    stringResource(R.string.password_email),
                    stringResource(if (value.hasRecoveryEmailAddress) R.string.password_email_set else R.string.profile_not_set), enabled = !page.busy
                ) { form = PasswordForm.Email }
            }
            item("off") { PageRow(stringResource(R.string.password_turn_off), destructive = true, enabled = !page.busy) { form = PasswordForm.TurnOff } }
            val resetAt = value.pendingResetDate
            if (resetAt == 0) item("forgot") {
                PageRow(stringResource(R.string.password_forgot), enabled = !page.busy) {
                    if (value.hasRecoveryEmailAddress) page.run {
                        recovery = account.requestRecovery()
                        form = PasswordForm.Recover
                    } else asking = PasswordQuestion.Reset
                }
            } else {
                val passed = resetAt <= System.currentTimeMillis() / 1_000
                item("reset") {
                    PageRow(
                        stringResource(R.string.password_reset), if (passed) null else stringResource(R.string.password_reset_at, dateTimeText(resetAt)),
                        destructive = true, enabled = passed && !page.busy
                    ) { asking = PasswordQuestion.Reset }
                }
                item("keep") {
                    PageRow(stringResource(R.string.password_reset_cancel), enabled = !page.busy) {
                        page.run {
                            account.cancelReset()
                            password.value = account.password()
                        }
                    }
                }
            }
        }
    }
    when (asking) {
        PasswordQuestion.NoEmail -> ConfirmDialog(
            stringResource(R.string.password_no_email_question), stringResource(R.string.password_no_email), onDismiss = { asking = null }
        ) { submit(PasswordForm.Set) }
        PasswordQuestion.Reset -> ConfirmDialog(
            stringResource(R.string.password_reset_question), stringResource(R.string.password_reset), onDismiss = { asking = null }
        ) {
            page.run {
                val declined = account.resetPassword() is TdApi.ResetPasswordResultDeclined
                password.value = account.password()
                if (declined) page.tell(R.string.password_reset_declined)
            }
        }
        null -> Unit
    }
}

/** A field for the code that was sent to an email address. */
private fun LazyListScope.emailCode(
    info: TdApi.EmailAddressAuthenticationCodeInfo, page: PageActions, onResend: suspend () -> Unit, onCode: suspend (String) -> Unit
) {
    item("email_sent") { PageNote(stringResource(R.string.email_code_sent, info.emailAddressPattern)) }
    item("email_code") {
        var code by remember { mutableStateOf("") }
        PageField(code, { code = it }, stringResource(R.string.auth_code), !page.busy, KeyboardType.Number)
        PageButton(stringResource(R.string.continue_action), code.isNotBlank() && !page.busy) { page.run { onCode(code.trim()) } }
    }
    item("email_resend") {
        PageRow(stringResource(R.string.code_resend), enabled = !page.busy) {
            page.run {
                onResend()
                page.tell(R.string.code_resent)
            }
        }
    }
}

@Composable
internal fun LoginEmailScreen(account: AccountControls, onBack: () -> Unit) {
    val page = rememberPageActions()
    val login = rememberRemote(account) { account.loginEmail() }
    var email by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf<TdApi.EmailAddressAuthenticationCodeInfo?>(null) }
    val info = sent
    SettingsSubpage(stringResource(R.string.login_email_title), { if (info == null) onBack() else if (!page.busy) sent = null }, page) {
        if (info != null) {
            emailCode(info, page, onResend = { sent = account.resendLoginEmail() }) {
                account.confirmLoginEmail(it)
                sent = null
                email = ""
                login.value = account.loginEmail()
                page.tell(R.string.login_email_changed)
            }
            return@SettingsSubpage
        }
        remote(login) { value ->
            pageNote(if (value.available) R.string.login_email_note else R.string.login_email_unavailable)
            if (!value.available) return@remote
            if (value.pattern.isNotEmpty()) item("current") { PageNote(stringResource(R.string.login_email_current, value.pattern)) }
            item("email") { PageField(email, { email = it }, stringResource(R.string.login_email_new), !page.busy, KeyboardType.Email) }
            item("send") {
                PageButton(stringResource(R.string.auth_get_code), email.isNotBlank() && !page.busy) {
                    page.run { sent = account.setLoginEmail(email.trim()) }
                }
            }
        }
    }
}

internal const val DaySeconds = 86_400
private val autoDeleteTimes = listOf(0, DaySeconds, 7 * DaySeconds, 31 * DaySeconds)

@Composable
internal fun AutoDeleteScreen(account: AccountControls, profiles: ProfileRepository, files: FileRepository, onBack: () -> Unit) {
    val page = rememberPageActions()
    val timer = rememberRemote(account) { account.autoDelete() }
    var picking by remember { mutableStateOf(false) }
    var refused by remember { mutableIntStateOf(0) }
    val seconds = timer.value
    if (picking && seconds != null) {
        PickChatsScreen(
            stringResource(R.string.auto_delete_apply), emptyList(), profiles, files, profiles::anyChats, onBack = { picking = false }
        ) { ids ->
            picking = false
            if (ids.isNotEmpty()) page.run {
                refused = account.setAutoDeleteIn(ids, seconds)
                if (refused == 0) page.tell(R.string.auto_delete_applied)
            }
        }
        return
    }
    SettingsSubpage(stringResource(R.string.auto_delete_title), onBack, page) {
        pageNote(R.string.auto_delete_note)
        remote(timer) { value ->
            items((autoDeleteTimes + value).distinct().sorted(), key = { it }) { time ->
                ChoiceRow(
                    if (time == 0) stringResource(R.string.auto_delete_off) else daysText(time / DaySeconds), time == value, !page.busy
                ) {
                    page.run {
                        account.setAutoDelete(time)
                        timer.value = time
                    }
                }
            }
            item("apply") {
                PageRow(stringResource(R.string.auto_delete_apply), stringResource(R.string.auto_delete_apply_hint), enabled = !page.busy) {
                    refused = 0
                    picking = true
                }
            }
            if (refused > 0) item("refused") { PageNote(pluralStringResource(R.plurals.auto_delete_refused, refused, refused)) }
        }
    }
}

@Composable
internal fun BlockedScreen(account: AccountControls, profiles: ProfileRepository, files: FileRepository, onBack: () -> Unit) {
    val page = rememberPageActions()
    val blocked = rememberRemote(account) { account.blocked(0) }
    var picking by remember { mutableStateOf(false) }
    val rows = rememberChatRows(blocked.value?.ids.orEmpty(), profiles)
    if (picking) {
        BackHandler { picking = false }
        SearchableProfileChatPicker(
            stringResource(R.string.blocked_add), profiles, files, sending = false, onBack = { picking = false },
            onTarget = { row ->
                picking = false
                page.run {
                    account.setBlocked(row.id, true)
                    blocked.value = account.blocked(0)
                }
            },
            header = {}, load = { profiles.peopleAndGroups(it, peopleOnly = true) }
        )
        return
    }
    SettingsSubpage(stringResource(R.string.blocked_title), onBack, page) {
        pageNote(R.string.blocked_note)
        remote(blocked) { value ->
            pickedChats(null, R.string.blocked_add, R.string.blocked_remove, value.ids, rows, files, !page.busy, { picking = true }) { id ->
                page.run {
                    account.setBlocked(id, false)
                    // The server's list got shorter by one, so the next part starts one earlier.
                    blocked.value = blocked.value?.let { BlockedPage(it.ids - id, it.total - 1, it.next - 1) }
                }
            }
            if (value.ids.isEmpty()) pageNote(R.string.blocked_none)
            if (value.next < value.total) item("more:${value.next}") {
                LaunchedEffect(Unit) {
                    page.run {
                        val more = account.blocked(value.next)
                        // An empty part means the count was wrong: stop there.
                        blocked.value = BlockedPage(
                            (value.ids + more.ids).distinct(), if (more.ids.isEmpty()) value.next else more.total, more.next
                        )
                    }
                }
                PageNote("…")
            }
        }
    }
}

@Composable
internal fun dateTimeText(seconds: Int): String {
    val locale: Locale = LocalConfiguration.current.locales[0]
    val time = Instant.ofEpochSecond(seconds.toLong()).atZone(ZoneId.systemDefault())
    val date = time.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    return "$date, ${time.format(ClockFormat.timeFormatter(locale))}"
}
