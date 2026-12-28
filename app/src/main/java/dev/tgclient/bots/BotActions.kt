package dev.tgclient.bots

import android.content.ClipData
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.UriHandler
import dev.tgclient.R
import dev.tgclient.messages.MessageSession
import dev.tgclient.messages.browserUrl
import dev.tgclient.profile.displayName
import dev.tgclient.td.TdException
import dev.tgclient.webapps.WebAppSource
import dev.tgclient.webapps.WebApps
import dev.tgclient.webapps.isInternalLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal val LocalBotActions = staticCompositionLocalOf<BotActions?> { null }

internal sealed interface BotDialog {
    data class Alert(val text: String, val url: String?) : BotDialog
    data class Login(
        val messageId: Long,
        val buttonId: Long,
        val domain: String,
        val ownName: String,
        val botName: String,
        val requestWriteAccess: Boolean
    ) : BotDialog
    data class Phone(val botName: String, val replyId: Long?, val topic: TdApi.MessageTopic?) : BotDialog
}

internal class BotActions(
    private val session: MessageSession,
    private val context: Context,
    private val scope: CoroutineScope,
    private val clipboard: Clipboard,
    private val links: UriHandler,
    private val openProfile: suspend (Long) -> Unit,
    private val webApps: WebApps?,
    private val snackbar: suspend (Int) -> Unit,
    private val openLocation: () -> Boolean,
    private val openPoll: (Boolean?) -> Boolean
) {
    var dialog by mutableStateOf<BotDialog?>(null)
        private set
    var inlineDraft by mutableStateOf<String?>(null)
        private set
    var starting by mutableStateOf(false)
        private set

    private data class ButtonKey(val messageId: Long, val row: Int, val column: Int)
    private val pending = mutableStateMapOf<ButtonKey, Unit>()

    fun pending(messageId: Long, row: Int, column: Int) = ButtonKey(messageId, row, column) in pending

    fun inline(messageId: Long, botId: Long?, row: Int, column: Int, type: TdApi.InlineKeyboardButtonType) {
        val key = ButtonKey(messageId, row, column)
        if (key in pending) return
        val waitsForAnswer = type is TdApi.InlineKeyboardButtonTypeCallback || type is TdApi.InlineKeyboardButtonTypeLoginUrl
        if (waitsForAnswer) pending[key] = Unit
        runAction {
            try {
                when (type) {
                    is TdApi.InlineKeyboardButtonTypeCallback -> callback(messageId, type.data)
                    is TdApi.InlineKeyboardButtonTypeUrl -> openUrl(type.url)
                    is TdApi.InlineKeyboardButtonTypeLoginUrl -> login(messageId, type.id)
                    is TdApi.InlineKeyboardButtonTypeUser -> openProfile(type.userId)
                    is TdApi.InlineKeyboardButtonTypeCopyText -> {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(context.getString(R.string.bot_copy), type.text)))
                        if (Build.VERSION.SDK_INT < 33) toast(R.string.bot_copied)
                    }
                    is TdApi.InlineKeyboardButtonTypeSwitchInline -> switchInline(botId, type)
                    is TdApi.InlineKeyboardButtonTypeWebApp -> openWebApp(botId) { WebAppSource.Button(session.chatId, it, type.url) }
                    else -> snackbar(R.string.bot_unsupported)
                }
            } finally {
                if (waitsForAnswer) pending.remove(key)
            }
        }
    }

    private suspend fun callback(id: Long, data: ByteArray) {
        val response = session.botRequest(TdApi.GetCallbackQueryAnswer(session.chatId, id, TdApi.CallbackQueryPayloadData(data)))
        val url = response.url?.takeIf(String::isNotBlank)
        if (!response.text.isNullOrBlank() && response.showAlert) {
            dialog = BotDialog.Alert(response.text, url)
        } else {
            if (!response.text.isNullOrBlank()) toast(response.text)
            url?.let(::openUrl)
        }
    }

    private suspend fun login(messageId: Long, buttonId: Long) {
        when (val info = session.botRequest(TdApi.GetLoginUrlInfo(session.chatId, messageId, buttonId))) {
            is TdApi.LoginUrlInfoOpen -> openUrl(info.url)
            is TdApi.LoginUrlInfoRequestConfirmation -> {
                val me = session.botRequest(TdApi.GetMe())
                val bot = session.botUser(info.botUserId)
                dialog = BotDialog.Login(
                    messageId, buttonId, info.domain, me.displayName(),
                    bot?.displayName()?.takeIf(String::isNotBlank) ?: context.getString(R.string.bot_name_fallback),
                    info.requestWriteAccess
                )
            }
        }
    }

    private suspend fun switchInline(id: Long?, type: TdApi.InlineKeyboardButtonTypeSwitchInline) {
        val username = id?.let { session.botUser(it) }?.usernames?.activeUsernames?.firstOrNull()
        if (username.isNullOrBlank() || !type.targetChat.allowsSwitchInline(session.bots.chatType) ||
            !session.composer.value.allowed || session.composer.value.edit != null
        ) {
            snackbar(R.string.bot_unsupported)
            return
        }
        inlineDraft = "@$username ${type.query.orEmpty()}"
    }

    fun inlineDraftUsed() {
        inlineDraft = null
    }

    fun reply(keyboard: ReplyBotKeyboard, button: BotButton<TdApi.KeyboardButtonType>) = runAction {
        val current = session.pressBotKeyboard(keyboard.messageId) ?: return@runAction
        val replyId = current.messageId.takeIf { current.personal && session.bots.chatType == BotChatType.Group }
        when (val type = button.type) {
            is TdApi.KeyboardButtonTypeText -> session.outbox.sendBotButton(button.label, replyId, current.topic)
            is TdApi.KeyboardButtonTypeRequestPhoneNumber -> {
                val name = current.botId?.let { session.botUser(it)?.displayName() }
                dialog = BotDialog.Phone(
                    name?.takeIf(String::isNotBlank) ?: context.getString(R.string.bot_name_fallback), replyId, current.topic
                )
            }
            is TdApi.KeyboardButtonTypeRequestLocation -> if (!openLocation()) snackbar(R.string.bot_unsupported)
            is TdApi.KeyboardButtonTypeRequestPoll -> {
                val quiz = when {
                    type.forceQuiz -> true
                    type.forceRegular -> false
                    else -> null
                }
                if (!openPoll(quiz)) snackbar(R.string.bot_unsupported)
            }
            is TdApi.KeyboardButtonTypeWebApp -> openWebApp(current.botId) { WebAppSource.Keyboard(it, type.url, button.label) }
            else -> snackbar(R.string.bot_unsupported)
        }
    }

    fun command(text: String, senderId: Long? = null) = runAction { session.outbox.sendBotCommand(text, senderId) }

    /** The bot's menu button, or its main mini app when it has no button of its own. */
    fun openMenu(bot: PrivateBot) = runAction {
        val url = bot.menu?.url.orEmpty()
        when {
            url.isNotEmpty() && isInternalLink(url) -> links.openUri(url)
            url.isNotEmpty() -> openWebApp(bot.id) { WebAppSource.Button(session.chatId, it, url) }
            else -> openWebApp(bot.id) { WebAppSource.Main(it, "", null) }
        }
    }

    private suspend fun openWebApp(botId: Long?, source: (Long) -> WebAppSource) {
        if (botId == null || webApps == null) snackbar(R.string.bot_unsupported) else webApps.open(source(botId))
    }

    fun start(bot: PrivateBot) {
        if (starting) return
        starting = true
        runAction {
            try {
                session.outbox.startBot(bot, webApps?.starts?.value?.get(session.chatId))
                webApps?.startUsed(session.chatId)
            } finally {
                starting = false
            }
        }
    }

    fun dismissDialog() {
        val url = (dialog as? BotDialog.Alert)?.url
        dialog = null
        url?.let(::openUrl)
    }

    fun confirmLogin(dialog: BotDialog.Login, allowWrite: Boolean) {
        dismissDialog()
        runAction {
            val url = session.botRequest(TdApi.GetLoginUrl(session.chatId, dialog.messageId, dialog.buttonId, allowWrite))
            openUrl(url.url)
        }
    }

    fun confirmPhone(dialog: BotDialog.Phone) {
        dismissDialog()
        runAction { session.outbox.sendBotContact(dialog.replyId, dialog.topic) }
    }

    private fun openUrl(url: String) {
        val address = browserUrl(url) ?: url.takeIf {
            it.startsWith("tg:", ignoreCase = true) && it.none { char -> char.isWhitespace() || char.isISOControl() }
        }
        if (address != null) links.openUri(address) else runAction { snackbar(R.string.bot_unsupported) }
    }

    private fun runAction(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (_: TdException) {
                snackbar(R.string.bot_action_failed)
            }
        }
    }

    private fun toast(text: Int) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    private fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}
