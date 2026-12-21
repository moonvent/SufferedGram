package dev.tgclient.calls

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.ProfileSession
import dev.tgclient.td.TdClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal data class AccountCall(
    val controller: CallController,
    val call: CurrentCall,
    val accountName: String?
) {
    fun notification() = CallNotification(call.token, call.peer?.name, accountName)
}

internal class CallsFeature(context: Context, foreground: StateFlow<Boolean>, scope: CoroutineScope) {
    private val context = context.applicationContext
    private val calls = MutableStateFlow<Map<CallController, AccountCall>>(emptyMap())
    val audioBusy: Flow<Boolean> = calls.map { entries ->
        entries.values.any { it.call.incoming || it.call.ongoing }
    }.distinctUntilChanged()
    private val opened = MutableStateFlow<CallOpenRequest?>(null)
    private val ongoing = calls.map { ongoingNotification(it.values) }.distinctUntilChanged()

    init {
        val notifications = CallNotifications(this.context)
        scope.launch {
            combine(calls, opened, foreground) { accounts, request, visible ->
                val shown = if (visible) shownCall(accounts.values, request) else null
                accounts.values.filter { it.call.incoming && it.call.token != shown?.call?.token }
                    .map(AccountCall::notification)
            }.distinctUntilChanged().collect(notifications::showIncoming)
        }
        scope.launch {
            combine(ongoing, foreground) { call, visible -> (call != null) to visible }
                .distinctUntilChanged().collect { (active, visible) ->
                    if (active && visible) notifications.startService()
                }
        }
    }

    class Account(internal val controller: CallController, private val remove: () -> Unit) {
        suspend fun close() {
            controller.close()
            remove()
        }
    }

    fun createAccount(
        client: TdClient,
        files: FileRepository,
        accountNames: Flow<String?>,
        scope: CoroutineScope
    ): Account {
        val controller = CallController(client, files, scope, context)
        scope.launch {
            combine(controller.current, accountNames) { call, name -> call?.let { AccountCall(controller, it, name) } }
                .collect { call ->
                    calls.update { if (call == null) it - controller else it + (controller to call) }
                }
        }
        return Account(controller) { calls.update { it - controller } }
    }

    fun openFromNotification(intent: Intent?): Boolean {
        val request = CallIntents.openRequest(context, intent) ?: return false
        if (calls.value.values.any { it.call.token == request.token }) opened.value = request
        return true
    }

    fun runNotificationAction(action: String?, token: String) {
        val entry = calls.value.values.firstOrNull { it.call.token == token } ?: return
        when (action) {
            CallIntents.DECLINE -> entry.controller.decline(token)
            CallIntents.HANG_UP -> entry.controller.hangUp(token)
        }
    }

    fun currentOngoingNotification() = ongoingNotification(calls.value.values)

    fun ongoingNotifications(): Flow<CallNotification?> = ongoing

    @Composable
    fun Host() {
        val accounts by calls.collectAsStateWithLifecycle()
        val request by opened.collectAsStateWithLifecycle()
        val entry = shownCall(accounts.values, request) ?: return
        val call = entry.call
        val accept = rememberMicrophonePermission(call.token) { entry.controller.accept(call.token) }
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        LaunchedEffect(request, call.token, lifecycle) {
            val pending = request?.takeIf { it.accept && it.token == call.token } ?: return@LaunchedEffect
            if (lifecycle == Lifecycle.State.RESUMED && opened.compareAndSet(pending, pending.copy(accept = false))) {
                if (call.incoming) accept()
            }
        }
        CallScreen(entry, onAccept = accept)
    }

    private fun shownCall(accounts: Collection<AccountCall>, request: CallOpenRequest?): AccountCall? =
        accounts.firstOrNull { it.call.token == request?.token }
            ?: accounts.firstOrNull { it.call.ongoing }
            ?: accounts.firstOrNull { it.call.incoming }
            ?: accounts.firstOrNull()

    private fun ongoingNotification(accounts: Collection<AccountCall>): CallNotification? =
        accounts.firstOrNull { it.call.ongoing }?.notification()

    companion object {
        const val available = true
        private val LocalAccount = staticCompositionLocalOf<Account?> { null }

        @Composable
        fun ProvideAccount(account: Account, content: @Composable () -> Unit) {
            CompositionLocalProvider(LocalAccount provides account, content = content)
        }

        @Composable
        fun ChatAction(profile: ProfileSession) {
            val eligibleUser = remember(profile) {
                combine(profile.state, profile.repository.actions.myId) { state, ownId ->
                    val userId = state.user.callableId(ownId)
                    userId?.takeIf { it == state.chat?.userId }
                }.distinctUntilChanged()
            }
            val userId by eligibleUser.collectAsStateWithLifecycle(initialValue = null)
            userId?.let { StartCallAction(LocalAccount.current?.controller, it) }
        }

        @Composable
        fun ProfileAction(user: TdApi.User?, ownId: Long, onLaunch: () -> Unit) {
            user.callableId(ownId)?.let { StartCallAction(LocalAccount.current?.controller, it, onLaunch) }
        }

        fun demoResponse(function: TdApi.Function<*>): TdApi.Error? =
            if (function is TdApi.CreateCall) TdApi.Error(400, DEMO_CALLS_UNAVAILABLE) else null
    }
}

private fun TdApi.User?.callableId(ownId: Long): Long? =
    this?.takeIf { ownId != 0L && it.id != ownId && it.type is TdApi.UserTypeRegular }?.id
