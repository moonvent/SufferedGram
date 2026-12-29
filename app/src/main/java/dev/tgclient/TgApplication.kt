package dev.tgclient

import dev.tgclient.notifications.InAppAlerts
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraXConfig
import androidx.core.content.ContextCompat
import dev.tgclient.archive.MessageArchive
import dev.tgclient.auth.AuthRepository
import dev.tgclient.auth.AuthStep
import dev.tgclient.calls.CallsFeature
import dev.tgclient.media.systemCallAudioBusy
import dev.tgclient.accounts.AccountManager
import dev.tgclient.account.AccountControls
import dev.tgclient.chats.ChatFolders
import dev.tgclient.chats.ChatRepository
import dev.tgclient.files.ChannelMediaCache
import dev.tgclient.files.FileRepository
import dev.tgclient.files.SentOriginals
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.NoteVolumeKeeper
import dev.tgclient.media.RecordedFiles
import dev.tgclient.media.VideoNoteCamera
import dev.tgclient.media.videoNoteCameraLimiter
import dev.tgclient.messages.MessageRepository
import dev.tgclient.newchat.NewChats
import dev.tgclient.notifications.BackgroundConnection
import dev.tgclient.notifications.MessageNotifications
import dev.tgclient.notifications.NotificationTarget
import dev.tgclient.profile.ChatActionTracker
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.search.SearchRepository
import dev.tgclient.settings.AccountStoragePreferences
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.settings.WhatsNewStore
import dev.tgclient.sharing.ShareShortcuts
import dev.tgclient.ui.ClockFormat
import dev.tgclient.demo.createDemoBackend
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.NetworkMonitor
import dev.tgclient.td.tdType
import dev.tgclient.webapps.WebApps
import dev.tgclient.td.TdClient
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdException
import org.drinkless.tdlib.TdApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TgApplication : Application(), CameraXConfig.Provider {
    lateinit var graph: AppGraph
        private set

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base.withAppLanguage())
    }

    override fun getCameraXConfig(): CameraXConfig = CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig())
        .setAvailableCamerasLimiter(videoNoteCameraLimiter)
        .setMinimumLoggingLevel(Log.ERROR)
        .build()

    override fun onCreate(): Unit = startupTrace("tg:Application.onCreate") {
        super.onCreate()
        graph = AppGraph(this)
        graph.watchClock()
    }
}

class AppGraph(private val context: Context) {
    private val tdScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    internal val initialDisplay = CompletableDeferred<Unit>()
    internal val settings = SettingsPreferences(context.applicationContext, tdScope)
    internal val noteVolume = NoteVolumeKeeper(context.applicationContext, settings)
    internal val network = NetworkMonitor(context.applicationContext)
    internal val accounts = AccountManager(context.applicationContext, this, tdScope)
    internal val backgroundConnection = BackgroundConnection(
        context.applicationContext as Application, accounts.loggedIn, accounts.demoReady, tdScope, initialDisplay
    )
    internal val inAppAlerts = InAppAlerts(backgroundConnection.foreground, settings.inAppAlerts, tdScope)
    internal val calls = CallsFeature(context.applicationContext, backgroundConnection.foreground, tdScope)
    internal val callAudioBusy = combine(calls.audioBusy, systemCallAudioBusy(context.applicationContext)) { call, system ->
        call || system
    }.distinctUntilChanged()
    internal val shareShortcuts = ShareShortcuts(context.applicationContext, accounts, settings, tdScope)
    internal val whatsNew = WhatsNewStore(context.applicationContext, tdScope, initialDisplay)

    internal fun finishStartup() {
        initialDisplay.complete(Unit)
    }

    internal fun watchClock() {
        tdScope.launch(Dispatchers.IO) {
            startupTrace("tg:ClockFormat") { ClockFormat.refresh(context) }
            accounts.onClockChanged()
            registerClockReceiver()
        }
    }

    private fun registerClockReceiver() {
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    tdScope.launch(Dispatchers.IO) {
                        ClockFormat.refresh(context)
                        accounts.onClockChanged()
                    }
                }
            },
            IntentFilter().apply {
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_LOCALE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }
    internal fun runNotificationAction(
        action: String, target: NotificationTarget, reply: String?, result: BroadcastReceiver.PendingResult
    ) {
        tdScope.launch {
            try {
                accounts.notificationGraph(target.slotId)?.notifications?.runAction(action, target, reply)
            } finally {
                result.finish()
            }
        }
    }

    init {
        accounts.start()
        tdScope.launch {
            // External entry points and slow or empty launches also need background work.
            delay(3_000)
            finishStartup()
        }
        tdScope.launch(Dispatchers.IO) {
            initialDisplay.await()
            network.start()
        }
        tdScope.launch {
            initialDisplay.await()
            shareShortcuts.start()
            accounts.startNotificationSessions(backgroundConnection)
        }
    }
}

internal class AccountGraph(
    context: Context,
    graph: AppGraph,
    val slot: AccountSlot,
    val auth: AuthRepository,
    parentScope: CoroutineScope
) {
    private val accountJob = SupervisorJob(parentScope.coroutineContext.job)
    private val tdScope = CoroutineScope(parentScope.coroutineContext + accountJob)
    val accounts = graph.accounts
    val settings = graph.settings
    val callAudioBusy = graph.callAudioBusy
    val backgroundConnection = graph.backgroundConnection
    private val demoBackend = if (slot.environment == TdEnvironment.Demo) {
        createDemoBackend(context, slot, tdScope) { !backgroundConnection.foreground.value }
    } else null
    private val tdClient = demoBackend?.let { TdClient(slot, it) } ?: TdClient(slot)
    private val recordedFiles = RecordedFiles(context, tdClient, tdScope)
    val files = FileRepository(tdClient, tdScope, SentOriginals(context, slot), recordedFiles::awaitFinalization)
    val calls = graph.calls.createAccount(tdClient, files, accounts.notificationName(slot.id, always = true), tdScope)
    val storageSettings = AccountStoragePreferences(context, slot, tdScope)
    val videoNoteCamera = VideoNoteCamera(context.applicationContext, slot, tdScope)
    private val archiveStartup = tdScope.async {
        graph.initialDisplay.await()
        auth.state.first { it.step == AuthStep.Ready }
        Unit
    }
    val archive = MessageArchive(context, tdClient, files, storageSettings, tdScope, archiveStartup)
    val channelMediaCache = ChannelMediaCache(tdClient, auth, storageSettings, archive, tdScope)
    val chats = ChatRepository(
        context, tdClient, files, tdScope, graph.initialDisplay,
        keepArchived = { settings.keepArchivedWhenWriting.value != false }
    )
    val search = SearchRepository(context.applicationContext, tdClient, files, tdScope)
    val playback = MediaPlaybackController(context.applicationContext, files, tdClient, settings, graph.noteVolume, accountJob)
    val messages = MessageRepository(context, tdClient, files, archive, tdScope, playback, recordedFiles)
    val webApps = WebApps(context.applicationContext, tdClient, tdScope)
    private val chatActions = ChatActionTracker(context, tdClient, tdScope)
    val profiles = ProfileRepository(tdClient, files, tdScope, chatActions, settings)
    val folders = ChatFolders(tdClient, tdScope)
    val account = AccountControls(tdClient, tdScope)
    val newChats = NewChats(tdClient, files, tdScope)
    val notifications =
        MessageNotifications(
            context.applicationContext, tdClient, auth, files, backgroundConnection, archive, tdScope,
            visible = combine(backgroundConnection.foreground, accounts.active) { foreground, active ->
                foreground && active?.slot == slot
            },
            accountNames = accounts.notificationName(slot.id),
            initialDisplay = graph.initialDisplay,
            inApp = graph.inAppAlerts,
            quietForVoice = {
                val active = accounts.active.value?.slot?.id?.let(accounts::graph)?.playback
                settings.quietVoiceAlerts.value != false && (active ?: playback).playingVoice
            }
        )

    private data class AccountProfile(val title: String, val phone: String, val avatarId: Int, val firstName: String)

    init {
        tdScope.launch {
            auth.state.first { it.step == AuthStep.Ready }
            graph.network.state.collect { network ->
                if (network.changes == 0) return@collect
                try {
                    tdClient.send(TdApi.SetNetworkType(network.kind.tdType))
                } catch (_: TdException) {
                    // TDLib still finds the network by itself, only later.
                }
            }
        }
        var mainUnread = 0
        var archiveUnread = 0
        var profileId = 0L
        var lastProfile: AccountProfile? = null
        fun updateProfile(user: TdApi.User) {
            user.profilePhoto?.small?.let(files::track)
            val firstName = user.firstName.orEmpty()
            val title = listOf(firstName, user.lastName.orEmpty()).filter { it.isNotBlank() }.joinToString(" ")
            val profile = AccountProfile(title, user.phoneNumber.orEmpty(), user.profilePhoto?.small?.id ?: 0, firstName)
            if (profile == lastProfile) return
            lastProfile = profile
            tdScope.launch { accounts.updateProfile(slot, profile.title, profile.phone, profile.avatarId, profile.firstName) }
        }
        tdScope.launch(start = CoroutineStart.UNDISPATCHED) {
            tdClient.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateNewChat, is TdApi.UpdateChatLastMessage, is TdApi.UpdateChatPosition,
                    is TdApi.UpdateChatTitle, is TdApi.UpdateChatPhoto, is TdApi.UpdateChatPermissions ->
                        if (graph.initialDisplay.isCompleted) graph.shareShortcuts.chatsChanged(slot.id)
                    is TdApi.UpdateFile -> if (update.file.local.isDownloadingCompleted) {
                        if (graph.initialDisplay.isCompleted) graph.shareShortcuts.avatarAvailable(slot.id, update.file.id)
                    }
                }
                when (update) {
                    is TdApi.UpdateAuthorizationState -> if (update.authorizationState is TdApi.AuthorizationStateReady) {
                        tdScope.launch {
                            try {
                                val user = tdClient.send(TdApi.GetMe())
                                profileId = user.id
                                updateProfile(user)
                            } catch (error: TdException) {
                                Log.w("AccountGraph", "Could not load account profile (${error.code})")
                            }
                        }
                    }
                    is TdApi.UpdateUser -> if (update.user.id == profileId && profileId != 0L) updateProfile(update.user)
                    is TdApi.UpdateUnreadChatCount -> {
                        when (update.chatList) {
                            is TdApi.ChatListMain -> mainUnread = update.unreadCount + update.markedAsUnreadCount
                            is TdApi.ChatListArchive -> archiveUnread = update.unreadCount + update.markedAsUnreadCount
                            else -> return@collect
                        }
                        accounts.updateUnread(slot.id, mainUnread + archiveUnread)
                    }
                }
            }
        }
    }

    private var prepared = false
    private var closed = false

    suspend fun prepareClient(): TdClient {
        if (!prepared) {
            demoBackend?.prepare()
            archive.start()
            demoBackend?.seedArchive(archive)
            prepared = true
        }
        return tdClient
    }

    suspend fun close() {
        if (closed) return
        demoBackend?.close()
        accountJob.cancelAndJoin()
        calls.close()
        notifications.clear()
        withContext(Dispatchers.Main) { playback.release() }
        withContext(Dispatchers.IO) { archive.close() }
        closed = true
    }
}
