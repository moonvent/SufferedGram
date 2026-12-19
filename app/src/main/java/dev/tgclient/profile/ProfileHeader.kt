package dev.tgclient.profile

import dev.tgclient.ui.grouped
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.ui.LocalSemanticColours
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.singleLine
import dev.tgclient.files.FileRepository
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import dev.tgclient.ui.ClockFormat
import java.util.Locale
import kotlinx.coroutines.delay
import org.drinkless.tdlib.TdApi

@Composable
internal fun ChatHeader(
    profile: ProfileSession,
    fallbackTitle: String,
    files: FileRepository,
    onOpenProfile: () -> Unit
) {
    val state by profile.state.collectAsStateWithLifecycle()
    val scopes by profile.repository.notificationScopes.collectAsStateWithLifecycle()
    val action by remember(profile) { profile.repository.actions.text(profile.chatId) }.collectAsStateWithLifecycle()
    val myId by profile.repository.actions.myId.collectAsStateWithLifecycle()
    val saved = myId != 0L && profile.chatId == myId
    val title = if (saved) stringResource(R.string.saved_messages)
        else singleLine(state.chat?.title ?: fallbackTitle).ifBlank { stringResource(R.string.untitled_chat) }
    val context = LocalContext.current
    Row(
        Modifier.clickable(onClickLabel = stringResource(R.string.profile_open), onClick = onOpenProfile)
            .heightIn(min = 48.dp).padding(vertical = 4.dp, horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(remember(state.chat?.photo, state.user?.profilePhoto, title, saved) {
            state.avatar(context, profile.chatId, title, saved)
        }, files, 40.dp)
        Column {
            ProfileTitle(title, state.muted(scopes))
            val status = profileStatus(profile, state)
            val user = state.user
            val observed = if (status != null && user != null && (state.status ?: user.status).isHiddenStatus()) {
                observedEvents(user.id).firstOrNull()
            } else null
            val subtitle = if (observed != null && status != null) {
                val formatTime = observedTimeFormatter()
                stringResource(R.string.archive_active, status, formatTime(observed.time), observed.label())
            } else action ?: status
            val liveAction = action != null && observed == null
            if (subtitle != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!liveAction && subtitle == stringResource(R.string.profile_online)) {
                        val tint = LocalSemanticColours.current.success
                        Canvas(Modifier.size(10.dp)) {
                            drawCircle(tint, radius = 4.dp.toPx(), style = Stroke(1.dp.toPx()))
                            drawCircle(tint, radius = 2.dp.toPx())
                        }
                    }
                    Text(
                        subtitle,
                        Modifier.weight(1f, fill = false),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (liveAction) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (liveAction && !LocalReduceMotion.current) ActivityDots()
                }
            }
        }
    }
}

@Composable
internal fun ProfileTitle(title: String, muted: Boolean, large: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title, Modifier.weight(1f, fill = false).semantics { heading() },
            style = if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
            maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis
        )
        if (muted) Icon(
            painterResource(R.drawable.ic_muted), stringResource(R.string.chat_muted),
            Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun profileStatus(profile: ProfileSession, state: ProfileState): String? {
    val chat = state.chat ?: return null
    if (chat.isChannel || chat.isGroup) {
        val members = state.memberCount ?: return null
        return when {
            chat.isChannel -> pluralStringResource(R.plurals.profile_subscribers, members, members.grouped())
            state.onlineCount > 0 -> pluralStringResource(R.plurals.profile_members_online, members, members.grouped(), state.onlineCount.grouped())
            else -> pluralStringResource(R.plurals.profile_members, members, members.grouped())
        }
    }
    val myId by profile.repository.actions.myId.collectAsStateWithLifecycle()
    val user = state.user ?: return null
    if (chat.userId == myId || user.type is TdApi.UserTypeDeleted) return null
    if (user.type is TdApi.UserTypeBot) return stringResource(R.string.profile_bot)
    val status = state.status ?: user.status
    return when (status) {
        is TdApi.UserStatusOnline -> {
            val online by produceState(true, status.expires) {
                val remaining = status.expires * 1000L - System.currentTimeMillis()
                value = remaining > 0
                if (remaining > 0) delay(remaining)
                value = false
            }
            stringResource(if (online) R.string.profile_online else R.string.profile_recently)
        }
        is TdApi.UserStatusOffline -> offlineStatus(status.wasOnline)
        is TdApi.UserStatusRecently -> stringResource(R.string.profile_recently)
        is TdApi.UserStatusLastWeek -> stringResource(R.string.profile_within_week)
        is TdApi.UserStatusLastMonth -> stringResource(R.string.profile_within_month)
        else -> stringResource(R.string.profile_long_ago)
    }
}

@Composable
private fun offlineStatus(seconds: Int): String {
    if (seconds <= 0) return stringResource(R.string.profile_long_ago)
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(60_000L - Math.floorMod(value, 60_000L))
        }
    }
    val context = LocalContext.current
    val locale = context.resources.configuration.locales[0]
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val seen = remember(seconds, zone) { Instant.ofEpochSecond(seconds.toLong()).atZone(zone) }
    return when (seen.toLocalDate()) {
        today -> stringResource(R.string.profile_seen_today, seen.format(ClockFormat.timeFormatter(locale)))
        today.minusDays(1) -> stringResource(R.string.profile_seen_yesterday, seen.format(ClockFormat.timeFormatter(locale)))
        else -> stringResource(R.string.profile_seen_date, seen.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale)))
    }
}

internal fun birthdateText(birthdate: TdApi.Birthdate, locale: Locale): String {
    val date = LocalDate.of(birthdate.year.takeIf { it > 0 } ?: 2000, birthdate.month, birthdate.day)
    val format = if (birthdate.year == 0) DateTimeFormatter.ofPattern("d MMMM", locale)
    else DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    return date.format(format)
}


@Composable
private fun ActivityDots() {
    val tint = MaterialTheme.colorScheme.primary
    val phase = rememberInfiniteTransition(label = "activity").animateFloat(
        initialValue = 0f, targetValue = 3f,
        animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "dots"
    )
    Canvas(Modifier.padding(start = 3.dp).size(width = 13.dp, height = 12.dp)) {
        for (index in 0..2) {
            drawCircle(
                color = tint, radius = 1.dp.toPx(), alpha = if (phase.value >= index) 1f else 0.25f,
                center = androidx.compose.ui.geometry.Offset(2.dp.toPx() + index * 4.dp.toPx(), center.y + 2.dp.toPx())
            )
        }
    }
}
