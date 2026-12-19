package dev.tgclient.accounts

import android.content.Context
import android.util.Log
import dev.tgclient.AccountGraph
import dev.tgclient.AppGraph
import dev.tgclient.R
import dev.tgclient.auth.AuthRepository
import dev.tgclient.auth.AuthStep
import dev.tgclient.auth.wipeAccountData
import dev.tgclient.notifications.BackgroundConnection
import dev.tgclient.startupTrace
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class ActiveAccount(val slot: AccountSlot, val auth: AuthRepository, val canCancel: Boolean)

internal class AccountManager(
    private val context: Context,
    private val app: AppGraph,
    private val scope: CoroutineScope
) {
    private val preferences by lazy { context.getSharedPreferences("account_registry", Context.MODE_PRIVATE) }
    private val mutation = Mutex()
    private val mutableRegistry = MutableStateFlow<AccountRegistry?>(null)
    val registry = mutableRegistry.asStateFlow()
    private val mutableActive = MutableStateFlow<ActiveAccount?>(null)
    val active = mutableActive.asStateFlow()
    private val mutableLoggedIn = MutableStateFlow<Boolean?>(null)
    val loggedIn = mutableLoggedIn.asStateFlow()
    private val mutableDemoReady = MutableStateFlow(false)
    val demoReady = mutableDemoReady.asStateFlow()
    private val mutableUnread = MutableStateFlow<Map<Int, Int>>(emptyMap())
    val unread = mutableUnread.asStateFlow()
    private val mutableMessage = MutableStateFlow<Int?>(null)
    val message = mutableMessage.asStateFlow()

    private val sessions = mutableMapOf<Int, AuthRepository>()
    private val observers = mutableMapOf<Int, Job>()
    private val graphs = ConcurrentHashMap<Int, AccountGraph>()
    private val ready = mutableSetOf<Int>()

    fun start() {
        scope.launch {
            val restored = withContext(Dispatchers.IO) {
                startupTrace("tg:AccountRegistry.restore") {
                    AccountRegistry.read(preferences.all) ?: AccountRegistry.migrate(
                        context.getSharedPreferences("td_environment", Context.MODE_PRIVATE).all
                    ) { slot ->
                        File(context.filesDir, slot.localName("td")).isDirectory ||
                            context.getDatabasePath(slot.localName("archive") + ".db").exists()
                    }.also { save(it) }
                }
            }
            mutableRegistry.value = restored
            refreshActive()
        }
    }

    suspend fun startNotificationSessions(background: BackgroundConnection) {
        combine(registry.filterNotNull(), background.enabled, background.foreground) { state, enabled, foreground ->
            state.entries.filter { entry ->
                entry.slot.id != state.activeId && (entry.status.cleaningUp ||
                    ((enabled || foreground) && entry.slot.environment != TdEnvironment.Demo &&
                        (entry.status == AccountStatus.Ready || entry.status == AccountStatus.Legacy)))
            }
        }.collect { entries -> entries.forEach(::session) }
    }

    private fun save(registry: AccountRegistry): Boolean {
        val editor = preferences.edit().clear()
        for ((key, value) in registry.encode()) editor.putString(key, value)
        return editor.commit()
    }

    private suspend fun mutate(change: (AccountRegistry) -> AccountRegistry): Boolean = mutation.withLock {
        val current = mutableRegistry.value ?: return@withLock false
        val updated = change(current)
        if (updated == current) return@withLock true
        if (!withContext(Dispatchers.IO) { save(updated) }) {
            mutableMessage.value = R.string.accounts_save_error
            return@withLock false
        }
        mutableRegistry.value = updated
        refreshActive()
        true
    }

    private fun refreshActive() {
        val registry = mutableRegistry.value ?: return
        val entry = registry.entry(registry.activeId) ?: return
        val previous = mutableActive.value
        if (previous?.slot?.id != entry.slot.id) {
            previous?.let { graphs[it.slot.id] }?.let { graph ->
                scope.launch(Dispatchers.Main.immediate) { graph.playback.stop() }
            }
        }
        mutableActive.value = ActiveAccount(
            entry.slot, session(entry),
            entry.status == AccountStatus.Login && registry.entries.any {
                it.slot.id != entry.slot.id && it.status == AccountStatus.Ready
            }
        )
        graphs[entry.slot.id]?.chats?.activate()
        refreshLoggedIn()
    }

    private fun session(entry: AccountEntry): AuthRepository = sessions.getOrPut(entry.slot.id) {
        val id = entry.slot.id
        val auth = AuthRepository(context, scope, entry.slot, this)
        observers[id] = scope.launch {
            auth.state.collect { state ->
                if (state.step == AuthStep.Ready) ready.add(id) else ready.remove(id)
                refreshLoggedIn()
                if (state.step.needsLogin()) {
                    val current = mutableRegistry.value?.entry(id) ?: return@collect
                    if (current.status == AccountStatus.Ready) {
                        // A revoked session must not hand its local archive to a new login.
                        auth.discard()
                        return@collect
                    }
                    if (current.status == AccountStatus.Legacy) {
                        mutate { registry ->
                            val entry = registry.entry(id)
                            if (entry?.status == current.status) {
                                registry.update(entry.copy(status = AccountStatus.Login, title = "", phone = "", avatarId = 0, firstName = ""))
                            } else registry
                        }
                    }
                    if (mutableRegistry.value?.activeId != id) auth.discard(park = true)
                }
            }
        }
        auth.start(entry.status == AccountStatus.Removing, entry.status == AccountStatus.Resetting)
        auth
    }

    private fun AuthStep.needsLogin() = when (this) {
        AuthStep.Phone, is AuthStep.Code, is AuthStep.Password, is AuthStep.Unsupported, is AuthStep.Registration -> true
        else -> false
    }

    private fun refreshLoggedIn() {
        val state = mutableRegistry.value ?: return
        mutableDemoReady.value = state.entries.any { it.slot.environment == TdEnvironment.Demo && it.slot.id in ready }
        val native = state.entries.filterNot { it.slot.environment == TdEnvironment.Demo }
        if (native.any { it.slot.id in ready }) mutableLoggedIn.value = true
        else if (native.none { it.status == AccountStatus.Legacy || it.status == AccountStatus.Ready }) {
            mutableLoggedIn.value = false
        }
    }

    fun graph(id: Int): AccountGraph? = graphs[id]

    suspend fun awaitInitialDisplay() = app.initialDisplay.await()

    fun onClockChanged() {
        scope.launch {
            for (id in ready) {
                val graph = graphs[id] ?: continue
                graph.chats.onClockChanged()
                graph.messages.onClockChanged()
            }
        }
    }

    suspend fun prepareClient(slot: AccountSlot, auth: AuthRepository): TdClient {
        val graph = graphs.getOrPut(slot.id) {
            startupTrace("tg:AccountGraph.create") { AccountGraph(context, app, slot, auth, scope) }
        }
        if (active.value?.slot == slot) graph.chats.activate()
        return graph.prepareClient()
    }

    suspend fun retireGraph(slot: AccountSlot) {
        graphs[slot.id]?.let {
            it.close()
            graphs.remove(slot.id, it)
        }
        mutableUnread.value -= slot.id
    }

    suspend fun changeEnvironment(previous: AccountSlot, next: AccountSlot): Boolean {
        retireGraph(previous)
        // Each environment has its own files. Keep the old login data until the slot is removed.
        return mutate { registry ->
            registry.entry(previous.id)?.let { registry.update(it.copy(slot = next)) } ?: registry
        }
    }

    suspend fun enterDemo(login: AccountSlot, startedNative: Boolean): Boolean {
        val current = mutableRegistry.value ?: return false
        val keepLogin = startedNative || login.id < AccountSlot.FirstNewId && withContext(Dispatchers.IO) {
            listOf(AccountSlot.Production, AccountSlot.LegacyTest).any { reserved ->
                File(context.filesDir, reserved.localName("td")).isDirectory ||
                    context.getDatabasePath(reserved.localName("archive") + ".db").exists()
            }
        }
        if (current.enterDemo(login.id, keepLogin) == current) return false
        retireGraph(login)
        if (!mutate { it.enterDemo(login.id, keepLogin) }) return false
        val registry = mutableRegistry.value ?: return false
        if (registry.entry(registry.activeId)?.slot?.environment != TdEnvironment.Demo) return false
        forgetSession(login.id)
        return true
    }

    suspend fun authorized(slot: AccountSlot, submittedPhone: String?) {
        mutate { registry ->
            val entry = registry.entry(slot.id)?.takeUnless { it.status.cleaningUp } ?: return@mutate registry
            registry.update(entry.copy(status = AccountStatus.Ready, phone = submittedPhone ?: entry.phone))
                .let { if (it.activeId == slot.id && slot.environment != TdEnvironment.Demo) it.copy(returnId = null) else it }
        }
    }

    suspend fun updateProfile(slot: AccountSlot, title: String, phone: String, avatarId: Int, firstName: String) {
        mutate { registry ->
            val entry = registry.entry(slot.id)?.takeIf { it.slot == slot && !it.status.cleaningUp } ?: return@mutate registry
            registry.update(entry.copy(
                title = title, phone = phone.ifBlank { entry.phone }, avatarId = avatarId, firstName = firstName
            ))
        }
    }

    fun updateUnread(id: Int, count: Int) {
        if ((mutableUnread.value[id] ?: 0) != count) mutableUnread.value += id to count
    }

    fun notificationName(id: Int, always: Boolean = false) = registry.map { state ->
        state?.entry(id)?.takeIf { always || state.entries.count { it.status == AccountStatus.Ready } > 1 }
            ?.let { it.title.ifBlank { it.phone.ifBlank { context.getString(R.string.accounts_numbered, id + 1) } } }
    }.distinctUntilChanged()

    suspend fun resolvePhone(slot: AccountSlot, phone: String): AccountEntry? {
        registry.value?.entries?.filter {
            it.slot.id != slot.id && it.slot.environment == slot.environment &&
                (it.status == AccountStatus.Legacy || it.status == AccountStatus.Ready && it.phone.isBlank())
        }?.forEach(::session)
        val snapshot = withTimeoutOrNull(4_000) {
            registry.filterNotNull().first { state ->
                state.duplicate(slot, phone) != null || state.entries.none {
                    it.slot.id != slot.id && it.slot.environment == slot.environment &&
                        (it.status == AccountStatus.Legacy || it.status == AccountStatus.Ready && it.phone.isBlank())
                }
            }
        } ?: throw IOException("Existing account identity is still loading")
        return snapshot.duplicate(slot, phone)
    }

    fun add() {
        scope.launch {
            mutate { registry ->
                if (registry.entries.size >= ACCOUNT_LIMIT ||
                    registry.entry(registry.activeId)?.status != AccountStatus.Ready ||
                    sessions[registry.activeId]?.state?.value?.let { it.step != AuthStep.Ready || it.busy } != false
                ) registry else registry.addLogin()
            }
        }
    }

    fun cancelLogin() {
        scope.launch {
            val current = mutableActive.value?.takeIf { it.canCancel } ?: return@launch
            val state = mutableRegistry.value ?: return@launch
            if (state.returnId == null && current.slot.id < AccountSlot.FirstNewId) {
                state.entries.firstOrNull { it.status == AccountStatus.Ready }?.let {
                    select(it.slot.id, notification = false)
                }
            } else current.auth.discard()
        }
    }

    fun switch(id: Int) {
        scope.launch { select(id, notification = false) }
    }

    suspend fun openFromNotification(id: Int): Boolean = scope.async {
        val initial = registry.filterNotNull().first()
        val target = initial.entry(id) ?: return@async false
        if (target.status == AccountStatus.Legacy && notificationGraph(id) == null) return@async false
        val current = mutableActive.value
        if (current != null && current.slot.id != id) {
            withTimeoutOrNull(8_000) {
                combine(active, current.auth.state) { account, state ->
                    account?.slot?.id != current.slot.id || !state.busy && state.step != AuthStep.SigningOut
                }.first { it }
            }
        }
        select(id, notification = true)
    }.await()

    private suspend fun select(id: Int, notification: Boolean): Boolean {
        val state = mutableRegistry.value ?: return false
        val target = state.entry(id) ?: return false
        if (target.status.cleaningUp || notification && target.status == AccountStatus.Login) return false
        if (id == state.activeId) return true
        val previous = sessions[state.activeId]
        val authState = previous?.state?.value
        if (authState?.busy == true || authState?.step == AuthStep.SigningOut) return false
        val previousLogin = previous?.takeIf { state.entry(state.activeId)?.status == AccountStatus.Login }
        if (previousLogin != null && state.returnId != null) {
            val pendingId = state.activeId
            // Let the client close before removing its files. The tap keeps its explicit destination.
            if (!previousLogin.discard(beforeClose = { mutate { it.copy(returnId = id) } })) return false
            return combine(registry.filterNotNull(), previousLogin.state) { current, auth ->
                when {
                    current.entry(pendingId) == null -> current.activeId == id
                    auth.step == AuthStep.CleanupFailed || auth.error != null -> false
                    else -> null
                }
            }.filterNotNull().first()
        }
        val switched = mutate { registry ->
            if (registry.entry(id) == null || registry.activeId != state.activeId) registry
            else {
                val returnId = state.activeId.takeIf {
                    target.status == AccountStatus.Login && registry.entry(it)?.status == AccountStatus.Ready
                }
                registry.copy(activeId = id, returnId = returnId)
            }
        } && mutableRegistry.value?.activeId == id
        if (switched) previousLogin?.discard(park = true)
        return switched
    }

    suspend fun openDuplicate(currentId: Int, existingId: Int) {
        if (mutableRegistry.value?.activeId != currentId) return
        val auth = sessions[currentId] ?: return
        if (auth.discard(beforeClose = { mutate { it.copy(returnId = existingId) } })) {
            mutableMessage.value = R.string.accounts_duplicate
        }
    }

    fun clearMessage() {
        mutableMessage.value = null
    }

    suspend fun markRemoving(id: Int, reset: Boolean = false) = mutate { registry ->
        val entry = registry.entry(id) ?: return@mutate registry
        registry.update(entry.copy(status = if (reset) AccountStatus.Resetting else AccountStatus.Removing))
    }

    suspend fun remove(slot: AccountSlot, signInAgain: Boolean = false): Boolean {
        if (!markRemoving(slot.id, reset = signInAgain)) return false
        try {
            retireGraph(slot)
            withContext(Dispatchers.IO) {
                context.wipeAccountData(slot)
                if (slot.environment != TdEnvironment.Demo) {
                    val otherEnvironment = if (slot.environment == TdEnvironment.Test) TdEnvironment.Production else TdEnvironment.Test
                    context.wipeAccountData(slot.copy(environment = otherEnvironment))
                }
            }
        } catch (failure: IOException) {
            Log.w("AccountManager", "Could not finish account cleanup", failure)
            return false
        }
        if (!mutate { it.remove(slot.id, signInAgain) }) return false
        forgetSession(slot.id)
        return true
    }

    suspend fun parked(slot: AccountSlot) {
        retireGraph(slot)
        forgetSession(slot.id)
        if (mutableRegistry.value?.activeId == slot.id) refreshActive()
    }

    private fun forgetSession(id: Int) {
        ready.remove(id)
        sessions.remove(id)
        observers.remove(id)?.cancel()
        refreshLoggedIn()
    }

    suspend fun notificationGraph(id: Int): AccountGraph? {
        val initial = registry.filterNotNull().first()
        val entry = initial.entry(id)?.takeIf { it.status == AccountStatus.Ready || it.status == AccountStatus.Legacy }
            ?: return null
        val auth = session(entry)
        return withTimeoutOrNull(7_500) {
            if (auth.state.first { it.step != AuthStep.Starting }.step == AuthStep.Ready) graph(id) else null
        }
    }
}
