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
import dev.tgclient.auth.AuthStep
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
import dev.tgclient.ui.ClockFormat
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
                    val state = graph.auth.state.value
                    if (state.step == AuthStep.Ready) {
                        val account = graph.account(state.environment)
                        account.chats.onClockChanged()
                        account.messages.onClockChanged()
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
}

class AppGraph(context: Context) {
    private val tdScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    internal val settings = SettingsPreferences(context.applicationContext, tdScope)
    val auth = AuthRepository(context, tdScope) { account(it).prepareClient() }
    internal val backgroundConnection = BackgroundConnection(context.applicationContext as Application, auth, tdScope)
    private val production by lazy { AccountGraph(context, this, TdEnvironment.Production, tdScope) }
    private val test by lazy { AccountGraph(context, this, TdEnvironment.Test, tdScope) }

    internal fun account(environment: TdEnvironment): AccountGraph = when (environment) {
        TdEnvironment.Production -> production
        TdEnvironment.Test -> test
    }

    internal fun runNotificationAction(
        action: String, target: NotificationTarget, reply: String?, result: BroadcastReceiver.PendingResult
    ) {
        tdScope.launch {
            try {
                val state = auth.state.value
                if (state.step == AuthStep.Starting || state.environment == target.environment) {
                    account(target.environment).notifications.runAction(action, target, reply)
                }
            } finally {
                result.finish()
            }
        }
    }

    init {
        auth.start()
    }
}

internal class AccountGraph(
    context: Context,
    graph: AppGraph,
    environment: TdEnvironment,
    tdScope: CoroutineScope
) {
    val auth = graph.auth
    val settings = graph.settings
    val backgroundConnection = graph.backgroundConnection
    private val tdClient = TdClient(environment)
    val files = FileRepository(tdClient, tdScope)
    val storageSettings = AccountStoragePreferences(context, environment, tdScope)
    val videoNoteCamera = VideoNoteCamera(context.applicationContext, environment, tdScope)
    val archive = MessageArchive(context, tdClient, files, storageSettings, tdScope)
    val channelMediaCache = ChannelMediaCache(tdClient, auth, storageSettings, archive, tdScope)
    val chats = ChatRepository(context, tdClient, files, tdScope)
    val search = SearchRepository(context.applicationContext, tdClient, files, tdScope)
    val messages = MessageRepository(context, tdClient, files, archive, tdScope)
    private val chatActions = ChatActionTracker(context, tdClient, tdScope)
    val profiles = ProfileRepository(tdClient, files, tdScope, chatActions)
    val playback = MediaPlaybackController(context.applicationContext, files, tdClient)
    val notifications =
        MessageNotifications(context.applicationContext, tdClient, auth, files, backgroundConnection, archive, tdScope)

    private var prepared = false

    suspend fun prepareClient(): TdClient {
        if (!prepared) {
            archive.start()
            prepared = true
        }
        return tdClient
    }
}
