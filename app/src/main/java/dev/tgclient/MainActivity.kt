package dev.tgclient

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.archive.LocalMessageArchive
import dev.tgclient.auth.AuthScreen
import dev.tgclient.auth.AuthStep
import dev.tgclient.chats.ChatNavigation
import dev.tgclient.notifications.NotificationOpenTarget
import dev.tgclient.notifications.LocalOpenChatTracker
import dev.tgclient.notifications.NotificationIntents
import dev.tgclient.profile.LocalOpenProfile
import dev.tgclient.profile.LocalProfileRepository
import dev.tgclient.profile.ProfileDestination
import dev.tgclient.profile.ProfileScreen
import dev.tgclient.settings.DisclaimerScreen
import dev.tgclient.settings.AccessibilityOptions
import dev.tgclient.td.TdEnvironment
import dev.tgclient.ui.TgTheme

private val DefaultAccessibility = AccessibilityOptions()

class MainActivity : ComponentActivity() {
    private var requestedNotificationMessage by mutableStateOf<NotificationOpenTarget?>(null)

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedNotificationMessage = savedInstanceState?.getLong(NOTIFICATION_CHAT)?.takeIf { it != 0L }?.let {
            NotificationOpenTarget(
                it, savedInstanceState.getLong(NOTIFICATION_MESSAGE), savedInstanceState.getBoolean(NOTIFICATION_REACTION),
                savedInstanceState.getInt(NOTIFICATION_SLOT)
            )
        }
        handleNotificationIntent(intent)
        enableEdgeToEdge()
        val graph = (application as TgApplication).graph

        setContent {
            val accessibility by graph.settings.accessibility.collectAsStateWithLifecycle()
            TgTheme(accessibility ?: DefaultAccessibility) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    val accepted by graph.settings.disclaimerAccepted.collectAsStateWithLifecycle()
                    when (accepted) {
                        null -> Unit
                        false -> DisclaimerScreen(
                            onAccept = graph.settings::acceptDisclaimer,
                            onClose = { graph.settings.declineDisclaimer(::finishAndRemoveTask) }
                        )
                        true -> NormalFlow(graph)
                    }
                }
            }
        }
    }

    @Composable
    private fun NormalFlow(graph: AppGraph) {
        val active by graph.accounts.active.collectAsStateWithLifecycle()
        val message by graph.accounts.message.collectAsStateWithLifecycle()
        val target = requestedNotificationMessage
        LaunchedEffect(message) {
            message?.let {
                Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                graph.accounts.clearMessage()
            }
        }
        LaunchedEffect(target) {
            if (target != null && (!graph.accounts.openFromNotification(target.slotId) || target.chatId == 0L)) {
                requestedNotificationMessage = null
            }
        }
        val account = active ?: return
        key(account.slot.id) {
            val auth by account.auth.state.collectAsStateWithLifecycle()
            if (auth.step == AuthStep.Ready) {
                graph.accounts.graph(account.slot.id)?.let { AccountFlow(it) }
            } else {
                val canCancel = account.canCancel && !auth.busy &&
                    auth.step != AuthStep.SigningOut && auth.step != AuthStep.CleanupFailed
                BackHandler(enabled = account.canCancel) { if (canCancel) graph.accounts.cancelLogin() }
                AuthScreen(auth, account.auth, if (canCancel) graph.accounts::cancelLogin else null)
            }
        }
    }

    @Composable
    private fun AccountFlow(graph: AccountGraph) {
        val target = requestedNotificationMessage
        var profile by remember { mutableStateOf<ProfileDestination?>(null) }
        val defaultUriHandler = LocalUriHandler.current
        val uriHandler = if (graph.slot.environment == TdEnvironment.Demo) {
            remember {
                object : UriHandler {
                    override fun openUri(uri: String) {
                        Toast.makeText(this@MainActivity, R.string.demo_external_link, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else defaultUriHandler
        CompositionLocalProvider(
            LocalUriHandler provides uriHandler,
            LocalMessageArchive provides graph.archive,
            LocalProfileRepository provides graph.profiles,
            LocalOpenChatTracker provides graph.notifications,
            LocalOpenProfile provides { destination ->
                profile = destination.copy(
                    onOpenChat = { chatId ->
                        profile = null
                        destination.onOpenChat(chatId)
                    },
                    onSearchTag = destination.onSearchTag?.let { search ->
                        { tag ->
                            profile = null
                            search(tag)
                        }
                    }
                )
            }
        ) {
            ChatNavigation(
                graph, target?.takeIf { it.slotId == graph.slot.id && it.chatId != 0L }, profileOpen = profile != null,
                onCloseApp = ::finishAndRemoveTask,
                onNotificationOpened = {
                    requestedNotificationMessage = null
                    profile = null
                }
            )
            profile?.let { ProfileScreen(it, graph.files, onClose = { profile = null }) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        requestedNotificationMessage?.let {
            outState.putLong(NOTIFICATION_CHAT, it.chatId)
            outState.putLong(NOTIFICATION_MESSAGE, it.messageId)
            outState.putBoolean(NOTIFICATION_REACTION, it.reaction)
            outState.putInt(NOTIFICATION_SLOT, it.slotId)
        }
    }

    private fun handleNotificationIntent(intent: Intent?) {
        requestedNotificationMessage = NotificationIntents.openTarget(this, intent) ?: return
        intent?.action = null
        intent?.data = null
    }

    private companion object {
        const val NOTIFICATION_CHAT = "notification_chat"
        const val NOTIFICATION_MESSAGE = "notification_message"
        const val NOTIFICATION_REACTION = "notification_reaction"
        const val NOTIFICATION_SLOT = "notification_slot"
    }
}
