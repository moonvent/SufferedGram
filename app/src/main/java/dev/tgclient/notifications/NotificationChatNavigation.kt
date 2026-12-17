package dev.tgclient.notifications

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.tgclient.AppGraph
import dev.tgclient.messages.MessageScreen

@Composable
internal fun NotificationChatNavigation(
    graph: AppGraph,
    requestedChatId: Long?,
    onOpened: () -> Unit,
    browse: @Composable () -> Unit
) {
    val navigation = rememberNavController()
    NavHost(navController = navigation, startDestination = "browse") {
        composable("browse") { browse() }
        composable(
            "notification/{chatId}/{anchor}",
            arguments = listOf(
                navArgument("chatId") { type = NavType.LongType },
                navArgument("anchor") { type = NavType.LongType }
            )
        ) { entry ->
            val args = entry.arguments ?: return@composable
            MessageScreen(
                repository = graph.messages,
                chatId = args.getLong("chatId"),
                title = "",
                anchor = args.getLong("anchor"),
                files = graph.files,
                playback = graph.playback,
                onBack = { navigation.popBackStack() },
                nextUnreadChannel = graph.chats::nextUnreadChannel,
                onNextChannel = { channel ->
                    navigation.navigate("notification/${channel.id}/0") {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                },
                onOpenMessage = { navigation.navigate("notification/${it.chatId}/${it.id}") }
            )
        }
    }

    LaunchedEffect(requestedChatId) {
        if (requestedChatId != null) {
            navigation.navigate("notification/$requestedChatId/0") {
                popUpTo("browse")
                launchSingleTop = true
            }
            onOpened()
        }
    }
}

/** Tells notifications which chat is on screen, so its messages are not posted while it is visible. */
internal interface OpenChatTracker {
    fun enterChat(chatId: Long)
    fun leaveChat(chatId: Long)
}

internal val LocalOpenChatTracker = staticCompositionLocalOf<OpenChatTracker?> { null }
