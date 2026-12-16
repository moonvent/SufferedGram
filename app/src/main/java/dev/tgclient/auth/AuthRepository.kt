package dev.tgclient.auth

import dev.tgclient.R
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Immutable
import dev.tgclient.BuildConfig
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

@Immutable
sealed interface AuthStep {
    data object Starting : AuthStep
    data object MissingCredentials : AuthStep
    data object Phone : AuthStep
    data class Code(
        val destination: String,
        val phone: String,
        val length: Int = 0,
        val numeric: Boolean = true,
        val instruction: String = ""
    ) : AuthStep

    data class Password(val hint: String) : AuthStep
    data object Ready : AuthStep
    data object SigningOut : AuthStep
    data class Unsupported(val message: String) : AuthStep
}

@Immutable
data class AuthState(val step: AuthStep, val busy: Boolean = false, val error: String? = null)

class AuthRepository(
    private val context: Context,
    private val client: TdClient,
    private val scope: CoroutineScope
) {
    private val hasCredentials = BuildConfig.TG_API_ID > 0 && BuildConfig.TG_API_HASH.isNotBlank()
    private val mutableState = MutableStateFlow(
        AuthState(if (hasCredentials) AuthStep.Starting else AuthStep.MissingCredentials)
    )
    val state = mutableState.asStateFlow()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                if (update is TdApi.UpdateAuthorizationState) handle(update.authorizationState)
            }
        }
    }

    internal fun start() {
        if (hasCredentials) scope.launch { openClient() }
    }

    private fun openClient() {
        publish(AuthStep.Starting)
        try {
            client.start()
        } catch (error: TdException) {
            mutableState.value = AuthState(AuthStep.Starting, error = context.getString(R.string.request_error, error.code))
        } catch (_: LinkageError) {
            mutableState.value = AuthState(AuthStep.Starting, error = context.getString(R.string.auth_tdlib_load_error))
        }
    }

    private fun publish(step: AuthStep) {
        mutableState.value = AuthState(step)
    }

    private fun handle(state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                publish(AuthStep.Starting)
                request<AuthStep.Starting>(parameters())
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> publish(AuthStep.Phone)
            is TdApi.AuthorizationStateWaitCode -> {
                when (state.codeInfo.type) {
                    is TdApi.AuthenticationCodeTypeFirebaseAndroid,
                    is TdApi.AuthenticationCodeTypeFirebaseIos -> unsupported(
                        context.getString(R.string.auth_device_verification)
                    )
                    else -> publish(codeStep(state.codeInfo))
                }
            }
            is TdApi.AuthorizationStateWaitPassword -> publish(AuthStep.Password(state.passwordHint))
            is TdApi.AuthorizationStateReady -> publish(AuthStep.Ready)
            is TdApi.AuthorizationStateLoggingOut,
            is TdApi.AuthorizationStateClosing -> publish(AuthStep.SigningOut)
            is TdApi.AuthorizationStateClosed -> scope.launch { openClient() }
            is TdApi.AuthorizationStateWaitRegistration -> unsupported(
                context.getString(R.string.auth_registration)
            )
            is TdApi.AuthorizationStateWaitEmailAddress -> unsupported(
                context.getString(R.string.auth_email_address)
            )
            is TdApi.AuthorizationStateWaitEmailCode -> unsupported(
                context.getString(R.string.auth_email_code)
            )
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> unsupported(
                context.getString(R.string.auth_other_device)
            )
            else -> unsupported(context.getString(R.string.auth_unsupported))
        }
    }

    private fun unsupported(message: String) = publish(AuthStep.Unsupported(message))

    private fun parameters() = TdApi.SetTdlibParameters().apply {
        databaseDirectory = File(context.filesDir, "td").absolutePath
        filesDirectory = File(context.filesDir, "td_files").absolutePath
        databaseEncryptionKey = ByteArray(0)
        useFileDatabase = true
        useChatInfoDatabase = true
        useMessageDatabase = true
        useSecretChats = false
        apiId = BuildConfig.TG_API_ID
        apiHash = BuildConfig.TG_API_HASH
        systemLanguageCode = Locale.getDefault().language.ifBlank { "en" }
        deviceModel = Build.MODEL
        systemVersion = Build.VERSION.RELEASE
        applicationVersion = BuildConfig.VERSION_NAME
    }

    private fun codeStep(info: TdApi.AuthenticationCodeInfo): AuthStep.Code {
        val phone = info.phoneNumber
        return when (val type = info.type) {
            is TdApi.AuthenticationCodeTypeTelegramMessage ->
                AuthStep.Code(context.getString(R.string.auth_code_telegram), phone, type.length)
            is TdApi.AuthenticationCodeTypeSms ->
                AuthStep.Code(context.getString(R.string.auth_code_sms), phone, type.length)
            is TdApi.AuthenticationCodeTypeSmsWord ->
                AuthStep.Code(
                    context.getString(R.string.auth_code_word),
                    phone,
                    numeric = false,
                    instruction = type.firstLetter.takeIf { it.isNotBlank() }
                        ?.let { context.getString(R.string.auth_first_letter, it) }.orEmpty()
                )
            is TdApi.AuthenticationCodeTypeSmsPhrase ->
                AuthStep.Code(
                    context.getString(R.string.auth_code_phrase),
                    phone,
                    numeric = false,
                    instruction = type.firstWord.takeIf { it.isNotBlank() }
                        ?.let { context.getString(R.string.auth_first_word, it) }.orEmpty()
                )
            is TdApi.AuthenticationCodeTypeCall ->
                AuthStep.Code(context.getString(R.string.auth_code_call), phone, type.length)
            is TdApi.AuthenticationCodeTypeMissedCall ->
                AuthStep.Code(
                    context.getString(R.string.auth_code_missed_call), phone, type.length
                )
            is TdApi.AuthenticationCodeTypeFlashCall ->
                AuthStep.Code(context.getString(R.string.auth_code_flash_call), phone)
            is TdApi.AuthenticationCodeTypeFragment ->
                AuthStep.Code(context.getString(R.string.auth_code_fragment), phone, type.length, instruction = type.url)
            else -> AuthStep.Code(context.getString(R.string.auth_code_prompt), phone)
        }
    }

    fun submitPhone(digits: String) =
        request<AuthStep.Phone>(TdApi.SetAuthenticationPhoneNumber("+$digits", null))

    fun submitCode(code: String) = request<AuthStep.Code>(TdApi.CheckAuthenticationCode(code))

    fun submitPassword(password: String) =
        request<AuthStep.Password>(TdApi.CheckAuthenticationPassword(password))

    fun logout() = request<AuthStep.Ready>(TdApi.LogOut())

    private inline fun <reified Step : AuthStep> request(function: TdApi.Function<TdApi.Ok>) {
        scope.launch {
            val current = mutableState.value
            if (current.step !is Step || current.busy) return@launch
            val pending = current.copy(busy = true, error = null)
            mutableState.value = pending
            try {
                client.send(function)
            } catch (error: TdException) {
                if (mutableState.value === pending) {
                    mutableState.value = current.copy(error = context.getString(R.string.request_error, error.code))
                }
            }
        }
    }
}
