package dev.tgclient.bots

import dev.tgclient.profile.displayName
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal class BotKeyboardHistory {
    private val hidden = linkedMapOf<Pair<Long, Long>, Boolean>()

    fun hidden(chatId: Long, messageId: Long): Boolean? = hidden[chatId to messageId]

    fun setHidden(chatId: Long, messageId: Long, consumed: Boolean?) {
        val key = chatId to messageId
        hidden.remove(key)
        if (consumed == null) return
        hidden[key] = consumed
        if (hidden.size > 128) hidden.remove(hidden.keys.first())
    }
}

internal class BotSession(
    private val chatId: Long,
    private val client: TdClient,
    private val scope: CoroutineScope,
    private val mainChat: Boolean,
    private val keyboardHistory: BotKeyboardHistory,
    private val onForceReply: (TdApi.Message) -> Unit
) {
    private val mutableInfo = MutableStateFlow(BotInfoState())
    val info = mutableInfo.asStateFlow()
    private val mutableKeyboard = MutableStateFlow(ReplyKeyboardState())
    val keyboard = mutableKeyboard.asStateFlow()

    private var type: TdApi.ChatType? = null
    private var user: TdApi.User? = null
    private var blockUpdate = false
    private var blocked = false
    private var lastMessageUpdate = false
    private var commandsJob: Job? = null
    private var commandsUpdated = false
    private var keyboardUpdate = false
    private var keyboardMessage: TdApi.Message? = null
    private var keyboardLoad: Job? = null

    suspend fun findUser(id: Long): TdApi.User? = try {
        user?.takeIf { it.id == id } ?: client.send(TdApi.GetUser(id))
    } catch (_: TdException) {
        null
    }

    val chatType: BotChatType get() = when (val current = type) {
        is TdApi.ChatTypePrivate -> if (user?.type is TdApi.UserTypeBot) BotChatType.Bot else BotChatType.User
        is TdApi.ChatTypeBasicGroup -> BotChatType.Group
        is TdApi.ChatTypeSupergroup -> if (current.isChannel) BotChatType.Channel else BotChatType.Group
        else -> BotChatType.Other
    }

    fun initialize(chat: TdApi.Chat) {
        type = chat.type
        if (!blockUpdate) blocked = chat.blockList != null
        if (mainChat && !lastMessageUpdate) lastMessage(chat.lastMessage)
        when (val current = chat.type) {
            is TdApi.ChatTypeBasicGroup -> scope.launch {
                val full = load { client.send(TdApi.GetBasicGroupFullInfo(current.basicGroupId)) }
                if (!commandsUpdated && full != null) groupCommands(full.botCommands)
            }
            is TdApi.ChatTypeSupergroup -> if (!current.isChannel) scope.launch {
                val full = load { client.send(TdApi.GetSupergroupFullInfo(current.supergroupId)) }
                if (!commandsUpdated && full != null) groupCommands(full.botCommands)
            }
        }
        if (mainChat && !keyboardUpdate && chat.replyMarkupMessageId != 0L) {
            val id = chat.replyMarkupMessageId
            keyboardLoad = scope.launch {
                val message = chat.lastMessage?.takeIf { it.id == id }
                    ?: load { client.send(TdApi.GetMessage(chatId, id)) }
                if (!keyboardUpdate) setKeyboard(message)
            }
        }
    }

    fun setPartner(partner: TdApi.User) {
        user = partner
        if (partner.type !is TdApi.UserTypeBot || info.value.privateBot != null) return
        mutableInfo.value = info.value.copy(privateBot = PrivateBot(partner.id, blocked = blocked))
        scope.launch {
            val full = load { client.send(TdApi.GetUserFullInfo(partner.id)) }
            if (!commandsUpdated && full != null) privateInfo(full)
        }
    }

    fun newMessage(message: TdApi.Message) {
        if (mainChat && message.schedulingState == null) {
            lastMessageUpdate = true
            if (info.value.empty) mutableInfo.value = info.value.copy(empty = false)
        }
    }

    fun handle(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateChatLastMessage -> if (mainChat && update.chatId == chatId) {
                lastMessageUpdate = true
                lastMessage(update.lastMessage)
            }
            is TdApi.UpdateChatBlockList -> if (update.chatId == chatId) {
                blockUpdate = true
                setBlocked(update.blockList != null)
            }
            is TdApi.UpdateChatReplyMarkup -> if (mainChat && update.chatId == chatId) {
                keyboardUpdate = true
                keyboardLoad?.cancel()
                setKeyboard(update.replyMarkupMessage)
            }
            is TdApi.UpdateMessageEdited -> if (update.chatId == chatId) {
                keyboardMessage?.takeIf { it.id == update.messageId }?.let { setKeyboard(it, update.replyMarkup) }
            }
            is TdApi.UpdateDeleteMessages -> if (!update.fromCache && update.chatId == chatId &&
                keyboardMessage?.id?.let { it in update.messageIds } == true
            ) setKeyboard(null)
            is TdApi.UpdateUserFullInfo -> if (update.userId == info.value.privateBot?.id) {
                commandsUpdated = true
                privateInfo(update.userFullInfo)
            }
            is TdApi.UpdateBasicGroupFullInfo -> if (update.basicGroupId == (type as? TdApi.ChatTypeBasicGroup)?.basicGroupId) {
                commandsUpdated = true
                groupCommands(update.basicGroupFullInfo.botCommands)
            }
            is TdApi.UpdateSupergroupFullInfo -> if (chatType == BotChatType.Group &&
                update.supergroupId == (type as? TdApi.ChatTypeSupergroup)?.supergroupId
            ) {
                commandsUpdated = true
                groupCommands(update.supergroupFullInfo.botCommands)
            }
            is TdApi.UpdateUser -> if (update.user.id == user?.id) user = update.user
        }
    }

    fun setBlocked(value: Boolean) {
        blocked = value
        info.value.privateBot?.let { mutableInfo.value = info.value.copy(privateBot = it.copy(blocked = value)) }
    }

    private fun lastMessage(message: TdApi.Message?) {
        val empty = message == null
        if (info.value.empty != empty) mutableInfo.value = info.value.copy(empty = empty)
    }

    private fun setKeyboard(message: TdApi.Message?, markup: TdApi.ReplyMarkup? = message?.replyMarkup) {
        keyboardMessage = message
        if (message != null && markup is TdApi.ReplyMarkupForceReply && markup == message.replyMarkup) {
            onForceReply(message)
        }
        val model = replyKeyboard(message?.id ?: 0L, message, markup)
        if (model == null) {
            mutableKeyboard.value = ReplyKeyboardState()
            return
        }
        // isPersonal: "the keyboard must automatically be shown to the current user" (td_api). TDLib clears it
        // once a one-time keyboard has been used, so a used keyboard stays closed until the user opens it.
        val hidden = keyboardHistory.hidden(chatId, model.messageId)
        mutableKeyboard.value = ReplyKeyboardState(model, open = hidden == null && model.personal, consumed = hidden == true)
    }

    fun setKeyboardOpen(id: Long, open: Boolean) {
        val current = keyboard.value
        if (current.keyboard?.messageId != id) return
        keyboardHistory.setHidden(chatId, id, consumed = if (open) null else current.consumed)
        mutableKeyboard.value = current.copy(open = open, consumed = current.consumed && !open)
    }

    fun pressKeyboard(id: Long): ReplyBotKeyboard? {
        val current = keyboard.value
        val model = current.keyboard?.takeIf { current.open && it.messageId == id } ?: return null
        val next = current.pressed()
        if (next.consumed) {
            keyboardHistory.setHidden(chatId, id, consumed = true)
            dismissReplyMarkup(id)
        }
        mutableKeyboard.value = next
        return model
    }

    fun dismissReplyMarkup(id: Long) {
        scope.launch { load { client.send(TdApi.DeleteChatReplyMarkup(chatId, id)) } }
    }

    private fun privateInfo(full: TdApi.UserFullInfo) {
        val bot = info.value.privateBot ?: return
        val botInfo = full.botInfo
        val description = botInfo?.description.orEmpty().ifBlank { botInfo?.shortDescription.orEmpty() }
        val commands = user?.let { commandGroup(it, botInfo?.commands) }
        val menu = botInfo?.menuButton?.takeIf { !it.url.isNullOrBlank() }?.let { BotMenu(it.text, it.url) }
            ?: user?.takeIf { (it.type as? TdApi.UserTypeBot)?.hasMainWebApp == true }?.let { BotMenu(it.displayName(), "") }
        mutableInfo.value = info.value.copy(privateBot = bot.copy(description = description, menu = menu),
            commands = listOfNotNull(commands).toImmutableList())
    }

    private fun groupCommands(groups: Array<TdApi.BotCommands>?) {
        commandsJob?.cancel()
        commandsJob = scope.launch {
            val commands = groups.orEmpty().mapNotNull { group ->
                findUser(group.botUserId)?.let { commandGroup(it, group.commands) }
            }
            mutableInfo.value = info.value.copy(commands = commands.toImmutableList())
        }
    }

    private fun commandGroup(user: TdApi.User, commands: Array<TdApi.BotCommand>?): BotCommandGroup? {
        val entries = commands.orEmpty().filter { !it.command.isNullOrBlank() }
            .map { BotCommandEntry(it.command, it.description.orEmpty()) }
        if (entries.isEmpty()) return null
        return BotCommandGroup(user.id, user.displayName(), user.usernames?.activeUsernames?.firstOrNull(),
            entries.toImmutableList())
    }

    private suspend fun <T> load(request: suspend () -> T): T? = try {
        request()
    } catch (_: TdException) {
        null
    }
}
