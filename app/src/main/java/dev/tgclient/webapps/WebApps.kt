package dev.tgclient.webapps

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import dev.tgclient.R
import dev.tgclient.messages.MessageRef
import dev.tgclient.profile.displayName
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

/** Where a mini app was opened from. TDLib has a separate request for each. */
internal sealed interface WebAppSource {
    val botId: Long

    /** An inline button or the bot's menu button. */
    data class Button(
        val chatId: Long, override val botId: Long, val url: String,
        val topic: TdApi.MessageTopic? = null, val replyTo: Long? = null
    ) : WebAppSource

    /** A button of the reply keyboard; only such an app may send data back to the chat. */
    data class Keyboard(override val botId: Long, val url: String, val buttonText: String) : WebAppSource
    data class Link(
        override val botId: Long, val shortName: String, val start: String, val mode: TdApi.WebAppOpenMode?, val writeAccess: Boolean
    ) : WebAppSource
    data class Main(override val botId: Long, val start: String, val mode: TdApi.WebAppOpenMode?) : WebAppSource
}

internal data class RunningWebApp(
    val number: Int, val source: WebAppSource, val botName: String, val launchId: Long, val url: String, val sameOriginOnly: Boolean
)

internal data class InviteOffer(
    val link: String, val title: String, val description: String, val members: Int, val request: Boolean, val channel: Boolean, val paid: Boolean
)

internal sealed interface WebAppStage {
    /** The first start of an app of this bot: the user must know that it gets their account data. */
    data class Confirm(val source: WebAppSource, val botName: String, val asksToWrite: Boolean) : WebAppStage
    data class Loading(val botName: String) : WebAppStage
    data class Running(val app: RunningWebApp) : WebAppStage
}

/** Mini apps of bots and links that lead to something inside this app. One per account. */
internal class WebApps(private val context: Context, private val client: TdClient, private val scope: CoroutineScope) {
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val preferences by lazy { context.getSharedPreferences(client.slot.localName(PREFERENCES), Context.MODE_PRIVATE) }
    val demo = client.slot.environment == TdEnvironment.Demo

    private val mutableStage = MutableStateFlow<WebAppStage?>(null)
    val stage = mutableStage.asStateFlow()
    private val mutableInvite = MutableStateFlow<InviteOffer?>(null)
    val invite = mutableInvite.asStateFlow()
    private val chatRequests = Channel<MessageRef>(Channel.CONFLATED)

    /** Chats to open for followed links. */
    val openChats = chatRequests.receiveAsFlow()
    private val draftRequests = Channel<String>(Channel.CONFLATED)

    /** Texts that followed links offer to send ("t.me/share"). */
    val sharedTexts = draftRequests.receiveAsFlow()
    private val noticeChannel = Channel<Int>(Channel.BUFFERED)
    val notices = noticeChannel.receiveAsFlow()

    /** Parameter for the next Start of a bot, by its chat. */
    private val mutableStarts = MutableStateFlow<Map<Long, String>>(emptyMap())
    val starts = mutableStarts.asStateFlow()

    private var opening: Job? = null
    private var number = 0

    @Volatile
    private var theme = TdApi.ThemeParameters()

    init {
        // A message sent through the app ends it (updateWebAppMessageSent).
        scope.launch {
            client.updates.collect { update ->
                if (update is TdApi.UpdateWebAppMessageSent && running()?.launchId == update.webAppLaunchId) close()
            }
        }
    }

    fun setTheme(parameters: TdApi.ThemeParameters) {
        theme = parameters
    }

    fun running(): RunningWebApp? = (stage.value as? WebAppStage.Running)?.app

    fun startUsed(chatId: Long) = mutableStarts.update { it - chatId }

    fun open(source: WebAppSource, asksToWrite: Boolean = false, skipConfirmation: Boolean = false) {
        opening?.cancel()
        opening = scope.launch {
            try {
                val bot = client.send(TdApi.GetUser(source.botId))
                val name = bot.displayName().ifBlank { context.getString(R.string.bot_name_fallback) }
                if (!bot.restrictionInfo?.restrictionReason.isNullOrBlank()) {
                    noticeChannel.trySend(R.string.web_app_restricted)
                    return@launch
                }
                val known = withContext(io) { preferences.getBoolean(source.botId.toString(), false) }
                if (asksToWrite || !known && !skipConfirmation) {
                    mutableStage.value = WebAppStage.Confirm(source, name, asksToWrite)
                } else launch(source, name)
            } catch (_: TdException) {
                noticeChannel.trySend(R.string.web_app_error)
            }
        }
    }

    fun confirm(stage: WebAppStage.Confirm, allowWrite: Boolean) {
        val source = stage.source
        opening?.cancel()
        opening = scope.launch {
            withContext(io) { preferences.edit().putBoolean(source.botId.toString(), true).apply() }
            launch(if (source is WebAppSource.Link) source.copy(writeAccess = allowWrite) else source, stage.botName)
        }
    }

    private suspend fun launch(source: WebAppSource, name: String) {
        closeLaunch()
        mutableStage.value = WebAppStage.Loading(name)
        fun parameters(mode: TdApi.WebAppOpenMode? = null) = TdApi.WebAppOpenParameters(theme, "android", mode)
        try {
            var launchId = 0L
            val url = when (source) {
                is WebAppSource.Button -> client.send(TdApi.OpenWebApp(
                    source.chatId, source.botId, source.url, source.topic,
                    source.replyTo?.let { TdApi.InputMessageReplyToMessage(it, null, 0, "") }, parameters()
                )).also { launchId = it.launchId }.url
                is WebAppSource.Keyboard -> client.send(TdApi.GetWebAppUrl(source.botId, source.url, parameters()))
                is WebAppSource.Link -> client.send(TdApi.GetWebAppLinkUrl(
                    0L, source.botId, source.shortName, source.start, source.writeAccess, parameters(source.mode)
                ))
                is WebAppSource.Main -> client.send(TdApi.GetMainWebApp(0L, source.botId, source.start, parameters(source.mode))).url
            }
            mutableStage.value = WebAppStage.Running(RunningWebApp(++number, source, name, launchId, url.url, url.requireSameOrigin))
        } catch (failure: TdException) {
            // The address carries the user's sign-in data, so only the code may reach the log.
            Log.w("WebApps", "Could not open a mini app: ${failure.code}")
            mutableStage.value = null
            noticeChannel.trySend(R.string.web_app_error)
        }
    }

    fun close() {
        opening?.cancel()
        closeLaunch()
        mutableStage.value = null
    }

    private fun closeLaunch() {
        val id = running()?.launchId?.takeIf { it != 0L } ?: return
        scope.launch {
            try {
                client.send(TdApi.CloseWebApp(id))
            } catch (_: TdException) {
                // The launch has expired by itself.
            }
        }
    }

    suspend fun sendData(app: RunningWebApp, data: String): Boolean {
        val source = app.source as? WebAppSource.Keyboard ?: return false
        return request { client.send(TdApi.SendWebAppData(source.botId, source.buttonText, data)) } != null
    }

    suspend fun customMethod(app: RunningWebApp, method: String, params: String): Result<String> = try {
        Result.success(client.send(TdApi.SendWebAppCustomRequest(app.source.botId, method, params)).result)
    } catch (failure: TdException) {
        Result.failure(failure)
    }

    suspend fun canWrite(app: RunningWebApp): Boolean = request { client.send(TdApi.CanBotSendMessages(app.source.botId)) } != null

    suspend fun allowWriting(app: RunningWebApp): Boolean =
        request { client.send(TdApi.AllowBotToSendMessages(app.source.botId)) } != null

    /** Sends the user's own contact to the bot, which is how Telegram apps share the number. */
    suspend fun sharePhone(app: RunningWebApp): Boolean = request {
        val me = client.send(TdApi.GetMe())
        val chat = client.send(TdApi.CreatePrivateChat(app.source.botId, false))
        val contact = TdApi.Contact(me.phoneNumber, me.firstName, me.lastName, "", me.id)
        client.send(TdApi.SendMessage(chat.id, null, null, null, null, TdApi.InputMessageContact(contact)))
    } != null

    /**
     * Opens what a t.me or tg: link leads to if that is something this app can show.
     * On false the caller offers the link to other apps.
     */
    suspend fun openLink(url: String): Boolean = request {
        when (val link = client.send(TdApi.GetInternalLinkType(url))) {
            is TdApi.InternalLinkTypeWebApp -> {
                val bot = bot(link.botUsername) ?: return@request false
                val found = client.send(TdApi.SearchWebApp(bot.id, link.webAppShortName))
                open(
                    WebAppSource.Link(bot.id, link.webAppShortName, link.startParameter, link.mode, writeAccess = false),
                    found.requestWriteAccess, found.skipConfirmation
                )
                true
            }
            is TdApi.InternalLinkTypeMainWebApp -> {
                val bot = bot(link.botUsername)?.takeIf { (it.type as TdApi.UserTypeBot).hasMainWebApp } ?: return@request false
                open(WebAppSource.Main(bot.id, link.startParameter, link.mode))
                true
            }
            is TdApi.InternalLinkTypeBotStart -> {
                val chat = client.send(TdApi.SearchPublicChat(link.botUsername))
                if (link.startParameter.isNotEmpty()) mutableStarts.update { it + (chat.id to link.startParameter) }
                show(MessageRef(chat.id, 0L))
            }
            is TdApi.InternalLinkTypePublicChat -> show(MessageRef(client.send(TdApi.SearchPublicChat(link.chatUsername)).id, 0L))
            is TdApi.InternalLinkTypeUserPhoneNumber -> showUser(client.send(TdApi.SearchUserByPhoneNumber(link.phoneNumber, false)))
            is TdApi.InternalLinkTypeUserToken -> showUser(client.send(TdApi.SearchUserByToken(link.token)))
            is TdApi.InternalLinkTypeMessageDraft -> link.text.text.isNotBlank() && draftRequests.trySend(link.text.text).isSuccess
            is TdApi.InternalLinkTypeMessage -> {
                val info = client.send(TdApi.GetMessageLinkInfo(link.url))
                if (info.chatId == 0L) false else show(MessageRef(info.chatId, info.message?.id ?: 0L))
            }
            is TdApi.InternalLinkTypeChatInvite -> {
                val info = client.send(TdApi.CheckChatInviteLink(link.inviteLink))
                if (info.chatId != 0L && info.accessibleFor == 0) show(MessageRef(info.chatId, 0L)) else {
                    mutableInvite.value = InviteOffer(
                        link.inviteLink, info.title, info.description.orEmpty(), info.memberCount, info.createsJoinRequest,
                        info.type is TdApi.InviteLinkChatTypeChannel, info.subscriptionInfo?.canReuse == false
                    )
                    true
                }
            }
            else -> false
        }
    } == true

    private suspend fun bot(username: String): TdApi.User? {
        val peer = client.send(TdApi.SearchPublicChat(username)).type as? TdApi.ChatTypePrivate ?: return null
        return client.send(TdApi.GetUser(peer.userId)).takeIf { it.type is TdApi.UserTypeBot }
    }

    private suspend fun showUser(user: TdApi.User): Boolean =
        show(MessageRef(client.send(TdApi.CreatePrivateChat(user.id, false)).id, 0L))

    private fun show(target: MessageRef): Boolean {
        close()
        chatRequests.trySend(target)
        return true
    }

    fun dismissInvite() {
        mutableInvite.value = null
    }

    fun join(offer: InviteOffer) {
        mutableInvite.value = null
        scope.launch {
            val notice = try {
                when (val result = client.send(TdApi.JoinChatByInviteLink(offer.link))) {
                    is TdApi.ChatJoinResultSuccess -> {
                        show(MessageRef(result.chatId, 0L))
                        null
                    }
                    is TdApi.ChatJoinResultRequestSent -> R.string.invite_request_sent
                    is TdApi.ChatJoinResultDeclined -> R.string.invite_declined
                    else -> R.string.invite_bot_approval
                }
            } catch (_: TdException) {
                R.string.invite_error
            }
            notice?.let(noticeChannel::trySend)
        }
    }

    private inline fun <T> request(block: () -> T): T? = try {
        block()
    } catch (_: TdException) {
        null
    }

    companion object {
        const val PREFERENCES = "web_apps"

        /** Pages of mini apps keep cookies and storage that all accounts share, so removing one account clears them. */
        fun wipePages(context: Context, slot: AccountSlot) {
            if (context.getSharedPreferences(slot.localName(PREFERENCES), Context.MODE_PRIVATE).all.isEmpty()) return
            context.mainExecutor.execute {
                WebStorage.getInstance().deleteAllData()
                CookieManager.getInstance().removeAllCookies(null)
            }
        }
    }
}

private val telegramHosts = setOf("t.me", "telegram.me", "telegram.dog")

/** Links Telegram itself owns: this app tries them before any other. */
internal fun isInternalLink(url: String): Boolean {
    if (url.startsWith("tg:", ignoreCase = true)) return true
    val origin = webOrigin(url) ?: return false
    val host = origin.substringAfter("://").substringBefore(':')
    return host in telegramHosts || host.endsWith(".t.me")
}
