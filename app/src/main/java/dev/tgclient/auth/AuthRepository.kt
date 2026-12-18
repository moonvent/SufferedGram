package dev.tgclient.auth

import dev.tgclient.R
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Immutable
import dev.tgclient.BuildConfig
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdException
import dev.tgclient.td.normalizePhoneNumber
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    data class Registration(val terms: String, val minAge: Int) : AuthStep
    data object Ready : AuthStep
    data object SigningOut : AuthStep
    data class Unsupported(val message: String) : AuthStep
}

@Immutable
internal data class AuthState(
    val step: AuthStep,
    val busy: Boolean = false,
    val error: String? = null,
    internal val environment: TdEnvironment = TdEnvironment.Production
)

class AuthRepository internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val prepareClient: suspend (TdEnvironment) -> TdClient
) {
    private val hasCredentials = BuildConfig.TG_API_ID > 0 && BuildConfig.TG_API_HASH.isNotBlank()
    private val mutableState = MutableStateFlow(
        AuthState(if (hasCredentials) AuthStep.Starting else AuthStep.MissingCredentials)
    )
    internal val state = mutableState.asStateFlow()

    private data class ServerSwitch(val environment: TdEnvironment, val phone: String? = null)

    private val preferences by lazy { context.getSharedPreferences("td_environment", Context.MODE_PRIVATE) }
    private lateinit var client: TdClient
    private var clientStarted = false
    private var updates: Job? = null
    private var switchAfterClose: ServerSwitch? = null
    private var phoneAfterOpen: String? = null
    private var startupError: String? = null

    internal fun start() {
        if (hasCredentials) scope.launch {
            val environment = withContext(Dispatchers.IO) {
                TdEnvironment.fromKey(preferences.getString("tdEnvironment", null))
            }
            openClient(environment)
        }
    }

    private suspend fun openClient(environment: TdEnvironment) {
        mutableState.value = AuthState(AuthStep.Starting, environment = environment)
        clientStarted = false
        try {
            updates?.cancel()
            client = prepareClient(environment)
            updates = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                client.updates.collect { update ->
                    if (update is TdApi.UpdateAuthorizationState) handle(update.authorizationState)
                }
            }
            client.start()
            clientStarted = true
        } catch (error: TdException) {
            publish(AuthStep.Starting, context.getString(R.string.request_error, error.code))
        } catch (_: LinkageError) {
            publish(AuthStep.Starting, context.getString(R.string.auth_tdlib_load_error))
        }
    }

    private fun publish(step: AuthStep, error: String? = null) {
        val restoredError = startupError.takeUnless { step == AuthStep.Starting || step == AuthStep.SigningOut }
        if (restoredError != null) startupError = null
        mutableState.value = AuthState(step, error = error ?: restoredError, environment = mutableState.value.environment)
    }

    private fun handle(state: TdApi.AuthorizationState) {
        val phone = phoneAfterOpen
        if (phone != null && state !is TdApi.AuthorizationStateWaitTdlibParameters) {
            phoneAfterOpen = null
            // TDLib can restore an unfinished login when this environment was used before.
            when (state) {
                is TdApi.AuthorizationStateWaitPhoneNumber, is TdApi.AuthorizationStateWaitCode,
                is TdApi.AuthorizationStateWaitRegistration, is TdApi.AuthorizationStateWaitPassword,
                is TdApi.AuthorizationStateWaitEmailAddress, is TdApi.AuthorizationStateWaitEmailCode,
                is TdApi.AuthorizationStateWaitPremiumPurchase -> {
                    publish(AuthStep.Phone)
                    val current = mutableState.value
                    val pending = current.copy(busy = true)
                    mutableState.value = pending
                    scope.launch { sendRequest(phoneRequest(phone), current, pending) }
                    return
                }
            }
        }
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                publish(AuthStep.Starting)
                scope.launch { requestNow<AuthStep.Starting>(parameters(client.environment)) }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> publish(AuthStep.Phone)
            is TdApi.AuthorizationStateWaitCode -> {
                when (state.codeInfo.type) {
                    is TdApi.AuthenticationCodeTypeFirebaseAndroid,
                    is TdApi.AuthenticationCodeTypeFirebaseIos -> unsupported(
                        context.getString(R.string.auth_device_verification)
                    )
                    else -> {
                        val step = codeStep(state.codeInfo)
                        publish(if (client.environment == TdEnvironment.Test) {
                            step.copy(destination = context.getString(R.string.auth_code_test))
                        } else step)
                    }
                }
            }
            is TdApi.AuthorizationStateWaitPassword -> publish(AuthStep.Password(state.passwordHint))
            is TdApi.AuthorizationStateReady -> publish(AuthStep.Ready)
            is TdApi.AuthorizationStateLoggingOut -> {
                if (client.environment == TdEnvironment.Test) switchAfterClose = ServerSwitch(TdEnvironment.Production)
                publish(AuthStep.SigningOut)
            }
            is TdApi.AuthorizationStateClosing ->
                publish(if (switchAfterClose != null && mutableState.value.step != AuthStep.SigningOut) {
                    AuthStep.Starting
                } else AuthStep.SigningOut)
            is TdApi.AuthorizationStateClosed -> {
                clientStarted = false
                val previous = client.environment
                val next = switchAfterClose
                switchAfterClose = null
                scope.launch { reopen(previous, next) }
            }
            is TdApi.AuthorizationStateWaitRegistration -> {
                val terms = state.termsOfService
                publish(AuthStep.Registration(terms?.text?.text.orEmpty(), terms?.minUserAge ?: 0))
            }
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

    private suspend fun reopen(previous: TdEnvironment, next: ServerSwitch?) {
        if (next == null) {
            openClient(previous)
            return
        }
        val saved = withContext(Dispatchers.IO) {
            preferences.edit().putString("tdEnvironment", next.environment.key).commit()
        }
        if (saved) {
            phoneAfterOpen = next.phone
            openClient(next.environment)
        } else {
            startupError = context.getString(R.string.auth_server_save_error)
            openClient(previous)
        }
    }

    private fun parameters(environment: TdEnvironment) = environment.parameters(context.filesDir).apply {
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

    fun submitPhone(phone: String) {
        val digits = normalizePhoneNumber(phone)
        if (digits.isEmpty()) return
        scope.launch {
            val current = mutableState.value
            if (current.step != AuthStep.Phone || current.busy) return@launch
            val environment = TdEnvironment.forPhoneNumber(digits)
            if (environment == current.environment) requestNow<AuthStep.Phone>(phoneRequest(digits))
            else switchServers(current, ServerSwitch(environment, digits))
        }
    }

    fun useRegularServers() {
        scope.launch {
            val current = mutableState.value
            if (current.canUseRegularServers && !current.busy) {
                switchServers(current, ServerSwitch(TdEnvironment.Production))
            }
        }
    }

    private suspend fun switchServers(current: AuthState, next: ServerSwitch) {
        val switching = current.copy(step = AuthStep.Starting, busy = true, error = null)
        mutableState.value = switching
        if (!clientStarted) {
            reopen(current.environment, next)
            return
        }
        switchAfterClose = next
        if (!sendRequest(TdApi.Close(), current, switching) && switchAfterClose === next) switchAfterClose = null
    }

    private fun phoneRequest(digits: String) = TdApi.SetAuthenticationPhoneNumber("+$digits", null)

    fun submitCode(code: String) = request<AuthStep.Code>(TdApi.CheckAuthenticationCode(code))

    fun submitPassword(password: String) =
        request<AuthStep.Password>(TdApi.CheckAuthenticationPassword(password))

    fun register(firstName: String, lastName: String) {
        val first = firstName.trim()
        if (first.isNotEmpty()) request<AuthStep.Registration>(TdApi.RegisterUser(first, lastName.trim(), true))
    }

    fun logout() = request<AuthStep.Ready>(TdApi.LogOut())

    private inline fun <reified Step : AuthStep> request(function: TdApi.Function<TdApi.Ok>) {
        scope.launch { requestNow<Step>(function) }
    }

    private suspend inline fun <reified Step : AuthStep> requestNow(function: TdApi.Function<TdApi.Ok>) {
        val current = mutableState.value
        if (current.step !is Step || current.busy) return
        val pending = current.copy(busy = true, error = null)
        mutableState.value = pending
        sendRequest(function, current, pending)
    }

    private suspend fun sendRequest(function: TdApi.Function<TdApi.Ok>, current: AuthState, pending: AuthState): Boolean =
        try {
            client.send(function)
            true
        } catch (error: TdException) {
            if (mutableState.value === pending) {
                mutableState.value = current.copy(error = context.getString(R.string.request_error, error.code))
            }
            false
        }
}

internal val AuthState.canUseRegularServers: Boolean
    get() = environment == TdEnvironment.Test && when (step) {
        AuthStep.Phone, is AuthStep.Code, is AuthStep.Password, is AuthStep.Registration, is AuthStep.Unsupported -> true
        AuthStep.Starting -> error != null
        else -> false
    }
