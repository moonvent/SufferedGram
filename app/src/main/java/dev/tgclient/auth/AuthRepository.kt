package dev.tgclient.auth

import android.os.Trace
import dev.tgclient.R
import dev.tgclient.startupTrace
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Immutable
import dev.tgclient.BuildConfig
import dev.tgclient.accounts.AccountManager
import dev.tgclient.crypto.DatabaseEncryption
import dev.tgclient.crypto.DatabaseKeyUnavailable
import dev.tgclient.crypto.TdDatabaseEncryption
import dev.tgclient.crypto.databaseKeys
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdException
import dev.tgclient.td.normalizePhoneNumber
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.TdApi

@Immutable
sealed interface AuthStep {
    data object Starting : AuthStep
    data object LocalKeyUnavailable : AuthStep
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
    data object CleanupFailed : AuthStep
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
    initialSlot: AccountSlot,
    private val accounts: AccountManager
) {
    private val hasCredentials = BuildConfig.TG_API_ID > 0 && BuildConfig.TG_API_HASH.isNotBlank()
    private val mutableState = MutableStateFlow(
        AuthState(if (hasCredentials) AuthStep.Starting else AuthStep.MissingCredentials, environment = initialSlot.environment)
    )
    internal val state = mutableState.asStateFlow()
    private val mutableDeletion = MutableStateFlow(AccountDeletionState())
    internal val deletion = mutableDeletion.asStateFlow()

    private val mutableEncryption = MutableStateFlow(DatabaseEncryption.Opening)
    internal val databaseEncryption = mutableEncryption.asStateFlow()
    private var databaseKeys: TdDatabaseEncryption? = null
    private var signInAgain = false

    private sealed interface AfterClose {
        data class ChangeServer(val environment: TdEnvironment, val phone: String? = null) : AfterClose
        data object OpenDemo : AfterClose
        data object Remove : AfterClose
        data object Park : AfterClose
    }

    private val lifecycle = Mutex()
    private var slot = initialSlot
    private lateinit var client: TdClient
    private var clientStarted = false
    private var updates: Job? = null
    private var parametersRequested: CompletableDeferred<Boolean>? = null
    private var afterClose: AfterClose? = null
    private var deletionResult: CompletableDeferred<Boolean>? = null
    private var phoneAfterOpen: String? = null
    private var submittedPhone: String? = null
    private var startupError: String? = null

    internal fun start(removing: Boolean, reset: Boolean) {
        scope.launch {
            lifecycle.withLock {
                signInAgain = reset
                if (removing || reset) finishRemoval()
                else if (slot.environment == TdEnvironment.Demo) openClient()
                else if (hasCredentials) {
                    val hasLocalSession = withContext(Dispatchers.IO) {
                        startupTrace("tg:TDLib.localSession") {
                            File(context.filesDir, slot.localName("td")).isDirectory
                        }
                    }
                    if (hasLocalSession) openClient() else publish(AuthStep.Phone)
                }
            }
        }
    }

    private suspend fun openClient(): Unit = coroutineScope {
        mutableState.value = AuthState(AuthStep.Starting, environment = slot.environment)
        mutableDeletion.value = AccountDeletionState()
        clientStarted = false
        databaseKeys = null
        mutableEncryption.value = if (slot.environment == TdEnvironment.Demo) DatabaseEncryption.Demo
            else DatabaseEncryption.Opening
        try {
            updates?.cancel()
            val requested = CompletableDeferred<Boolean>()
            parametersRequested = requested
            val openingSlot = slot
            val database = if (openingSlot.environment == TdEnvironment.Demo) null else async(Dispatchers.IO) {
                // Read and unwrap the key while the account graph and native client start.
                runCatching {
                    val keys = TdDatabaseEncryption(context.databaseKeys(openingSlot, "tdlib"))
                    val directory = File(context.filesDir, openingSlot.localName("td"))
                    val binlog = if (openingSlot.environment == TdEnvironment.Test) "td_test.binlog" else "td.binlog"
                    val encrypted = keys.open(
                        File(directory, binlog).exists() || File(directory, "$binlog.new").exists()
                    ) { key ->
                        if (!requested.await()) throw CancellationException("TDLib closed during startup")
                        Trace.beginAsyncSection("tg:TDLib.setParameters", openingSlot.id)
                        try {
                            client.send(parameters(openingSlot, key))
                        } finally {
                            Trace.endAsyncSection("tg:TDLib.setParameters", openingSlot.id)
                        }
                    }
                    keys.takeUnless { encrypted }
                }
            }
            client = accounts.prepareClient(slot, this@AuthRepository)
            updates = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                client.updates.collect { update ->
                    if (update is TdApi.UpdateAuthorizationState) handle(update.authorizationState)
                }
            }
            if (openingSlot.environment == TdEnvironment.Demo) client.start()
            else withContext(Dispatchers.IO) {
                startupTrace("tg:TDLib.start") { client.start() }
            }
            clientStarted = true
            if (database != null) {
                if (requested.await()) initializeDatabase(database) else database.cancel()
            }
        } catch (error: TdException) {
            publish(AuthStep.Starting, context.getString(R.string.request_error, error.code))
        } catch (_: IOException) {
            publish(AuthStep.Starting, context.getString(R.string.demo_open_error))
        } catch (_: LinkageError) {
            publish(AuthStep.Starting, context.getString(R.string.auth_tdlib_load_error))
        } finally {
            parametersRequested?.cancel()
            parametersRequested = null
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
                parametersRequested?.complete(true)
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> publish(AuthStep.Phone)
            is TdApi.AuthorizationStateWaitCode -> {
                submittedPhone = normalizePhoneNumber(state.codeInfo.phoneNumber).ifBlank { submittedPhone }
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
            is TdApi.AuthorizationStateReady -> {
                publish(AuthStep.Ready)
                val authorizedClient = client
                scope.launch {
                    accounts.authorized(slot, submittedPhone)
                    accounts.awaitInitialDisplay()
                    migrateDatabaseKey(authorizedClient)
                }
            }
            is TdApi.AuthorizationStateLoggingOut -> {
                afterClose = AfterClose.Remove
                publish(AuthStep.SigningOut)
                scope.launch { accounts.markRemoving(slot.id) }
            }
            is TdApi.AuthorizationStateClosing ->
                publish(if (afterClose is AfterClose.ChangeServer || afterClose == AfterClose.OpenDemo) AuthStep.Starting else AuthStep.SigningOut)
            is TdApi.AuthorizationStateClosed -> {
                parametersRequested?.complete(false)
                clientStarted = false
                val next = afterClose
                val deletion = deletionResult
                afterClose = null
                deletionResult = null
                updates?.cancel()
                scope.launch {
                    lifecycle.withLock {
                        when (val destination = if (deletion?.await() == true) AfterClose.Remove else next) {
                            AfterClose.OpenDemo -> enterDemo(startedNative = true)
                            AfterClose.Remove -> finishRemoval()
                            AfterClose.Park -> accounts.parked(slot)
                            is AfterClose.ChangeServer -> changeServer(destination)
                            null -> {
                                accounts.retireGraph(slot)
                                openClient()
                            }
                        }
                    }
                }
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

    internal suspend fun discard(
        park: Boolean = false,
        beforeClose: suspend () -> Boolean = { true }
    ): Boolean = lifecycle.withLock {
        val current = mutableState.value
        if (afterClose != null || current.busy || current.step == AuthStep.Ready ||
            current.step == AuthStep.SigningOut || current.step == AuthStep.CleanupFailed) return@withLock false
        val next = if (park) AfterClose.Park else AfterClose.Remove
        val pending = current.copy(step = AuthStep.SigningOut, busy = true, error = null)
        mutableState.value = pending
        if (!beforeClose()) {
            mutableState.value = current
            return@withLock false
        }
        if (clientStarted) sendClose(current, pending, next)
        else {
            if (park) accounts.parked(slot) else finishRemoval()
            true
        }
    }

    private suspend fun finishRemoval() {
        publish(AuthStep.SigningOut)
        if (!accounts.remove(slot, signInAgain)) publish(AuthStep.CleanupFailed)
    }

    private suspend fun changeServer(next: AfterClose.ChangeServer) {
        val replacement = slot.copy(environment = next.environment)
        if (accounts.changeEnvironment(slot, replacement)) {
            slot = replacement
            phoneAfterOpen = next.phone
        } else startupError = context.getString(R.string.auth_server_save_error)
        openClient()
    }

    internal fun signInAfterKeyLoss() {
        scope.launch {
            if (mutableState.value.step != AuthStep.LocalKeyUnavailable) return@launch
            discard(beforeClose = {
                signInAgain = true
                true
            })
        }
    }

    private suspend fun initializeDatabase(database: Deferred<Result<TdDatabaseEncryption?>>) {
        val current = mutableState.value
        val pending = current.copy(busy = true)
        if (current.step == AuthStep.Starting) mutableState.value = pending
        try {
            val keys = database.await().getOrThrow()
            val encrypted = keys == null
            mutableEncryption.value = if (encrypted) DatabaseEncryption.Encrypted else DatabaseEncryption.Opening
            if (encrypted) Log.i("TdCrypto", "Slot ${slot.id}: opened encrypted TDLib database")
            databaseKeys = keys
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: DatabaseKeyUnavailable) {
            mutableEncryption.value = DatabaseEncryption.Unavailable
            publish(AuthStep.LocalKeyUnavailable)
        } catch (failure: Exception) {
            mutableEncryption.value = DatabaseEncryption.MigrationFailed
            if (mutableState.value === pending) {
                val error = if (failure is TdException) context.getString(R.string.request_error, failure.code)
                    else context.getString(R.string.local_database_open_error)
                publish(AuthStep.Starting, error)
            }
        }
    }

    private suspend fun migrateDatabaseKey(authorizedClient: TdClient) = lifecycle.withLock {
        val keys = databaseKeys ?: return@withLock
        if (client !== authorizedClient || mutableState.value.step != AuthStep.Ready || afterClose != null) return@withLock
        databaseKeys = null
        try {
            withContext(Dispatchers.IO) {
                keys.migrate { key -> client.send(TdApi.SetDatabaseEncryptionKey(key)) }
            }
            mutableEncryption.value = DatabaseEncryption.RestartRequired
            Log.i("TdCrypto", "Slot ${slot.id}: TDLib key change acknowledged. Restart to verify")
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            mutableEncryption.value = DatabaseEncryption.MigrationFailed
            Log.w("TdCrypto", "Slot ${slot.id}: TDLib key migration will retry on next startup")
        }
    }

    private fun parameters(slot: AccountSlot, key: ByteArray) = slot.parameters(context.filesDir).apply {
        databaseEncryptionKey = key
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
            val pending = current.copy(busy = true, error = null)
            mutableState.value = pending
            val duplicate = try {
                accounts.resolvePhone(slot.copy(environment = environment), digits)
            } catch (_: IOException) {
                if (mutableState.value === pending) {
                    mutableState.value = current.copy(error = context.getString(R.string.accounts_identity_loading))
                }
                return@launch
            }
            if (mutableState.value !== pending) return@launch
            if (duplicate != null) {
                mutableState.value = current
                accounts.openDuplicate(slot.id, duplicate.slot.id)
                return@launch
            }
            submittedPhone = digits
            if (environment != current.environment) switchServers(current, AfterClose.ChangeServer(environment, digits))
            else if (clientStarted) sendRequest(phoneRequest(digits), current, pending)
            else lifecycle.withLock {
                phoneAfterOpen = digits
                openClient()
            }
        }
    }

    fun useRegularServers() {
        scope.launch {
            val current = mutableState.value
            if (current.canUseRegularServers && !current.busy) {
                submittedPhone = null
                switchServers(current, AfterClose.ChangeServer(TdEnvironment.Production))
            }
        }
    }

    private suspend fun switchServers(current: AuthState, next: AfterClose.ChangeServer) {
        lifecycle.withLock {
            if (clientStarted) closeClient(current, next)
            else changeServer(next)
        }
    }

    private suspend fun closeClient(current: AuthState, next: AfterClose) {
        val pending = current.copy(
            step = if (next is AfterClose.ChangeServer || next == AfterClose.OpenDemo) AuthStep.Starting else AuthStep.SigningOut,
            busy = true, error = null
        )
        mutableState.value = pending
        sendClose(current, pending, next)
    }

    private suspend fun sendClose(current: AuthState, pending: AuthState, next: AfterClose): Boolean {
        afterClose = next
        val sent = sendRequest(TdApi.Close(), current, pending)
        if (!sent && afterClose === next) afterClose = null
        return sent
    }

    private fun phoneRequest(digits: String) = TdApi.SetAuthenticationPhoneNumber("+$digits", null)

    fun submitCode(code: String) = request<AuthStep.Code>(TdApi.CheckAuthenticationCode(code))

    fun submitPassword(password: String) =
        request<AuthStep.Password>(TdApi.CheckAuthenticationPassword(password))

    fun register(firstName: String, lastName: String) {
        val first = firstName.trim()
        if (first.isNotEmpty()) request<AuthStep.Registration>(TdApi.RegisterUser(first, lastName.trim(), true))
    }

    internal fun tryDemo() {
        scope.launch {
            lifecycle.withLock {
                val current = mutableState.value
                if (current.busy || (current.step != AuthStep.Phone && current.step != AuthStep.MissingCredentials)) return@withLock
                if (clientStarted) closeClient(current, AfterClose.OpenDemo)
                else {
                    mutableState.value = current.copy(busy = true)
                    enterDemo(startedNative = false)
                }
            }
        }
    }

    private suspend fun enterDemo(startedNative: Boolean) {
        if (!accounts.enterDemo(slot, startedNative)) {
            publish(if (hasCredentials) AuthStep.Phone else AuthStep.MissingCredentials, context.getString(R.string.demo_open_error))
        }
    }

    fun logout() {
        if (slot.environment != TdEnvironment.Demo) request<AuthStep.Ready>(TdApi.LogOut())
        else scope.launch {
            lifecycle.withLock {
                if (mutableState.value.step == AuthStep.Ready || !clientStarted) finishRemoval()
            }
        }
    }

    internal fun retryAccountCleanup() {
        scope.launch {
            val current = mutableState.value
            if (current.step != AuthStep.CleanupFailed) return@launch
            lifecycle.withLock { finishRemoval() }
        }
    }

    internal fun deleteAccount(confirmation: String, reason: String, password: String) {
        if (!isAccountDeletionConfirmed(confirmation)) return
        if (slot.environment == TdEnvironment.Demo) {
            logout()
            return
        }
        val requestedIn = mutableState.value
        scope.launch {
            val current = mutableState.value
            if (current !== requestedIn || current.step != AuthStep.Ready || current.busy) return@launch
            val form = mutableDeletion.value
            if (form.passwordRequired && password.isEmpty()) return@launch
            val pending = current.copy(busy = true, error = null)
            val result = CompletableDeferred<Boolean>()
            deletionResult = result
            mutableState.value = pending
            mutableDeletion.value = form.copy(error = null)
            var deleted = false
            try {
                // A passwordless request can start deletion even on a 2-step protected account.
                if (password.isEmpty() && client.send(TdApi.GetPasswordState()).hasPassword) {
                    mutableDeletion.value = AccountDeletionState(passwordRequired = true)
                } else {
                    client.send(TdApi.DeleteAccount(reason, password))
                    deleted = true
                    accounts.markRemoving(slot.id)
                }
            } catch (error: TdException) {
                val failure = accountDeletionFailure(error.message)
                mutableDeletion.value = AccountDeletionState(
                    passwordRequired = form.passwordRequired || failure == AccountDeletionFailure.Password,
                    error = AccountDeletionError(failure, error.code, error.message.takeUnless(String::isBlank), password.isNotEmpty())
                )
            } finally {
                result.complete(deleted)
                if (!deleted && deletionResult === result) deletionResult = null
                if (!deleted && mutableState.value === pending) mutableState.value = current
            }
        }
    }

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
