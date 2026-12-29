package dev.tgclient.notifications

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.chats.Avatar
import dev.tgclient.chats.ChatAvatar
import dev.tgclient.files.FileRepository
import dev.tgclient.settings.LocalReduceMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class InAppAlert(
    val slotId: Int,
    val chatId: Long,
    val messageId: Long,
    val title: String,
    val text: String,
    val account: String?,
    val avatar: ChatAvatar,
    val files: FileRepository
)

/** The newest message that arrived for another chat while the app is on screen. Shared by all accounts. */
internal class InAppAlerts(
    private val foreground: StateFlow<Boolean>,
    private val enabled: StateFlow<Boolean?>,
    scope: CoroutineScope
) {
    private val mutableCurrent = MutableStateFlow<InAppAlert?>(null)
    val current = mutableCurrent.asStateFlow()

    val wanted get() = foreground.value && enabled.value != false

    init {
        scope.launch { foreground.collect { if (!it) mutableCurrent.value = null } }
    }

    fun show(alert: InAppAlert) {
        if (wanted) mutableCurrent.value = alert
    }

    fun dismiss(alert: InAppAlert) {
        mutableCurrent.compareAndSet(alert, null)
    }

    /** The chat was opened or its messages were read or deleted. */
    fun withdraw(slotId: Int, chatId: Long) = mutableCurrent.update { alert ->
        alert.takeUnless { it?.slotId == slotId && it.chatId == chatId }
    }
}

@Composable
internal fun InAppAlertHost(alerts: InAppAlerts, hidden: (InAppAlert) -> Boolean, modifier: Modifier, onOpen: (InAppAlert) -> Unit) {
    val current by alerts.current.collectAsStateWithLifecycle()
    // The leaving banner keeps its text until it is gone.
    var shown by remember { mutableStateOf<InAppAlert?>(null) }
    val target = current?.takeUnless(hidden)
    val reduceMotion = LocalReduceMotion.current
    val accessibility = LocalAccessibilityManager.current
    val position = remember { Animatable(-1f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(target) {
        if (target != null) shown = target
        val end = if (target == null) -1f else 0f
        if (reduceMotion) position.snapTo(end) else position.animateTo(end)
        if (target == null) shown = null
    }
    LaunchedEffect(current) {
        val alert = current ?: return@LaunchedEffect
        delay(accessibility?.calculateRecommendedTimeoutMillis(4_500, containsText = true, containsControls = true) ?: 4_500)
        alerts.dismiss(alert)
    }
    val alert = shown ?: return
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp).widthIn(max = 560.dp).fillMaxWidth()
            .graphicsLayer { translationY = position.value * (size.height + 48.dp.toPx()) }
            .testTag("in_app_alert").semantics { liveRegion = LiveRegionMode.Polite }
            .pointerInput(alerts) {
                fun release() {
                    if (position.value < -0.25f) alerts.current.value?.let(alerts::dismiss) else scope.launch { position.animateTo(0f) }
                }
                detectVerticalDragGestures(onDragEnd = ::release, onDragCancel = ::release) { change, amount ->
                    change.consume()
                    scope.launch { position.snapTo((position.value + amount / size.height).coerceIn(-1f, 0f)) }
                }
            },
        shape = RoundedCornerShape(18.dp), color = colors.surfaceContainerHigh, contentColor = colors.onSurface, shadowElevation = 8.dp
    ) {
        Row(
            Modifier.clickable(onClickLabel = stringResource(R.string.in_app_alert_open), role = Role.Button) {
                alerts.dismiss(alert)
                onOpen(alert)
            }.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Avatar(alert.avatar, alert.files, 40.dp)
            Column(Modifier.weight(1f)) {
                alert.account?.let {
                    Text(it, Modifier.alpha(0.7f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    alert.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(alert.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
