package dev.tgclient.profile

import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.auth.codeStep
import dev.tgclient.files.FileRepository
import dev.tgclient.newchat.PublicLinkState
import dev.tgclient.newchat.linkName
import dev.tgclient.settings.ConfirmDialog
import dev.tgclient.settings.PageButton
import dev.tgclient.settings.PageChoice
import dev.tgclient.settings.PageField
import dev.tgclient.settings.PageNote
import dev.tgclient.settings.PageRow
import dev.tgclient.settings.SettingsSubpage
import dev.tgclient.settings.pageNote
import dev.tgclient.settings.rememberPageActions
import dev.tgclient.settings.rememberRemote
import dev.tgclient.settings.remote
import dev.tgclient.td.TdException
import dev.tgclient.td.normalizePhoneNumber
import java.time.DateTimeException
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import kotlinx.coroutines.delay
import org.drinkless.tdlib.TdApi

@Composable
private fun ownProfile(repository: ProfileRepository): OwnProfile? {
    val own by repository.ownProfile.collectAsStateWithLifecycle()
    LaunchedEffect(repository) { if (own == null) repository.loadOwnProfile() }
    return own
}

@Composable
internal fun UsernameScreen(repository: ProfileRepository, onBack: () -> Unit) {
    val page = rememberPageActions()
    val profile = ownProfile(repository)
    val current = profile?.user?.usernames?.editableUsername.orEmpty()
    var typed by rememberSaveable { mutableStateOf<String?>(null) }
    var state by remember { mutableStateOf<PublicLinkState?>(null) }
    var removing by remember { mutableStateOf(false) }
    val username = typed ?: current
    val changed = username != current
    LaunchedEffect(username, changed) {
        state = null
        if (!changed || username.isEmpty()) return@LaunchedEffect
        delay(400)
        state = try {
            repository.usernameState(username)
        } catch (_: TdException) {
            PublicLinkState.Unknown
        }
    }
    val save = { name: String ->
        page.run(R.string.profile_save_error) {
            repository.setUsername(name)
            onBack()
        }
    }
    SettingsSubpage(stringResource(R.string.profile_username), onBack, page, actions = {
        TextButton(
            // Only case changed: the check calls the user's own name taken.
            enabled = changed && username.isNotEmpty() &&
                (state == PublicLinkState.Free || state == PublicLinkState.Unknown || username.equals(current, ignoreCase = true)),
            onClick = { save(username) }
        ) { Text(stringResource(R.string.profile_save)) }
    }) {
        item("username") {
            val checked = state.takeIf { !username.equals(current, ignoreCase = true) }
            PageField(
                username, { typed = linkName(it) }, stringResource(R.string.profile_username), profile != null && !page.busy,
                KeyboardType.Ascii, error = checked?.message != null, prefix = "@",
                hint = when {
                    !changed || username.isEmpty() -> null
                    checked == null -> stringResource(R.string.new_chat_link_checking)
                    else -> stringResource(checked.message ?: R.string.new_chat_link_free)
                }
            )
        }
        pageNote(R.string.profile_username_hint)
        if (current.isNotEmpty()) item("remove") {
            PageRow(stringResource(R.string.profile_username_remove), destructive = true, enabled = !page.busy) { removing = true }
        }
    }
    if (removing) ConfirmDialog(
        stringResource(R.string.profile_username_remove_question), stringResource(R.string.profile_username_remove),
        onDismiss = { removing = false }
    ) { save("") }
}

@Composable
internal fun PhoneScreen(repository: ProfileRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    val page = rememberPageActions()
    val profile = ownProfile(repository)
    var phone by rememberSaveable { mutableStateOf("") }
    var sent by remember { mutableStateOf<TdApi.AuthenticationCodeInfo?>(null) }
    var code by remember { mutableStateOf("") }
    var wait by remember { mutableIntStateOf(0) }
    LaunchedEffect(sent) {
        wait = sent?.timeout ?: 0
        while (wait > 0) {
            delay(1_000)
            wait--
        }
    }
    val info = sent
    SettingsSubpage(
        stringResource(R.string.profile_phone_number), { if (info != null && !page.busy) sent = null else onBack() }, page
    ) {
        if (info == null) {
            profile?.user?.phoneNumber?.ifBlank { null }?.let { number ->
                item("now") { PageNote(stringResource(R.string.profile_phone_hint, "+$number")) }
            }
            item("phone") {
                PageField(phone, { phone = it }, stringResource(R.string.profile_phone_new), !page.busy, KeyboardType.Phone,
                    hint = "+${stringResource(R.string.phone_placeholder)}")
            }
            item("send") {
                PageButton(stringResource(R.string.auth_get_code), !page.busy && normalizePhoneNumber(phone).isNotEmpty()) {
                    page.run {
                        code = ""
                        sent = repository.requestPhoneChange(normalizePhoneNumber(phone))
                    }
                }
            }
        } else {
            val step = codeStep(context, info)
            item("destination") {
                PageNote(listOf(step.destination, step.instruction).filter { it.isNotBlank() }.joinToString("\n"))
            }
            item("code") {
                PageField(
                    code, { text -> code = if (step.numeric) text.filter { it in '0'..'9' } else text }, stringResource(R.string.auth_code),
                    !page.busy, if (step.numeric) KeyboardType.Number else KeyboardType.Text
                )
            }
            item("check") {
                PageButton(stringResource(R.string.profile_phone_change), !page.busy && code.isNotBlank()) {
                    page.run {
                        repository.confirmPhoneChange(code.trim())
                        onBack()
                    }
                }
            }
            if (info.nextType != null) item("resend") {
                PageRow(
                    stringResource(R.string.code_resend), if (wait > 0) stringResource(R.string.code_resend_wait, wait) else null,
                    enabled = wait == 0 && !page.busy
                ) { page.run { sent = repository.resendPhoneCode() } }
            }
        }
    }
}

/** The date as a birthday, or null when there is no such day or it is still to come. */
internal fun birthdate(day: Int, month: Int, year: Int?, today: LocalDate): TdApi.Birthdate? = try {
    // Without a year the 29th of February is a valid birthday, so a leap year stands in.
    val date = LocalDate.of(year ?: 2000, month, day)
    TdApi.Birthdate(day, month, year ?: 0).takeIf { year == null || !date.isAfter(today) && year > today.year - 150 }
} catch (_: DateTimeException) {
    null
}

@Composable
internal fun BirthdayScreen(repository: ProfileRepository, onBack: () -> Unit) {
    val page = rememberPageActions()
    val profile = ownProfile(repository)
    val locale = LocalConfiguration.current.locales[0]
    val current = profile?.birthdate
    var pickedDay by rememberSaveable { mutableStateOf<Int?>(null) }
    var pickedMonth by rememberSaveable { mutableStateOf<Int?>(null) }
    var typedYear by rememberSaveable { mutableStateOf<String?>(null) }
    val day = pickedDay ?: current?.day
    val month = pickedMonth ?: current?.month
    val year = typedYear ?: current?.year?.takeIf { it > 0 }?.toString().orEmpty()
    val date = if (day == null || month == null) null else birthdate(day, month, year.ifEmpty { null }?.toInt(), LocalDate.now())
    val changed = date != null && (date.day != current?.day || date.month != current.month || date.year != current.year)
    val save = { value: TdApi.Birthdate? ->
        page.run(R.string.profile_save_error) {
            repository.setBirthdate(value)
            onBack()
        }
    }
    SettingsSubpage(stringResource(R.string.profile_birthday), onBack, page, actions = {
        TextButton(enabled = changed, onClick = { save(date) }) { Text(stringResource(R.string.profile_save)) }
    }) {
        val enabled = profile != null && !page.busy
        item("day") {
            PageChoice(stringResource(R.string.profile_birthday_day), day, (1..31).toList(), { it.toString() }, enabled) { pickedDay = it }
        }
        item("month") {
            PageChoice(
                stringResource(R.string.profile_birthday_month), month, (1..12).toList(),
                { Month.of(it).getDisplayName(TextStyle.FULL_STANDALONE, locale) }, enabled
            ) { pickedMonth = it }
        }
        item("year") {
            PageField(
                year, { text -> typedYear = text.filter { it in '0'..'9' }.take(4) }, stringResource(R.string.profile_birthday_year),
                enabled, KeyboardType.Number
            )
        }
        if (day != null && month != null && date == null) pageNote(R.string.profile_birthday_invalid)
        pageNote(R.string.profile_birthday_hint)
        if (current != null) item("remove") {
            PageRow(stringResource(R.string.profile_birthday_remove), destructive = true, enabled = enabled) { save(null) }
        }
    }
}

@Composable
internal fun PersonalChannelScreen(repository: ProfileRepository, files: FileRepository, onBack: () -> Unit) {
    val page = rememberPageActions()
    val profile = ownProfile(repository)
    val channels = rememberRemote(repository) { repository.personalChannels() }
    val save = { channel: ProfileChatRow? ->
        page.run(R.string.profile_save_error) {
            repository.setPersonalChannel(channel)
            onBack()
        }
    }
    SettingsSubpage(stringResource(R.string.profile_personal_channel), onBack, page) {
        pageNote(R.string.profile_channel_hint)
        val current = profile?.channel
        remote(channels) { rows ->
            if (rows.isEmpty()) pageNote(R.string.profile_channel_none)
            items(rows, key = { it.id }) { row ->
                ProfileChatItem(row, files, enabled = !page.busy, selected = row.id == current?.id) {
                    save(row.takeIf { it.id != current?.id })
                }
            }
        }
        if (current != null) item("remove") {
            PageRow(stringResource(R.string.profile_channel_remove), destructive = true, enabled = !page.busy) { save(null) }
        }
    }
}
