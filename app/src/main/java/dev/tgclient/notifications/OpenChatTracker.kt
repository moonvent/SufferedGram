package dev.tgclient.notifications

import androidx.compose.runtime.staticCompositionLocalOf

/** Tells notifications which chat is on screen, so its messages are not posted while it is visible. */
internal interface OpenChatTracker {
    fun enterChat(chatId: Long)
    fun leaveChat(chatId: Long)
}

internal val LocalOpenChatTracker = staticCompositionLocalOf<OpenChatTracker?> { null }
