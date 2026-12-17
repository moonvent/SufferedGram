package dev.tgclient.messages

import dev.tgclient.archive.MessageArchive
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal data class ScheduledState(
    val available: Boolean = false,
    val messages: List<TdApi.Message> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false
)

internal class ScheduledMessages(
    private val chatId: Long,
    private val client: TdClient,
    private val archive: MessageArchive,
    private val scope: CoroutineScope,
    private val onError: () -> Unit
) {
    private val mutable = MutableStateFlow(ScheduledState())
    val state = mutable.asStateFlow()
    private var known: Boolean? = null
    private var job: Job? = null
    private var refreshAgain = false

    fun initialize(available: Boolean) {
        if (known == null) setAvailable(available)
    }

    private fun setAvailable(available: Boolean) {
        known = available
        if (available) {
            mutable.value = mutable.value.copy(available = true)
            refresh()
        } else {
            job?.cancel()
            job = null
            refreshAgain = false
            mutable.value = ScheduledState()
        }
    }

    fun refresh() {
        if (job?.isActive == true) {
            refreshAgain = true
            return
        }
        mutable.value = mutable.value.copy(loading = true, failed = false)
        job = scope.launch {
            do {
                refreshAgain = false
                delay(60)
                try {
                    val messages = client.send(TdApi.GetChatScheduledMessages(chatId)).messages
                    archive.observeScheduled(messages)
                    mutable.value = ScheduledState(messages.isNotEmpty(), messages.toList())
                } catch (_: TdException) {
                    mutable.value = mutable.value.copy(loading = false, failed = true)
                }
            } while (refreshAgain)
        }
    }

    fun handle(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateChatHasScheduledMessages -> if (update.chatId == chatId) setAvailable(update.hasScheduledMessages)
            is TdApi.UpdateNewMessage -> if (update.message.chatId == chatId && update.message.schedulingState != null) {
                setAvailable(true)
            }
            is TdApi.UpdateMessageSendSucceeded -> if (
                update.message.chatId == chatId && update.message.schedulingState != null
            ) refresh()
            is TdApi.UpdateMessageSendFailed -> if (
                update.message.chatId == chatId && update.message.schedulingState != null
            ) refresh()
            is TdApi.UpdateMessageContent -> if (update.chatId == chatId && contains(update.messageId)) refresh()
            is TdApi.UpdateMessageEdited -> if (update.chatId == chatId && contains(update.messageId)) refresh()
            is TdApi.UpdateDeleteMessages -> if (
                update.chatId == chatId && !update.fromCache && update.messageIds.any(::contains)
            ) refresh()
        }
    }

    fun edit(id: Long, text: String) = action {
        val properties = client.send(TdApi.GetMessageProperties(chatId, id))
        if (!properties.canBeEdited) {
            onError()
            return@action
        }
        val content = TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray()), null, false)
        client.send(TdApi.EditMessageText(chatId, id, null, content))
    }

    fun sendNow(id: Long) = action {
        val properties = client.send(TdApi.GetMessageProperties(chatId, id))
        if (properties.canEditSchedulingState) client.send(TdApi.EditMessageSchedulingState(chatId, id, null))
        else onError()
    }

    fun delete(id: Long) = action { client.send(TdApi.DeleteMessages(chatId, longArrayOf(id), true)) }

    private fun contains(id: Long) = mutable.value.messages.any { it.id == id }

    private fun action(block: suspend () -> Unit) = scope.launch {
        try {
            block()
            refresh()
        } catch (_: TdException) {
            onError()
        }
    }
}
