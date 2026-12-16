package dev.tgclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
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
import dev.tgclient.profile.LocalOpenProfile
import dev.tgclient.profile.LocalProfileRepository
import dev.tgclient.profile.ProfileDestination
import dev.tgclient.profile.ProfileScreen
import dev.tgclient.ui.TgTheme

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val graph = (application as TgApplication).graph

        setContent {
            TgTheme {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    val auth by graph.auth.state.collectAsStateWithLifecycle()
                    if (auth.step == AuthStep.Ready) {
                        var profile by remember { mutableStateOf<ProfileDestination?>(null) }
                        CompositionLocalProvider(
                            LocalProfileRepository provides graph.profiles,
                            LocalOpenProfile provides { destination ->
                                profile = destination.copy(onOpenChat = { chatId ->
                                    profile = null
                                    destination.onOpenChat(chatId)
                                })
                            }
                        ) {
                            ChatNavigation(graph.chats, graph.files, graph.auth, graph.messages, graph.playback)
                            profile?.let { ProfileScreen(it, graph.files, onClose = { profile = null }) }
                        }
                    } else {
                        AuthScreen(auth, graph.auth)
                    }
                }
            }
        }
    }
}
