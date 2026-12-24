package dev.tgclient.account

import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.drinkless.tdlib.TdApi

/** Everything the privacy page shows at once. A setting whose rules did not load is absent from [rules]. */
internal data class PrivacyState(
    val rules: Map<PrivacySetting, PrivacyRules>,
    val showReadDate: Boolean?,
    val newChats: TdApi.NewChatPrivacySettings?,
    val canLimitNewChats: Boolean,
    val accountTtl: Int?
)

internal class LoginEmailState(val pattern: String, val available: Boolean)

internal class BlockedPage(val ids: List<Long>, val total: Int, val next: Int)

internal class StarsPage(val balance: TdApi.StarAmount, val transactions: List<TdApi.StarTransaction>, val next: String)

internal class PremiumPage(val state: TdApi.PremiumState, val features: TdApi.PremiumFeatures, val active: Boolean)

/** The account's settings on the server. Failures come out as [TdException], for the page to explain. */
internal class AccountControls(private val client: TdClient, private val scope: CoroutineScope) {
    suspend fun privacy(): PrivacyState = coroutineScope {
        val rules = PrivacySetting.entries.map { setting ->
            async { optional { setting to PrivacyRules.from(client.send(TdApi.GetUserPrivacySettingRules(setting.td()))) } }
        }
        val readDate = async { optional { client.send(TdApi.GetReadDatePrivacySettings()).showReadDate } }
        val newChats = async { optional { client.send(TdApi.GetNewChatPrivacySettings()) } }
        val canLimit = async { option("can_set_new_chat_privacy_settings") }
        val ttl = async { optional { client.send(TdApi.GetAccountTtl()).days } }
        val loaded = rules.awaitAll().filterNotNull().toMap()
        // Without a single answer there is no connection, and an empty page would only confuse.
        if (loaded.isEmpty()) throw TdException(500, "Privacy settings are unavailable")
        PrivacyState(loaded, readDate.await(), newChats.await(), canLimit.await(), ttl.await())
    }

    suspend fun setPrivacy(setting: PrivacySetting, rules: PrivacyRules) =
        change { client.send(TdApi.SetUserPrivacySettingRules(setting.td(), rules.toTd())) }

    suspend fun setShowReadDate(show: Boolean) =
        change { client.send(TdApi.SetReadDatePrivacySettings(TdApi.ReadDatePrivacySettings(show))) }

    suspend fun setNewChats(settings: TdApi.NewChatPrivacySettings) = change { client.send(TdApi.SetNewChatPrivacySettings(settings)) }

    suspend fun setAccountTtl(days: Int) = change { client.send(TdApi.SetAccountTtl(TdApi.AccountTtl(days))) }

    suspend fun autoDelete(): Int = client.send(TdApi.GetDefaultMessageAutoDeleteTime()).time

    suspend fun setAutoDelete(seconds: Int) =
        change { client.send(TdApi.SetDefaultMessageAutoDeleteTime(TdApi.MessageAutoDeleteTime(seconds))) }

    /** Sets the timer in chats that already exist and returns how many refused it. */
    suspend fun setAutoDeleteIn(chats: Collection<Long>, seconds: Int): Int = scope.async {
        chats.count { optional { client.send(TdApi.SetChatMessageAutoDeleteTime(it, seconds)) } == null }
    }.await()

    suspend fun password(): TdApi.PasswordState = client.send(TdApi.GetPasswordState())

    /** Changes the password, and the recovery email too unless [email] is null. An empty [new] turns the password off. */
    suspend fun setPassword(old: String, new: String, hint: String, email: String?): TdApi.PasswordState =
        client.send(TdApi.SetPassword(old, new, hint, email != null, email.orEmpty()))

    suspend fun setRecoveryEmail(password: String, email: String): TdApi.PasswordState =
        client.send(TdApi.SetRecoveryEmailAddress(password, email))

    suspend fun confirmRecoveryEmail(code: String): TdApi.PasswordState = client.send(TdApi.CheckRecoveryEmailAddressCode(code))
    suspend fun resendRecoveryEmail(): TdApi.PasswordState = client.send(TdApi.ResendRecoveryEmailAddressCode())
    suspend fun cancelRecoveryEmail(): TdApi.PasswordState = client.send(TdApi.CancelRecoveryEmailAddressVerification())
    suspend fun requestRecovery(): TdApi.EmailAddressAuthenticationCodeInfo = client.send(TdApi.RequestPasswordRecovery())

    suspend fun recoverPassword(code: String, new: String, hint: String): TdApi.PasswordState =
        client.send(TdApi.RecoverPassword(code, new, hint))

    suspend fun resetPassword(): TdApi.ResetPasswordResult = client.send(TdApi.ResetPassword())
    suspend fun cancelReset() = change { client.send(TdApi.CancelPasswordReset()) }

    suspend fun loginEmail(): LoginEmailState {
        val pattern = client.send(TdApi.GetPasswordState()).loginEmailAddressPattern.orEmpty()
        return LoginEmailState(pattern, pattern.isNotEmpty() || optional { client.send(TdApi.IsLoginEmailAddressRequired()) } != null)
    }

    suspend fun setLoginEmail(email: String): TdApi.EmailAddressAuthenticationCodeInfo = client.send(TdApi.SetLoginEmailAddress(email))
    suspend fun resendLoginEmail(): TdApi.EmailAddressAuthenticationCodeInfo = client.send(TdApi.ResendLoginEmailAddressCode())

    suspend fun confirmLoginEmail(code: String) =
        change { client.send(TdApi.CheckLoginEmailAddressCode(TdApi.EmailAddressAuthenticationCode(code))) }

    suspend fun blocked(offset: Int): BlockedPage {
        val page = client.send(TdApi.GetBlockedMessageSenders(TdApi.BlockListMain(), offset, 100))
        return BlockedPage(page.senders.map(::senderId), page.totalCount, offset + page.senders.size)
    }

    suspend fun setBlocked(id: Long, blocked: Boolean) = change {
        val sender = if (id > 0) TdApi.MessageSenderUser(id) else TdApi.MessageSenderChat(id)
        client.send(TdApi.SetMessageSenderBlockList(sender, if (blocked) TdApi.BlockListMain() else null))
    }

    suspend fun sessions(): TdApi.Sessions = client.send(TdApi.GetActiveSessions())
    suspend fun terminate(session: Long) = change { client.send(TdApi.TerminateSession(session)) }
    suspend fun terminateOthers() = change { client.send(TdApi.TerminateAllOtherSessions()) }
    suspend fun confirm(session: Long) = change { client.send(TdApi.ConfirmSession(session)) }
    suspend fun setSessionTtl(days: Int) = change { client.send(TdApi.SetInactiveSessionTtl(days)) }
    suspend fun setAcceptsCalls(session: Long, accepts: Boolean) =
        change { client.send(TdApi.ToggleSessionCanAcceptCalls(session, accepts)) }

    suspend fun premium(): PremiumPage = PremiumPage(
        client.send(TdApi.GetPremiumState()), client.send(TdApi.GetPremiumFeatures(TdApi.PremiumSourceSettings())),
        client.send(TdApi.GetMe()).isPremium
    )

    suspend fun link(type: TdApi.InternalLinkType): String = client.send(TdApi.GetInternalLink(type, false)).url

    suspend fun stars(offset: String): StarsPage {
        val me = TdApi.MessageSenderUser(client.send(TdApi.GetMe()).id)
        val page = client.send(TdApi.GetStarTransactions(me, "", null, offset, 50))
        return StarsPage(page.starAmount, page.transactions.toList(), page.nextOffset)
    }

    private suspend fun option(name: String): Boolean =
        (optional { client.send(TdApi.GetOption(name)) } as? TdApi.OptionValueBoolean)?.value == true

    // A change that was sent is finished even if the page is closed meanwhile.
    private suspend fun change(action: suspend () -> Unit) = scope.async { action() }.await()

    private suspend fun <T : Any> optional(action: suspend () -> T): T? = try {
        action()
    } catch (_: TdException) {
        null
    }
}

internal fun senderId(sender: TdApi.MessageSender): Long = when (sender) {
    is TdApi.MessageSenderUser -> sender.userId
    is TdApi.MessageSenderChat -> sender.chatId
    else -> 0L
}
