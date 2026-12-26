package dev.tgclient.bots

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.drinkless.tdlib.TdApi

@Immutable
internal data class BotButton<T>(val label: String, val type: T)

internal typealias BotButtonRows<T> = ImmutableList<ImmutableList<BotButton<T>>>

@Immutable
internal data class InlineBotKeyboard(
    val messageId: Long,
    val botId: Long?,
    val rows: BotButtonRows<TdApi.InlineKeyboardButtonType>
)

internal fun TdApi.Message.inlineKeyboard(markup: TdApi.ReplyMarkup? = replyMarkup): InlineBotKeyboard? =
    (markup as? TdApi.ReplyMarkupInlineKeyboard)?.rows.orEmpty()
        .filter { it.isNotEmpty() }
        .map { row -> row.map { BotButton(it.text, it.type) }.toImmutableList() }
        .takeIf { it.isNotEmpty() }
        ?.let { InlineBotKeyboard(id, buttonBotId(), it.toImmutableList()) }

/** The bot behind the buttons of a message. */
internal fun TdApi.Message.buttonBotId(): Long? =
    viaBotUserId.takeIf { it != 0L } ?: (senderId as? TdApi.MessageSenderUser)?.userId

/** A button inside the text of a post, not below the message. */
@Immutable
internal data class PostButton(val label: String, val type: TdApi.InlineKeyboardButtonType, val look: ButtonLook)

internal enum class ButtonLook { Plain, Accent, Danger, Link }

internal fun TdApi.ButtonStyle?.look(): ButtonLook = when (this) {
    is TdApi.ButtonStylePrimary, is TdApi.ButtonStyleSuccess -> ButtonLook.Accent
    is TdApi.ButtonStyleDanger -> ButtonLook.Danger
    is TdApi.ButtonStyleLink -> ButtonLook.Link
    else -> ButtonLook.Plain
}

@Immutable
internal data class ReplyBotKeyboard(
    val messageId: Long,
    val botId: Long?,
    val topic: TdApi.MessageTopic?,
    val rows: BotButtonRows<TdApi.KeyboardButtonType>,
    val placeholder: String,
    val persistent: Boolean,
    val resize: Boolean,
    val oneTime: Boolean,
    val personal: Boolean
)

internal fun replyKeyboard(messageId: Long, message: TdApi.Message?, markup: TdApi.ReplyMarkup? = message?.replyMarkup): ReplyBotKeyboard? {
    if (messageId == 0L || message?.id != messageId) return null
    val keyboard = markup as? TdApi.ReplyMarkupShowKeyboard ?: return null
    val rows = keyboard.rows.orEmpty().filter { it.isNotEmpty() }
        .map { row -> row.map { BotButton(it.text, it.type) }.toImmutableList() }
    if (rows.isEmpty()) return null
    return ReplyBotKeyboard(
        messageId, (message.senderId as? TdApi.MessageSenderUser)?.userId, message.topicId,
        rows.toImmutableList(), keyboard.inputFieldPlaceholder.orEmpty(),
        keyboard.isPersistent, keyboard.resizeKeyboard, keyboard.oneTime, keyboard.isPersonal
    )
}

@Immutable
internal data class ReplyKeyboardState(
    val keyboard: ReplyBotKeyboard? = null, val open: Boolean = false, val consumed: Boolean = false
) {
    // A used one-time keyboard stays available behind the toggle (Bot API: "the user can press a special
    // button in the input field to see the custom keyboard again").
    val toggleVisible get() = keyboard != null

    fun pressed(): ReplyKeyboardState = if (keyboard?.oneTime == true) copy(open = false, consumed = true) else this
}

@Immutable
internal data class BotCommandEntry(val name: String, val description: String)

@Immutable
internal data class BotCommandGroup(
    val userId: Long,
    val botName: String,
    val username: String?,
    val commands: ImmutableList<BotCommandEntry>
)

internal fun filterBotCommands(groups: List<BotCommandGroup>, draft: String): List<BotCommandGroup> {
    val prefix = draft.removePrefix("/")
    return groups.mapNotNull { group ->
        group.commands.filter { it.name.startsWith(prefix, ignoreCase = true) }
            .takeIf { it.isNotEmpty() }?.let { group.copy(commands = it.toImmutableList()) }
    }
}

internal fun botCommandText(command: String, group: Boolean, username: String?): String {
    val text = "/" + command.removePrefix("/")
    return if (group && '@' !in text && !username.isNullOrBlank()) "$text@$username" else text
}

internal enum class BotChatType { User, Bot, Group, Channel, Other }

internal fun TdApi.TargetChat?.allowsSwitchInline(chat: BotChatType): Boolean = when (this) {
    is TdApi.TargetChatCurrent -> true
    is TdApi.TargetChatChosen -> when (chat) {
        BotChatType.User -> types.allowUserChats
        BotChatType.Bot -> types.allowBotChats
        BotChatType.Group -> types.allowGroupChats
        BotChatType.Channel -> types.allowChannelChats
        BotChatType.Other -> false
    }
    else -> false
}

@Immutable
internal data class PrivateBot(
    val id: Long, val description: String = "", val blocked: Boolean = false, val menu: BotMenu? = null
)

/** The button that opens the bot's mini app. An empty [url] stands for its main app. */
@Immutable
internal data class BotMenu(val text: String, val url: String)

@Immutable
internal data class BotInfoState(
    val privateBot: PrivateBot? = null,
    val commands: ImmutableList<BotCommandGroup> = persistentListOf(),
    val empty: Boolean = false
)
