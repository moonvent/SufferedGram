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
import dev.tgclient.chats.ChatRepository
import dev.tgclient.files.ChannelMediaCache
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.VideoNoteCamera
import dev.tgclient.media.videoNoteCameraLimiter
import dev.tgclient.messages.MessageRepository
import dev.tgclient.notifications.BackgroundConnection
import dev.tgclient.notifications.MessageNotifications
import dev.tgclient.profile.ChatActionTracker
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.search.SearchRepository
import dev.tgclient.settings.SettingsPreferences
import dev.tgclient.ui.ClockFormat
import dev.tgclient.td.TdClient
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
                    graph.chats.onClockChanged()
                    graph.messages.onClockChanged()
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
    private val tdClient = TdClient()
    val auth = AuthRepository(context, tdClient, tdScope)
    val files = FileRepository(tdClient, tdScope)
    internal val settings = SettingsPreferences(context.applicationContext, tdScope)
    internal val videoNoteCamera = VideoNoteCamera(context.applicationContext, tdScope)
    internal val archive = MessageArchive(context, tdClient, files, settings, tdScope)
    internal val channelMediaCache = ChannelMediaCache(tdClient, auth, settings, archive, tdScope)
    val chats = ChatRepository(context, tdClient, files, tdScope)
    internal val search = SearchRepository(context.applicationContext, tdClient, files, tdScope)
    val messages = MessageRepository(context, tdClient, files, tdScope)
    internal val chatActions = ChatActionTracker(context, tdClient, tdScope)
    internal val profiles = ProfileRepository(tdClient, files, tdScope, chatActions)
    internal val playback = MediaPlaybackController(context.applicationContext, files, tdClient)
    internal val backgroundConnection = BackgroundConnection(context.applicationContext as Application, auth, tdScope)
    internal val notifications = MessageNotifications(context.applicationContext, tdClient, auth, files, backgroundConnection, archive, tdScope)

    init {
        tdScope.launch {
            archive.start()
            auth.start()
        }
    }
}
