package dev.tgclient.demo

import dev.tgclient.td.TdException
import org.drinkless.tdlib.TdApi.*
import org.drinkless.tdlib.TdApi.Function

/** The account's server-side settings in the demo. They last until the app restarts, and any code is accepted. */
internal class DemoAccount(private val now: () -> Int, private val emit: (Update) -> Unit, private val me: () -> User) {
    var birthdate: Birthdate? = Birthdate(14, 5, 1994)
        private set
    var personalChat = 0L
        private set

    private val privacy = mutableMapOf<Int, UserPrivacySettingRules>()
    private var showReadDate = true
    private var newChats = NewChatPrivacySettings(true, 0)
    private var accountTtl = 548
    private var autoDelete = 0
    private var password = ""
    private var hint = ""
    private var recoveryEmail = ""
    private var pendingEmail = ""
    private var resetDate = 0
    private var newPhone = ""
    private var loginEmail = "alex@example.com"
    private var pendingLoginEmail = ""
    private var sessionTtl = 183
    private val sessions by lazy { demoSessions(now()).toMutableList() }

    /** Null means that the request is not about the account. */
    fun respond(function: Function<*>): Object? = when (function) {
        is SetUsername -> {
            me().usernames = if (function.username.isEmpty()) null
                else Usernames(arrayOf(function.username), emptyArray(), function.username, emptyArray(), "")
            done(UpdateUser(me()))
        }
        is SetBirthdate -> done { birthdate = function.birthdate }
        is SetPersonalChat -> done { personalChat = function.chatId }
        is SendPhoneNumberCode -> {
            newPhone = function.phoneNumber.filter(Char::isDigit).ifEmpty { fail("PHONE_NUMBER_INVALID") }
            phoneCode()
        }
        is ResendPhoneNumberCode -> phoneCode()
        is CheckPhoneNumberCode -> {
            me().phoneNumber = newPhone
            done(UpdateUser(me()))
        }

        is GetUserPrivacySettingRules -> privacy[function.setting.constructor]
            ?: UserPrivacySettingRules(arrayOf(UserPrivacySettingRuleAllowAll()))
        is SetUserPrivacySettingRules -> done { privacy[function.setting.constructor] = function.rules }
        is GetReadDatePrivacySettings -> ReadDatePrivacySettings(showReadDate)
        is SetReadDatePrivacySettings -> done { showReadDate = function.settings.showReadDate }
        is GetNewChatPrivacySettings -> newChats
        is SetNewChatPrivacySettings -> done { newChats = function.settings }
        is GetAccountTtl -> AccountTtl(accountTtl)
        is SetAccountTtl -> done { accountTtl = function.ttl.days }
        is GetDefaultMessageAutoDeleteTime -> MessageAutoDeleteTime(autoDelete)
        is SetDefaultMessageAutoDeleteTime -> done { autoDelete = function.messageAutoDeleteTime.time }
        is SetChatMessageAutoDeleteTime -> Ok()

        is GetPasswordState -> passwordState()
        is SetPassword -> {
            require(function.oldPassword)
            password = function.newPassword
            hint = function.newHint
            if (password.isEmpty()) {
                recoveryEmail = ""
                pendingEmail = ""
            } else if (function.setRecoveryEmailAddress) pendingEmail = function.newRecoveryEmailAddress
            passwordState()
        }
        is SetRecoveryEmailAddress -> {
            require(function.password)
            pendingEmail = function.newRecoveryEmailAddress
            passwordState()
        }
        is CheckRecoveryEmailAddressCode -> {
            recoveryEmail = pendingEmail
            pendingEmail = ""
            passwordState()
        }
        is ResendRecoveryEmailAddressCode -> passwordState()
        is CancelRecoveryEmailAddressVerification -> {
            pendingEmail = ""
            passwordState()
        }
        is RequestPasswordRecovery -> emailCode(recoveryEmail)
        is RecoverPassword -> {
            password = function.newPassword
            hint = function.newHint
            passwordState()
        }
        is ResetPassword -> {
            resetDate = now() + 86_400 * 7
            ResetPasswordResultPending(resetDate)
        }
        is CancelPasswordReset -> done { resetDate = 0 }
        is SetLoginEmailAddress -> {
            pendingLoginEmail = function.newLoginEmailAddress
            emailCode(pendingLoginEmail)
        }
        is ResendLoginEmailAddressCode -> emailCode(pendingLoginEmail)
        is CheckLoginEmailAddressCode -> done { loginEmail = pendingLoginEmail }

        is GetActiveSessions -> Sessions(sessions.toTypedArray(), sessionTtl)
        is TerminateSession -> done { sessions.removeAll { it.id == function.sessionId && !it.isCurrent } }
        is TerminateAllOtherSessions -> done { sessions.removeAll { !it.isCurrent } }
        is ConfirmSession -> done { sessions.filter { it.id == function.sessionId }.forEach { it.isUnconfirmed = false } }
        is ToggleSessionCanAcceptCalls ->
            done { sessions.filter { it.id == function.sessionId }.forEach { it.canAcceptCalls = function.canAcceptCalls } }
        is SetInactiveSessionTtl -> done { sessionTtl = function.inactiveSessionTtlDays }

        is GetPremiumState -> PremiumState(formatted(), emptyArray(), emptyArray(), emptyArray())
        is GetPremiumFeatures -> PremiumFeatures(
            arrayOf(
                PremiumFeatureIncreasedLimits(), PremiumFeatureIncreasedUploadFileSize(), PremiumFeatureImprovedDownloadSpeed(),
                PremiumFeatureVoiceRecognition(), PremiumFeatureDisabledAds()
            ),
            arrayOf(
                PremiumLimit(PremiumLimitTypeChatFolderCount(), 10, 20), PremiumLimit(PremiumLimitTypePinnedChatCount(), 5, 10),
                PremiumLimit(PremiumLimitTypeCaptionLength(), 1024, 4096)
            ),
            null
        )
        is GetStarTransactions -> StarTransactions(StarAmount(250, 0), arrayOf(
            StarTransaction("demo-3", StarAmount(-50, 0), false, now() - 3600, StarTransactionTypePaidMessageSend(DemoAlex, 5)),
            StarTransaction("demo-2", StarAmount(200, 0), false, now() - 86_400, StarTransactionTypeUserDeposit(DemoAlex, null)),
            StarTransaction("demo-1", StarAmount(100, 0), false, now() - 86_400 * 9, StarTransactionTypeGooglePlayDeposit())
        ), "")
        else -> null
    }

    private fun passwordState() = PasswordState(
        password.isNotEmpty(), hint, recoveryEmail.isNotEmpty(), false, pendingEmail.takeIf(String::isNotEmpty)?.let(::emailCode),
        masked(loginEmail), resetDate
    )

    private fun phoneCode() = AuthenticationCodeInfo(newPhone, AuthenticationCodeTypeSms(5), null, 60)
    private fun emailCode(email: String) = EmailAddressAuthenticationCodeInfo(masked(email), 6)

    private fun masked(email: String): String =
        if ('@' in email) email.take(1) + "***@" + email.substringAfter('@') else fail("EMAIL_INVALID")

    private fun require(given: String) {
        if (given != password) fail("PASSWORD_HASH_INVALID")
    }

    private fun done(change: () -> Unit): Ok = Ok().also { change() }
    private fun done(update: Update): Ok = Ok().also { emit(update) }
    private fun fail(code: String): Nothing = throw TdException(400, code)
}

private fun demoSessions(now: Int) = listOf(
    demoSession(1, "Android phone", SessionDeviceTypeAndroid(), now, now - 86_400 * 40).apply { isCurrent = true },
    demoSession(2, "Laptop", SessionDeviceTypeLinux(), now - 3600, now - 86_400 * 12),
    demoSession(3, "Tablet", SessionDeviceTypeAndroid(), now - 600, now - 600).apply { isUnconfirmed = true }
)

private fun demoSession(id: Long, model: String, type: SessionDeviceType, active: Int, signedIn: Int) = Session().apply {
    this.id = id
    deviceModel = model
    deviceType = type
    applicationName = "Demo"
    applicationVersion = "1.0"
    platform = ""
    systemVersion = ""
    canAcceptCalls = true
    lastActiveDate = active
    logInDate = signedIn
    ipAddress = "192.0.2.$id"
    location = ""
}
