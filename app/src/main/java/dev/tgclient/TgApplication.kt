package dev.tgclient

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
import dev.tgclient.accounts.AccountManager
import dev.tgclient.chats.ChatRepository
import dev.tgclient.files.ChannelMediaCache
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.VideoNoteCamera
import dev.tgclient.media.videoNoteCameraLimiter
import dev.tgclient.messages.MessageRepository
import dev.tgclient.notifications.BackgroundConnection
import dev.tgclient.notifications.MessageNotifications
import dev.tgclient.notifications.NotificationTarget
import dev.tgclient.profile.ChatActionTracker
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.search.SearchRepository
import dev.tgclient.settings.AccountStoragePreferences
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.sharing.ShareShortcuts
import dev.tgclient.ui.ClockFormat
import dev.tgclient.demo.createDemoBackend
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.TdClient
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdException
import org.drinkless.tdlib.TdApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TgApplication : Application(), CameraXConfig.Provider {
    lateinit var graph: AppGraph
        private set

    override fun getCameraXConfig(): CameraXConfig = CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig())
        .setAvailableCamerasLimiter(videoNoteCameraLimiter)
        .setMinimumLoggingLevel(Log.ERROR)
        .build()

    override fun onCreate() {
        super.onCreate()
        ClockFormat.refresh(this)
        graph = AppGraph(this)
        ContextCompat.registerReceiver(
            this,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    ClockFormat.refresh(context)
                    graph.accounts.onClockChanged()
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
}

class AppGraph(private val context: Context) {
    private val tdScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    internal val settings = SettingsPreferences(context.applicationContext, tdScope)
    internal val accounts = AccountManager(context.applicationContext, this, tdScope)
    internal val backgroundConnection = BackgroundConnection(context.applicationContext as Application, accounts.loggedIn, accounts.demoReady, tdScope)
    internal val shareShortcuts = ShareShortcuts(context.applicationContext, accounts, settings, tdScope)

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
    val backgroundConnection = graph.backgroundConnection
    private val demoBackend = if (slot.environment == TdEnvironment.Demo) {
        createDemoBackend(context, slot, tdScope) { !backgroundConnection.foreground.value }
    } else null
    private val tdClient = demoBackend?.let { TdClient(slot, it) } ?: TdClient(slot)
    val files = FileRepository(tdClient, tdScope)
    val storageSettings = AccountStoragePreferences(context, slot, tdScope)
    val videoNoteCamera = VideoNoteCamera(context.applicationContext, slot, tdScope)
    val archive = MessageArchive(context, tdClient, files, storageSettings, tdScope)
    val channelMediaCache = ChannelMediaCache(tdClient, auth, storageSettings, archive, tdScope)
    val chats = ChatRepository(context, tdClient, files, tdScope)
    val search = SearchRepository(context.applicationContext, tdClient, files, tdScope)
    val playback = MediaPlaybackController(context.applicationContext, files, tdClient, accountJob)
    val messages = MessageRepository(context, tdClient, files, archive, tdScope, playback)
    private val chatActions = ChatActionTracker(context, tdClient, tdScope)
    val profiles = ProfileRepository(tdClient, files, tdScope, chatActions)
    val notifications =
        MessageNotifications(
            context.applicationContext, tdClient, auth, files, backgroundConnection, archive, tdScope,
            visible = combine(backgroundConnection.foreground, accounts.active) { foreground, active ->
                foreground && active?.slot == slot
            },
            accountNames = accounts.notificationName(slot.id)
        )

    private data class AccountProfile(val title: String, val phone: String, val avatarId: Int, val firstName: String)

    init {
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
                        graph.shareShortcuts.chatsChanged(slot.id)
                    is TdApi.UpdateFile -> if (update.file.local.isDownloadingCompleted) {
                        graph.shareShortcuts.avatarAvailable(slot.id, update.file.id)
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
            prepared = true
        }
        return tdClient
    }

    suspend fun close() {
        if (closed) return
        demoBackend?.close()
        accountJob.cancelAndJoin()
        notifications.clear()
        withContext(Dispatchers.Main) { playback.release() }
        withContext(Dispatchers.IO) { archive.close() }
        closed = true
    }
}
