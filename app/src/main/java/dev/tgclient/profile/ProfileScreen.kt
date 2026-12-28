package dev.tgclient.profile

import dev.tgclient.calls.CallsFeature
import dev.tgclient.ui.grouped
import androidx.compose.ui.semantics.heading
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.account.AccountPage
import dev.tgclient.account.ProfileFieldScreen
import dev.tgclient.ui.ClockFormat
import dev.tgclient.ui.GeoPoint
import dev.tgclient.ui.openInMaps
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.singleLine
import dev.tgclient.files.FileRepository
import dev.tgclient.messages.LocalMessageTagSearch
import dev.tgclient.messages.MessageMention
import dev.tgclient.messages.browserUrl
import dev.tgclient.messages.formatMessageText
import dev.tgclient.messages.withMessageTagLinks
import dev.tgclient.td.TdException
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal data class ProfileDestination(
    val session: ProfileSession,
    val title: String,
    val onSearchTag: ((String) -> Unit)?,
    /** Opened by a mention or a list of people, not from its own chat. */
    val outsideChat: Boolean = false,
    /** The own profile as other people see it, not as Saved Messages. */
    val ownPerson: Boolean = false,
    /** Opens with the QR code. */
    val qr: Boolean = false,
    /** Shows all media of the chat that this profile was opened from. */
    val onOpenMedia: (() -> Unit)? = null,
    val onOpenChat: (Long) -> Unit
)
internal val LocalProfileRepository = staticCompositionLocalOf<ProfileRepository> { error("Profile repository missing") }
internal val LocalOpenProfile = staticCompositionLocalOf<(ProfileDestination) -> Unit> { error("Profile navigation missing") }

private enum class ProfilePage { Overview, Photos, CommonGroups, ShareContact, Edit, Qr }

@Composable
internal fun ProfileScreen(destination: ProfileDestination, files: FileRepository, onClose: () -> Unit) {
    val profile = destination.session
    val state by profile.state.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(if (destination.qr) ProfilePage.Qr else ProfilePage.Overview) }
    var field by rememberSaveable { mutableStateOf<AccountPage?>(null) }
    val back = {
        when {
            field != null -> field = null
            page == ProfilePage.Overview || page == ProfilePage.Qr && destination.qr -> onClose()
            else -> page = ProfilePage.Overview
        }
    }
    val myId by profile.repository.actions.myId.collectAsStateWithLifecycle()
    val own = myId != 0L && profile.chatId == myId
    val saved = own && !destination.ownPerson
    val title = if (saved) stringResource(R.string.saved_messages)
        else singleLine((if (own) state.user?.displayName() else state.chat?.title) ?: destination.title).ifBlank { stringResource(R.string.untitled_chat) }
    var retry by remember { mutableIntStateOf(0) }
    // The chat screen keeps the session of its own chat up to date.
    if (destination.outsideChat) LaunchedEffect(profile) { profile.watch() }
    LaunchedEffect(profile, state.chat?.type, retry) { profile.loadDetails() }
    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        BackHandler(onBack = back)
        when (page) {
            ProfilePage.Overview -> CompositionLocalProvider(LocalMessageTagSearch provides destination.onSearchTag) {
                ProfileOverview(
                    profile = profile,
                    state = state,
                    title = title,
                    own = own,
                    saved = saved,
                    files = files,
                    onBack = back,
                    onPhotos = { page = ProfilePage.Photos },
                    onCommonGroups = { page = ProfilePage.CommonGroups },
                    onShareContact = { page = ProfilePage.ShareContact },
                    onMessage = { destination.onOpenChat(profile.chatId) }.takeIf { destination.outsideChat },
                    onOpenMedia = destination.onOpenMedia,
                    onOpenChat = destination.onOpenChat,
                    onEdit = { page = ProfilePage.Edit },
                    onQr = { page = ProfilePage.Qr },
                    onRetry = { retry++ }
                )
            }
            ProfilePage.Edit -> {
                // What was typed in the form survives a look at one of its pages.
                val form = rememberSaveableStateHolder()
                val open = field
                if (open == null) form.SaveableStateProvider("form") {
                    EditProfileScreen(profile.repository, files, onOpen = { field = it }, onBack = back)
                } else ProfileFieldScreen(open, profile.repository, files, back)
            }
            ProfilePage.Qr -> {
                val context = LocalContext.current
                val name = if (own) state.user?.displayName() ?: title else title
                val avatar = remember(state.chat?.photo, state.user?.profilePhoto, name) {
                    state.avatar(context, profile.chatId, name, saved = false)
                }
                // Until the user is known, it is not known either whether there is a username.
                val username = state.user?.usernames?.activeUsernames?.firstOrNull() ?: state.username
                if (state.user != null || !own) ProfileQrScreen(
                    name, avatar, username, files, profile.repository::ownLink, back
                )
            }
            ProfilePage.Photos -> ProfilePhotos(profile, state, files, back)
            ProfilePage.CommonGroups -> state.user?.let {
                CommonGroups(profile.repository, it.id, files, back, destination.onOpenChat)
            }
            ProfilePage.ShareContact -> state.user?.let {
                ShareContactPicker(profile.repository, it, files, back)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileOverview(
    profile: ProfileSession,
    state: ProfileState,
    title: String,
    own: Boolean,
    saved: Boolean,
    files: FileRepository,
    onBack: () -> Unit,
    onPhotos: () -> Unit,
    onCommonGroups: () -> Unit,
    onShareContact: () -> Unit,
    onMessage: (() -> Unit)?,
    onOpenMedia: (() -> Unit)?,
    onOpenChat: (Long) -> Unit,
    onEdit: () -> Unit,
    onQr: () -> Unit,
    onRetry: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val scopes by profile.repository.notificationScopes.collectAsStateWithLifecycle()
    val avatar = remember(state.chat?.photo, state.user?.profilePhoto, title, saved) {
        state.avatar(context, profile.chatId, title, saved)
    }
    val user = state.user
    val myId by profile.repository.actions.myId.collectAsStateWithLifecycle()
    val info = state.userInfo
    val usernames = user?.usernames?.activeUsernames.orEmpty()
    val link = usernames.firstOrNull()?.let(::profileLink)
    val canShareContact = user != null && (!user.phoneNumber.isNullOrBlank() || link != null)
    val copy: (String, String) -> Unit = { label, value ->
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, value))) }
    }

    val openMention: (MessageMention) -> Unit = remember(profile, onOpenChat, scope, context) {
        { mention ->
            scope.launch {
                val chatId = profile.repository.mentionChat(mention)
                if (chatId != null) onOpenChat(chatId)
                else Toast.makeText(context, R.string.profile_mention_error, Toast.LENGTH_SHORT).show()
            }
        }
    }

    Scaffold(topBar = {
        ProfileTopBar(stringResource(R.string.profile_title), onBack) {
            CallsFeature.ProfileAction(user, myId, onBack)
            if (own || link != null || state.username != null) IconButton(onClick = onQr) {
                Icon(painterResource(R.drawable.ic_qr), stringResource(R.string.profile_qr))
            }
            if (own) IconButton(onClick = onEdit) {
                Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.profile_edit))
            }
            val chat = state.chat
            if (chat?.userId != null && user != null && myId != 0L && user.id != myId &&
                user.type !is TdApi.UserTypeDeleted && user.type !is TdApi.UserTypeUnknown
            ) {
                ProfileModerationActions(profile, chat, user, title)
            }
        }
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val photoExists = state.chat?.photo != null || state.user?.profilePhoto != null || state.fullPhoto != null
                Box(
                    if (photoExists) Modifier.clickable(
                        onClickLabel = stringResource(R.string.profile_photo_open), onClick = onPhotos
                    ) else Modifier
                ) { Avatar(avatar, files, 116.dp) }
                ProfileTitle(title, state.muted(scopes), large = true)
                profileStatus(profile, state)?.let {
                    Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    if (onMessage != null) Button(onClick = onMessage) {
                        Text(stringResource(if (own) R.string.saved_messages else R.string.message_compose))
                    }
                    if (state.chat != null && (saved || !own)) {
                        ProfileMuteButton(profile, state.muted(scopes), state.muteBusy)
                    }
                    if (link != null) TextButton(onClick = { shareLink(context, link) }) {
                        Text(stringResource(R.string.profile_share_link))
                    }
                    if (onOpenMedia != null) TextButton(onClick = onOpenMedia) { Text(stringResource(R.string.chat_media_profile)) }
                }
                if (state.muteError) Text(stringResource(R.string.profile_mute_error), color = MaterialTheme.colorScheme.error)
            }

            if (user != null && user.id != myId && user.type is TdApi.UserTypeRegular) {
                val events = observedEvents(user.id)
                val formatTime = observedTimeFormatter()
                ProfileRow(R.drawable.ic_archive_activity, label = null) {
                    Text(stringResource(R.string.archive_observed_activity), style = MaterialTheme.typography.titleSmall)
                    if (events.isEmpty()) {
                        Text(stringResource(R.string.archive_no_activity), style = MaterialTheme.typography.bodyMedium)
                    }
                    for (event in events) {
                        Text(
                            stringResource(R.string.archive_activity_entry, formatTime(event.time), event.label()),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            val phone = user?.phoneNumber?.takeIf { it.isNotBlank() }
            if (phone != null) PhoneRow(phone, copy)
            for (username in usernames) {
                val label = stringResource(R.string.profile_username)
                val display = stringResource(R.string.profile_username_value, username)
                ProfileRow(
                    R.drawable.ic_profile_person, label,
                    Modifier.combinedClickable(
                        onClickLabel = stringResource(R.string.profile_copy),
                        onLongClickLabel = stringResource(R.string.profile_share_link),
                        onClick = { copy(label, display) },
                        onLongClick = { shareLink(context, profileLink(username)) }
                    )
                ) { Text(display, color = MaterialTheme.colorScheme.primary) }
            }
            if (!info?.bio?.text.isNullOrBlank()) {
                val label = stringResource(R.string.profile_bio)
                ProfileRow(R.drawable.ic_profile_info, label) {
                    ProfileDescription(info.bio, openMention) { copy(label, info.bio.text) }
                }
            }
            info?.birthdate?.let { birthdate ->
                ProfileRow(R.drawable.ic_profile_calendar, stringResource(R.string.profile_birthdate)) {
                    Text(remember(birthdate, context.resources.configuration.locales[0]) {
                        birthdateText(birthdate, context.resources.configuration.locales[0])
                    })
                }
            }
            info?.personalChatId?.takeIf { it != 0L }?.let { id ->
                val row = rememberChatRow(profile.repository, id)
                ProfileRow(
                    R.drawable.ic_profile_channel, null, Modifier.clickable { onOpenChat(id) }
                ) { Text(row?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.profile_personal_channel)) }
            }
            info?.businessInfo?.location?.let { location ->
                val latLong = location.location?.let { "${it.latitude},${it.longitude}" }
                val address = location.address.takeUnless { it.isNullOrBlank() } ?: latLong
                address?.let {
                    val point = location.location?.let { GeoPoint(it.latitude, it.longitude) }
                    ProfileRow(
                        R.drawable.ic_profile_place, stringResource(R.string.profile_business_location),
                        if (point == null) Modifier else Modifier.clickable(onClickLabel = stringResource(R.string.rich_open_map)) {
                            context.openInMaps(point, address)
                        }
                    ) {
                        Text(address)
                    }
                }
            }
            info?.businessInfo?.openingHours?.let { BusinessHours(it) }
            info?.groupInCommonCount?.takeIf { it > 0 }?.let { count ->
                ProfileRow(R.drawable.ic_profile_groups, null, Modifier.clickable(onClick = onCommonGroups)) {
                    Text(pluralStringResource(R.plurals.profile_common_groups, count, count.grouped()))
                }
            }
            if (state.chat?.userId != null && user?.type !is TdApi.UserTypeDeleted) {
                TextButton(onClick = onShareContact, enabled = canShareContact, modifier = Modifier.padding(start = 16.dp)) {
                    Text(stringResource(R.string.profile_share_contact))
                }
            }

            state.description?.takeIf { it.isNotBlank() }?.let { description ->
                val label = stringResource(R.string.profile_description)
                val parsed by produceState<TdApi.FormattedText?>(null, profile.repository, description) {
                    value = profile.repository.parseDescription(description)
                }
                val formatted = parsed?.takeIf { it.text == description } ?: remember(description) {
                    TdApi.FormattedText(description, emptyArray())
                }
                ProfileRow(R.drawable.ic_profile_info, label) {
                    ProfileDescription(formatted, openMention) { copy(label, description) }
                }
            }
            val groupLink = state.username?.let(::profileLink) ?: state.invite
            val url = groupLink?.let(::browserUrl)
            if (groupLink != null && url != null) {
                val label = stringResource(if (state.username != null) R.string.profile_public_link else R.string.profile_invite_link)
                ProfileRow(R.drawable.ic_profile_link, label, Modifier.clickable { uriHandler.openUri(url) }) {
                    Text(groupLink, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (state.detailsError) {
                Text(stringResource(R.string.profile_load_error), Modifier.padding(horizontal = 20.dp),
                    color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onRetry, modifier = Modifier.padding(start = 12.dp)) { Text(stringResource(R.string.retry)) }
            }
        }
    }
}

@Composable
private fun rememberChatRow(repository: ProfileRepository, id: Long): ProfileChatRow? {
    var row by remember(repository, id) { mutableStateOf<ProfileChatRow?>(null) }
    LaunchedEffect(repository, id) { row = repository.chatRows(longArrayOf(id)).firstOrNull() }
    return row
}

@Composable
private fun PhoneRow(phone: String, copy: (String, String) -> Unit) {
    var revealed by remember(phone) { mutableStateOf(false) }
    val label = stringResource(R.string.profile_phone)
    val number = stringResource(R.string.profile_phone_value, phone.removePrefix("+"))
    val reveal = stringResource(R.string.profile_reveal_phone)
    ProfileRow(
        R.drawable.ic_profile_phone, label,
        Modifier.combinedClickable(
            onClickLabel = if (revealed) null else reveal,
            onLongClickLabel = stringResource(R.string.profile_copy),
            onClick = { revealed = !revealed },
            onLongClick = { copy(label, number) }
        )
    ) {
        Text(if (revealed) number else reveal, color = if (revealed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ProfileDescription(
    description: TdApi.FormattedText,
    openMention: (MessageMention) -> Unit,
    onCopy: () -> Unit
) {
    var revealed by remember(description) { mutableStateOf(emptySet<Int>()) }
    val mask = stringResource(R.string.message_spoiler_mask).first()
    val blocks = remember(description, mask, revealed, openMention) {
        formatMessageText(description, mask, revealed, reveal = { revealed = revealed + it }, openMention = openMention)
    }
    val copy by rememberUpdatedState(onCopy)
    val copyLabel = stringResource(R.string.profile_copy)
    Column(
        Modifier.semantics { onLongClick(copyLabel) { copy(); true } }
            .pointerInput(Unit) {
                awaitEachGesture {
                    // Inline links also receive short taps. A long press consumes the release before they see it.
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val finished = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        waitForUpOrCancellation(PointerEventPass.Initial)
                        true
                    }
                    if (finished == null) {
                        copy()
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    }
                }
            }
    ) {
        for (block in blocks) Text(block.text.withMessageTagLinks())
    }
}

@Composable
private fun BusinessHours(hours: TdApi.BusinessOpeningHours) {
    val locale = LocalContext.current.resources.configuration.locales[0]
    val clock = remember(locale) { ClockFormat.timeFormatter(locale) }
    ProfileRow(R.drawable.ic_clock, stringResource(R.string.profile_business_hours)) {
        for (interval in hours.openingHours.orEmpty()) {
            val start = interval.startMinute
            val end = interval.endMinute
            val startDay = DayOfWeek.of(start / 1440 % 7 + 1).getDisplayName(TextStyle.SHORT, locale)
            val endDay = DayOfWeek.of(end / 1440 % 7 + 1).getDisplayName(TextStyle.SHORT, locale)
            val startTime = LocalTime.ofSecondOfDay(start % 1440 * 60L).format(clock)
            val endTime = LocalTime.ofSecondOfDay(end % 1440 * 60L).format(clock)
            val startText = stringResource(R.string.profile_day_time, startDay, startTime)
            val endText = if (start / 1440 == end / 1440) endTime else stringResource(R.string.profile_day_time, endDay, endTime)
            Text(stringResource(R.string.profile_hour_range, startText, endText))
        }
        hours.timeZoneId?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ProfileRow(@DrawableRes icon: Int, label: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            content()
            if (label != null) Text(
                label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileTopBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = { Text(title, Modifier.semantics { heading() }) },
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
        },
        actions = actions
    )
}

internal fun shareLink(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.profile_share_link)))
}

internal fun showShareResult(context: Context) {
    Toast.makeText(context, R.string.profile_share_sent, Toast.LENGTH_SHORT).show()
}
