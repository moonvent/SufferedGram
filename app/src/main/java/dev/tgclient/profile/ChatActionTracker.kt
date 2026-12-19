package dev.tgclient.profile

import dev.tgclient.ui.grouped
import android.content.Context
import android.os.SystemClock
import dev.tgclient.R
import dev.tgclient.chats.singleLine
import dev.tgclient.messages.SenderKey
import dev.tgclient.messages.senderKey
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

private const val actionLifetime = 6_000L
private const val refreshInterval = 5_000L

internal class ChatActionTracker(
    private val context: Context,
    private val client: TdClient,
    private val scope: CoroutineScope
) {
    private class ChatActivity {
        val text = MutableStateFlow<String?>(null)
        val state = text.asStateFlow()
        val actors = LinkedHashMap<Actor, Activity>()
        var expiry: Job? = null
        var lastTyping = -refreshInterval
    }

    private data class Actor(val sender: SenderKey, val topicType: Int, val topicId: Long)
    private data class Activity(val label: Int, val expiresAt: Long)
    private val chats = ConcurrentHashMap<Long, ChatActivity>()
    private val names = mutableMapOf<SenderKey, String?>()
    private val privateChats = mutableSetOf<Long>()
    val myId = client.ownUserId

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateNewChat -> if (update.chat.type is TdApi.ChatTypePrivate) {
                        privateChats += update.chat.id
                    }
                    is TdApi.UpdateUser -> updateName(SenderKey(update.user.id, true), update.user.displayName())
                    is TdApi.UpdateChatTitle -> updateName(SenderKey(update.chatId, false), update.title)
                    is TdApi.UpdateChatAction -> onAction(update)
                    is TdApi.UpdateAuthorizationState -> when (update.authorizationState) {
                        is TdApi.AuthorizationStateLoggingOut, is TdApi.AuthorizationStateClosed -> {
                            privateChats.clear()
                            names.clear()
                            for (chat in chats.values) {
                                chat.expiry?.cancel()
                                chat.actors.clear()
                                chat.text.value = null
                                chat.lastTyping = -refreshInterval
                            }
                        }
                    }
                }
            }
        }
    }

    fun text(chatId: Long): StateFlow<String?> = chats.computeIfAbsent(chatId) { ChatActivity() }.state

    fun send(chatId: Long, action: TdApi.ChatAction, topic: TdApi.MessageTopicThread? = null) {
        scope.launch {
            if (chatId == myId.value) return@launch
            if (action is TdApi.ChatActionTyping && topic == null) {
                val chat = chats.computeIfAbsent(chatId) { ChatActivity() }
                val now = SystemClock.elapsedRealtime()
                if (now - chat.lastTyping < refreshInterval) return@launch
                chat.lastTyping = now
            }
            try {
                client.send(TdApi.SendChatAction(chatId, topic, "", action))
            } catch (_: TdException) {
                // Activity indicators are transient.
            }
        }
    }

    private fun onAction(update: TdApi.UpdateChatAction) {
        val sender = update.senderId.senderKey() ?: return
        if (sender.user && sender.id == myId.value) return
        val label = label(update.action)
        val chat = if (label == null) chats[update.chatId] ?: return
        else chats.computeIfAbsent(update.chatId) { ChatActivity() }
        val topic = update.topicId
        val topicId = when (topic) {
            is TdApi.MessageTopicForum -> topic.forumTopicId.toLong()
            is TdApi.MessageTopicThread -> topic.messageThreadId
            is TdApi.MessageTopicDirectMessages -> topic.directMessagesChatTopicId
            is TdApi.MessageTopicSavedMessages -> topic.savedMessagesTopicId
            else -> 0L
        }
        val key = Actor(sender, topic?.constructor ?: 0, topicId)
        chat.actors.remove(key)
        if (label != null) {
            chat.actors[key] = Activity(label, SystemClock.elapsedRealtime() + actionLifetime)
            if (update.chatId !in privateChats) loadName(sender)
        }
        publish(update.chatId, chat)
        chat.expiry?.cancel()
        if (chat.actors.isEmpty()) return
        chat.expiry = scope.launch {
            while (chat.actors.isNotEmpty()) {
                val deadline = chat.actors.values.minOf { it.expiresAt }
                delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
                publish(update.chatId, chat)
            }
        }
    }

    private fun publish(chatId: Long, chat: ChatActivity) {
        val now = SystemClock.elapsedRealtime()
        chat.actors.values.removeAll { it.expiresAt <= now }
        val label = chat.actors.values.lastOrNull()?.label
        chat.text.value = when {
            label == null -> null
            chatId in privateChats -> context.getString(label)
            else -> {
                val action = context.getString(label)
                val actors = chat.actors.entries.filter { it.value.label == label }.map { it.key.sender }.distinct()
                val first = names[actors[0]]
                when {
                    actors.size == 1 && first != null -> context.getString(R.string.profile_action_one, first, action)
                    actors.size == 2 && first != null && names[actors[1]] != null ->
                        context.getString(R.string.profile_action_two, first, names[actors[1]], action)
                    actors.size == 1 -> context.getString(R.string.profile_action_someone, action)
                    else -> context.getString(R.string.profile_action_many, actors.size.grouped(), action)
                }
            }
        }
    }

    private fun loadName(sender: SenderKey) {
        if (sender in names) return
        names[sender] = null
        scope.launch {
            try {
                val name = if (sender.user) client.send(TdApi.GetUser(sender.id)).displayName()
                else client.send(TdApi.GetChat(sender.id)).title
                if (names[sender] == null) updateName(sender, name)
            } catch (_: TdException) {
                names.remove(sender)
            }
        }
    }

    private fun updateName(sender: SenderKey, name: String) {
        if (sender !in names) return
        val clean = singleLine(name).takeIf { it.isNotBlank() }
        if (names.put(sender, clean) == clean) return
        for ((id, chat) in chats) {
            if (chat.actors.keys.any { it.sender == sender }) publish(id, chat)
        }
    }

    private fun label(action: TdApi.ChatAction): Int? = when (action) {
        is TdApi.ChatActionTyping -> R.string.profile_action_typing
        is TdApi.ChatActionRecordingVideo, is TdApi.ChatActionRecordingVideoNote -> R.string.profile_action_record_video
        is TdApi.ChatActionRecordingVoiceNote -> R.string.profile_action_record_voice
        is TdApi.ChatActionUploadingVideo, is TdApi.ChatActionUploadingVideoNote -> R.string.profile_action_send_video
        is TdApi.ChatActionUploadingVoiceNote -> R.string.profile_action_send_voice
        is TdApi.ChatActionUploadingPhoto -> R.string.profile_action_send_photo
        is TdApi.ChatActionUploadingDocument -> R.string.profile_action_send_file
        is TdApi.ChatActionChoosingSticker -> R.string.profile_action_sticker
        is TdApi.ChatActionChoosingLocation -> R.string.profile_action_location
        is TdApi.ChatActionChoosingContact -> R.string.profile_action_contact
        is TdApi.ChatActionStartPlayingGame -> R.string.profile_action_game
        is TdApi.ChatActionWatchingAnimations -> R.string.profile_action_animation
        else -> null
    }
}

internal fun TdApi.User.displayName(): String = listOf(firstName, lastName).filter { !it.isNullOrBlank() }.joinToString(" ")

internal class OutgoingChatActions(
    private val tracker: ChatActionTracker,
    private val chatId: Long,
    private val scope: CoroutineScope,
    private val topic: TdApi.MessageTopicThread? = null
) {
    private var lastTyping = -refreshInterval
    private var typing = false
    private var timer: Job? = null
    private var recording: TdApi.ChatAction? = null

    fun edit(text: String) {
        if (recording != null) return
        if (text.isBlank()) {
            stop()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (topic == null || now - lastTyping >= refreshInterval) {
            tracker.send(chatId, TdApi.ChatActionTyping(), topic)
            lastTyping = now
        }
        typing = true
        timer?.cancel()
        timer = scope.launch {
            delay(actionLifetime)
            stop()
        }
    }

    fun record(action: TdApi.ChatAction?) {
        if (action == null && recording == null) return
        stop()
        if (action == null) return
        recording = action
        timer = scope.launch {
            while (true) {
                tracker.send(chatId, action, topic)
                delay(refreshInterval)
            }
        }
    }

    fun stop() {
        timer?.cancel()
        timer = null
        if (typing || recording != null) tracker.send(chatId, TdApi.ChatActionCancel(), topic)
        typing = false
        recording = null
    }
}
