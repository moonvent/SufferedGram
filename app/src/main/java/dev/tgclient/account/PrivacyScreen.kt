package dev.tgclient.account

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.ProfileChatRow
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.profile.SearchableProfileChatPicker
import dev.tgclient.profile.pickedChats
import dev.tgclient.profile.rememberChatRows
import dev.tgclient.settings.PageActions
import dev.tgclient.settings.PageChoice
import dev.tgclient.settings.PageRow
import dev.tgclient.settings.PageSwitch
import dev.tgclient.settings.RowDivider
import dev.tgclient.settings.SettingRow
import dev.tgclient.settings.SettingsLabels
import dev.tgclient.settings.SettingsSubpage
import dev.tgclient.settings.pageHeading
import dev.tgclient.settings.pageNote
import dev.tgclient.settings.rememberPageActions
import dev.tgclient.settings.rememberRemote
import dev.tgclient.settings.remote
import dev.tgclient.ui.grouped
import org.drinkless.tdlib.TdApi

internal enum class PrivacySetting(
    @param:StringRes val title: Int, @param:StringRes val question: Int, @param:StringRes val note: Int? = null
) {
    PhoneNumber(R.string.privacy_phone, R.string.privacy_phone_question),
    FindByPhone(R.string.privacy_find_by_phone, R.string.privacy_find_by_phone_question, R.string.privacy_find_by_phone_note),
    LastSeen(R.string.privacy_last_seen, R.string.privacy_last_seen_question, R.string.privacy_last_seen_note),
    Photos(R.string.privacy_photos, R.string.privacy_photos_question),
    Bio(R.string.privacy_bio, R.string.privacy_bio_question),
    Birthday(R.string.privacy_birthday, R.string.privacy_birthday_question),
    ProfileMusic(R.string.privacy_music, R.string.privacy_music_question),
    Forwards(R.string.privacy_forwards, R.string.privacy_forwards_question, R.string.privacy_forwards_note),
    Calls(R.string.privacy_calls, R.string.privacy_calls_question),
    PeerToPeer(R.string.privacy_p2p, R.string.privacy_p2p_question, R.string.privacy_p2p_note),
    Invites(R.string.privacy_invites, R.string.privacy_invites_question),
    VoiceMessages(R.string.privacy_voice, R.string.privacy_voice_question, R.string.privacy_voice_note),
    Gifts(R.string.privacy_gifts, R.string.privacy_gifts_question);

    val audiences: List<PrivacyAudience>
        get() = if (this == FindByPhone) listOf(PrivacyAudience.Everyone, PrivacyAudience.Contacts) else PrivacyAudience.entries

    fun td(): TdApi.UserPrivacySetting = when (this) {
        PhoneNumber -> TdApi.UserPrivacySettingShowPhoneNumber()
        FindByPhone -> TdApi.UserPrivacySettingAllowFindingByPhoneNumber()
        LastSeen -> TdApi.UserPrivacySettingShowStatus()
        Photos -> TdApi.UserPrivacySettingShowProfilePhoto()
        Bio -> TdApi.UserPrivacySettingShowBio()
        Birthday -> TdApi.UserPrivacySettingShowBirthdate()
        ProfileMusic -> TdApi.UserPrivacySettingShowProfileAudio()
        Forwards -> TdApi.UserPrivacySettingShowLinkInForwardedMessages()
        Calls -> TdApi.UserPrivacySettingAllowCalls()
        PeerToPeer -> TdApi.UserPrivacySettingAllowPeerToPeerCalls()
        Invites -> TdApi.UserPrivacySettingAllowChatInvites()
        VoiceMessages -> TdApi.UserPrivacySettingAllowPrivateVoiceAndVideoNoteMessages()
        Gifts -> TdApi.UserPrivacySettingAutosaveGifts()
    }
}

private val PrivacyAudience.label: Int
    get() = when (this) {
        PrivacyAudience.Everyone -> R.string.privacy_everyone
        PrivacyAudience.Contacts -> R.string.privacy_contacts
        PrivacyAudience.Nobody -> R.string.privacy_nobody
    }

@Composable
private fun PrivacyRules.summary(): String {
    val exceptions = listOfNotNull(
        allowed.size.takeIf { it > 0 }?.let { "+${it.grouped()}" }, restricted.size.takeIf { it > 0 }?.let { "−${it.grouped()}" }
    )
    val base = stringResource(audience.label)
    return if (exceptions.isEmpty()) base else "$base (${exceptions.joinToString(", ")})"
}

/** The server deletes an account nobody signs in to for this many days. */
private val accountTtls = listOf(30, 90, 180, 365, 548, 730)

@Composable
internal fun PrivacyScreen(account: AccountControls, profiles: ProfileRepository, files: FileRepository, onBack: () -> Unit) {
    val page = rememberPageActions()
    val privacy = rememberRemote(account) { account.privacy() }
    var opened by remember { mutableStateOf<PrivacySetting?>(null) }
    val state = privacy.value
    val setting = opened
    val rules = setting?.let { state?.rules?.get(it) }
    if (state != null && setting != null && rules != null) {
        PrivacyRulesScreen(setting, rules, page, profiles, files, { opened = null }) { next ->
            page.run {
                account.setPrivacy(setting, next)
                privacy.value = privacy.value?.let { it.copy(rules = it.rules + (setting to next)) }
            }
        }
        return
    }
    SettingsSubpage(stringResource(R.string.privacy_title), onBack, page) {
        remote(privacy) { value ->
            pageHeading(R.string.privacy_who_can)
            for (entry in PrivacySetting.entries) {
                val current = value.rules[entry] ?: continue
                item(entry.name) { PageRow(stringResource(entry.title), current.summary()) { opened = entry } }
            }
            pageHeading(R.string.privacy_messages)
            value.newChats?.let { chats ->
                item("new_chats") { NewChatsChoice(chats, value.canLimitNewChats, page) { next ->
                    page.run {
                        account.setNewChats(next)
                        privacy.value = privacy.value?.copy(newChats = next)
                    }
                } }
                pageNote(R.string.privacy_new_chats_note)
            }
            value.showReadDate?.let { show ->
                item("read_date") {
                    PageSwitch(stringResource(R.string.privacy_read_date), show, !page.busy) { next ->
                        page.run {
                            account.setShowReadDate(next)
                            privacy.value = privacy.value?.copy(showReadDate = next)
                        }
                    }
                }
                pageNote(R.string.privacy_read_date_note)
            }
            value.accountTtl?.let { days ->
                pageHeading(R.string.privacy_account)
                item("ttl") {
                    PageChoice(
                        stringResource(R.string.privacy_account_ttl), days, (accountTtls + days).distinct().sorted(),
                        { daysText(it) }, !page.busy
                    ) { next ->
                        page.run {
                            account.setAccountTtl(next)
                            privacy.value = privacy.value?.copy(accountTtl = next)
                        }
                    }
                }
                pageNote(R.string.privacy_account_ttl_note)
            }
        }
    }
}

@Composable
private fun NewChatsChoice(
    current: TdApi.NewChatPrivacySettings, canLimit: Boolean, page: PageActions, onChange: (TdApi.NewChatPrivacySettings) -> Unit
) {
    val price = current.incomingPaidMessageStarCount
    val title = stringResource(R.string.privacy_new_chats)
    if (price > 0) {
        // A price is set in an official app. Here it is only shown, so that it isn't dropped by accident.
        val stars = pluralStringResource(R.plurals.stars_count, price.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), price.grouped())
        PageRow(title, stringResource(R.string.privacy_new_chats_paid, stars), enabled = false) {}
    } else PageChoice(
        title, current.allowNewChatsFromUnknownUsers, listOf(true, false),
        { stringResource(if (it) R.string.privacy_everyone else R.string.privacy_new_chats_limited) },
        enabled = !page.busy && (canLimit || !current.allowNewChatsFromUnknownUsers)
    ) { onChange(TdApi.NewChatPrivacySettings(it, 0L)) }
}

private enum class ExceptionPicker { Allowed, Restricted }

@Composable
private fun PrivacyRulesScreen(
    setting: PrivacySetting, rules: PrivacyRules, page: PageActions, profiles: ProfileRepository, files: FileRepository,
    onBack: () -> Unit, onChange: (PrivacyRules) -> Unit
) {
    var picking by remember { mutableStateOf<ExceptionPicker?>(null) }
    val rows = rememberChatRows(rules.allowed + rules.restricted, profiles)
    val target = picking
    if (target != null) {
        val current = if (target == ExceptionPicker.Allowed) rules.allowed else rules.restricted
        PickChatsScreen(
            stringResource(if (target == ExceptionPicker.Allowed) R.string.privacy_always else R.string.privacy_never),
            current, profiles, files, load = profiles::peopleAndGroups, onBack = { picking = null }
        ) { ids ->
            picking = null
            onChange(if (target == ExceptionPicker.Allowed) rules.allowing(ids) else rules.restricting(ids))
        }
        return
    }
    SettingsSubpage(stringResource(setting.title), onBack, page) {
        pageHeading(setting.question)
        for (audience in setting.audiences) choiceRow(audience.name, audience.label, rules.audience == audience, !page.busy) {
            onChange(rules.with(audience))
        }
        setting.note?.let { pageNote(it) }
        // Finding by phone number takes no exceptions.
        if (setting != PrivacySetting.FindByPhone) {
            exceptions(ExceptionPicker.Allowed, rules, rows, files, page, { picking = it }, onChange)
            exceptions(ExceptionPicker.Restricted, rules, rows, files, page, { picking = it }, onChange)
            if (rules.audience != PrivacyAudience.Everyone && (setting == PrivacySetting.Invites || rules.premium)) item("premium") {
                PageSwitch(stringResource(R.string.privacy_allow_premium), rules.premium, !page.busy) { onChange(rules.copy(premium = it)) }
            }
            if (setting == PrivacySetting.Gifts || rules.bots != null) item("bots") {
                PageSwitch(
                    stringResource(R.string.privacy_allow_bots), rules.bots ?: (rules.audience == PrivacyAudience.Everyone), !page.busy
                ) { onChange(rules.copy(bots = it)) }
            }
            pageNote(R.string.privacy_exceptions_note)
        }
    }
}

private fun LazyListScope.exceptions(
    kind: ExceptionPicker, rules: PrivacyRules, rows: Map<Long, ProfileChatRow?>, files: FileRepository, page: PageActions,
    onAdd: (ExceptionPicker) -> Unit, onChange: (PrivacyRules) -> Unit
) {
    val always = kind == ExceptionPicker.Allowed
    val ids = if (always) rules.allowed else rules.restricted
    // Letting somebody in means nothing where everybody is let in, and the other way round.
    if (ids.isEmpty() && rules.audience == (if (always) PrivacyAudience.Everyone else PrivacyAudience.Nobody)) return
    pickedChats(
        if (always) R.string.privacy_always else R.string.privacy_never,
        if (always) R.string.privacy_always_add else R.string.privacy_never_add,
        R.string.privacy_exception_remove, ids, rows, files, !page.busy, onAdd = { onAdd(kind) },
        onRemove = { onChange(if (always) rules.allowing(ids - it) else rules.restricting(ids - it)) }
    )
}

internal fun LazyListScope.choiceRow(key: String, @StringRes title: Int, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) =
    item("choice:$key") { ChoiceRow(stringResource(title), selected, enabled, onSelect) }

@Composable
internal fun ChoiceRow(title: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    SettingRow(
        SettingsLabels(AnnotatedString(title), null),
        Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton) { if (!selected) onSelect() },
        trailing = { RadioButton(selected, onClick = null, enabled = enabled) }
    )
    RowDivider()
}

/** Chooses any number of chats, starting from [current]; what was there keeps its order. */
@Composable
internal fun PickChatsScreen(
    title: String, current: List<Long>, profiles: ProfileRepository, files: FileRepository,
    load: suspend (String) -> List<ProfileChatRow>, onBack: () -> Unit, onDone: (List<Long>) -> Unit
) {
    var chosen by remember { mutableStateOf(current.toSet()) }
    BackHandler(onBack = onBack)
    SearchableProfileChatPicker(
        title = title, repository = profiles, files = files, sending = false, onBack = onBack,
        onTarget = { row -> chosen = if (row.id in chosen) chosen - row.id else chosen + row.id },
        header = {}, selected = chosen, load = load,
        topBarActions = {
            TextButton(onClick = { onDone(current.filter { it in chosen } + chosen.filter { it !in current }) }) {
                Text(stringResource(R.string.folder_chats_done))
            }
        }
    )
}

@Composable
internal fun daysText(days: Int): String = when {
    days % 365 == 0 -> pluralStringResource(R.plurals.period_years, days / 365, days / 365)
    days >= 28 -> (days / 30f).let { Math.round(it) }.let { pluralStringResource(R.plurals.period_months, it, it) }
    days % 7 == 0 -> pluralStringResource(R.plurals.period_weeks, days / 7, days / 7)
    else -> pluralStringResource(R.plurals.period_days, days, days)
}
