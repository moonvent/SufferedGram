package dev.tgclient.calls

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.profile.ProfileSession
import dev.tgclient.settings.ActionSettingRow
import dev.tgclient.settings.SettingsCategory
import dev.tgclient.settings.SettingsEntry
import dev.tgclient.settings.setting
import dev.tgclient.td.TdClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal data class AccountCall(
    val controller: CallController,
    val call: CurrentCall,
    val accountName: String?
) {
    fun notification(seen: Boolean = false) = CallNotification(call.token, call.peer?.name, accountName, seen)
}

internal class CallsFeature(context: Context, private val foreground: StateFlow<Boolean>, scope: CoroutineScope) {
    private val context = context.applicationContext
    private val calls = MutableStateFlow<Map<CallController, AccountCall>>(emptyMap())
    val audioBusy: Flow<Boolean> = calls.map { entries ->
        entries.values.any { it.call.incoming || it.call.ongoing }
    }.distinctUntilChanged()
    private val opened = MutableStateFlow<CallOpenRequest?>(null)
    /** Calls that have had their screen. After that they open only when the user asks for it. */
    private val presented = MutableStateFlow<Set<String>>(emptySet())
    private val silenced = MutableStateFlow<String?>(null)
    private val ongoing = calls.map { ongoingNotification(it.values) }.distinctUntilChanged()

    init {
        val notifications = CallNotifications(this.context)
        scope.launch {
            combine(calls, opened, foreground, presented) { accounts, request, visible, seen ->
                val shown = if (visible) shownCall(accounts.values, request) else null
                accounts.values.filter { it.call.incoming && it.call.token != shown?.call?.token }
                    .map { it.notification(seen = it.call.token in seen) }
            }.distinctUntilChanged().collect(notifications::showIncoming)
        }
        scope.launch(Dispatchers.IO) {
            val sounds = CallSounds(this@CallsFeature.context)
            combine(calls, silenced) { accounts, quiet -> callSound(accounts.values.map { it.call }, quiet) }
                .distinctUntilChanged().collectLatest { sound ->
                    if (sound == null || sound.announces && !foreground.value && !notifications.mayRing()) return@collectLatest
                    sounds.play(sound)
                }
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

    fun open(intent: Intent) {
        val request = CallIntents.openRequest(intent) ?: return
        if (calls.value.values.any { it.call.token == request.token }) opened.value = request
    }

    /** Stops the ringing without answering. False when nothing rings. */
    fun silence(): Boolean {
        val token = calls.value.values.firstOrNull { it.call.incoming }?.call?.token ?: return false
        return silenced.getAndUpdate { token } != token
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

    /** Shows the current call as a bar above [content]. A new call first opens its own screen. */
    @Composable
    fun Host(content: @Composable () -> Unit) {
        val accounts by calls.collectAsStateWithLifecycle()
        val request by opened.collectAsStateWithLifecycle()
        val entry = shownCall(accounts.values, request)
        val token = entry?.call?.token
        val activity = LocalActivity.current
        LifecycleResumeEffect(token) {
            if (token != null && markPresented(token)) activity?.startActivity(CallIntents.activity(context, token))
            onPauseOrDispose {}
        }
        Column(Modifier.fillMaxSize()) {
            if (entry != null) CallBar(entry) { activity?.startActivity(CallIntents.activity(context, entry.call.token)) }
            Box(if (entry == null) Modifier else Modifier.consumeWindowInsets(WindowInsets.statusBars)) { content() }
        }
    }

    private fun markPresented(token: String) = token !in presented.getAndUpdate { it + token }

    /** The whole screen of the current call. [onClose] runs when there is none any more. */
    @Composable
    fun Screen(onMinimize: () -> Unit, onClose: () -> Unit) {
        val accounts by calls.collectAsStateWithLifecycle()
        val request by opened.collectAsStateWithLifecycle()
        val entry = shownCall(accounts.values, request)
        if (entry == null) {
            LaunchedEffect(Unit) { onClose() }
            return
        }
        val call = entry.call
        LaunchedEffect(call.token) { markPresented(call.token) }
        val accept = rememberMicrophonePermission(call.token) { entry.controller.accept(call.token) }
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        LaunchedEffect(request, call.token, lifecycle) {
            val pending = request?.takeIf { it.accept && it.token == call.token } ?: return@LaunchedEffect
            if (lifecycle == Lifecycle.State.RESUMED && opened.compareAndSet(pending, pending.copy(accept = false))) {
                if (call.incoming) accept()
            }
        }
        CallScreen(entry, onAccept = accept, onMinimize = onMinimize)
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

        /** Offers the system switch for calls on the lock screen, when Android or the user has turned it off. */
        @Composable
        fun lockScreenSetting(): SettingsEntry? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
            val context = LocalContext.current
            val manager = remember { context.getSystemService(NotificationManager::class.java) }
            var allowed by remember { mutableStateOf(manager.canUseFullScreenIntent()) }
            LifecycleResumeEffect(manager) {
                allowed = manager.canUseFullScreenIntent()
                onPauseOrDispose {}
            }
            if (allowed) return null
            return setting(
                "calls_lock_screen", SettingsCategory.Notifications, R.string.call_lock_screen_setting,
                R.string.settings_search_call_lock_screen, stringResource(R.string.call_lock_screen_setting_summary)
            ) {
                ActionSettingRow(it) {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null))
                    )
                }
            }
        }

        fun demoResponse(function: TdApi.Function<*>): TdApi.Error? =
            if (function is TdApi.CreateCall) TdApi.Error(400, DEMO_CALLS_UNAVAILABLE) else null
    }
}

private fun TdApi.User?.callableId(ownId: Long): Long? =
    this?.takeIf { ownId != 0L && it.id != ownId && it.type is TdApi.UserTypeRegular }?.id
