package dev.tgclient

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.auth.AuthScreen
import dev.tgclient.auth.AuthStep
import dev.tgclient.chats.ChatNavigation
import dev.tgclient.notifications.LocalOpenChatTracker
import dev.tgclient.notifications.NotificationIntents
import dev.tgclient.profile.LocalOpenProfile
import dev.tgclient.profile.LocalProfileRepository
import dev.tgclient.profile.ProfileDestination
import dev.tgclient.profile.ProfileScreen
import dev.tgclient.settings.DisclaimerScreen
import dev.tgclient.ui.TgTheme

class MainActivity : ComponentActivity() {
    private var requestedNotificationChat by mutableStateOf<Long?>(null)

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedNotificationChat = savedInstanceState?.getLong(NOTIFICATION_CHAT)?.takeIf { it != 0L }
        handleNotificationIntent(intent)
        enableEdgeToEdge()
        val graph = (application as TgApplication).graph

        setContent {
            TgTheme {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    val accepted by graph.settings.disclaimerAccepted.collectAsStateWithLifecycle()
                    when (accepted) {
                        null -> Unit
                        false -> DisclaimerScreen(
                            onAccept = graph.settings::acceptDisclaimer,
                            onClose = ::finishAndRemoveTask
                        )
                        true -> NormalFlow(graph)
                    }
                }
            }
        }
    }

    @Composable
    private fun NormalFlow(graph: AppGraph) {
        val auth by graph.auth.state.collectAsStateWithLifecycle()
        if (auth.step == AuthStep.Ready) {
            var profile by remember { mutableStateOf<ProfileDestination?>(null) }
            CompositionLocalProvider(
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
                ChatNavigation(graph, requestedNotificationChat, profileOpen = profile != null, onNotificationOpened = {
                    requestedNotificationChat = null
                    profile = null
                })
                profile?.let { ProfileScreen(it, graph.files, onClose = { profile = null }) }
            }
        } else {
            AuthScreen(auth, graph.auth)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        requestedNotificationChat?.let { outState.putLong(NOTIFICATION_CHAT, it) }
    }

    private fun handleNotificationIntent(intent: Intent?) {
        requestedNotificationChat = NotificationIntents.chatId(this, intent) ?: return
        intent?.action = null
        intent?.data = null
    }

    private companion object {
        const val NOTIFICATION_CHAT = "notification_chat"
    }
}
