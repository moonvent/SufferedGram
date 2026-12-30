package dev.tgclient.calls

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.tgclient.R
import dev.tgclient.TgApplication
import dev.tgclient.withAppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** [seen]: the call has already been on screen, so it does not take the screen over again. */
internal data class CallNotification(
    val token: String, val peer: String?, val accountName: String?, val seen: Boolean = false
)
internal data class CallOpenRequest(val token: String, val accept: Boolean)

internal object CallIntents {
    private const val OPEN = "dev.tgclient.calls.OPEN"
    private const val ACCEPT = "dev.tgclient.calls.ACCEPT"
    const val DECLINE = "dev.tgclient.calls.DECLINE"
    const val HANG_UP = "dev.tgclient.calls.HANG_UP"

    fun open(context: Context, token: String, accept: Boolean = false): PendingIntent {
        val intent = activity(context, token).setAction(if (accept) ACCEPT else OPEN)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    fun activity(context: Context, token: String): Intent =
        Intent(OPEN, uri(token), context, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun action(context: Context, token: String, action: String): PendingIntent {
        val intent = Intent(context, CallActionReceiver::class.java).setAction(action).setData(uri(token))
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    fun openRequest(intent: Intent): CallOpenRequest? =
        token(intent)?.let { CallOpenRequest(it, accept = intent.action == ACCEPT) }

    fun token(intent: Intent): String? =
        intent.data?.takeIf { it.scheme == "tgclient" && it.host == "call" }?.pathSegments?.singleOrNull()

    private fun uri(token: String) = Uri.Builder().scheme("tgclient").authority("call").appendPath(token).build()
}

internal class CallNotifications(private val context: Context) {
    private val manager by lazy { context.getSystemService(NotificationManager::class.java) }
    private var posted = emptyMap<String, CallNotification>()

    fun showIncoming(calls: List<CallNotification>) {
        if (calls.isEmpty() && posted.isEmpty()) return
        val next = calls.associateBy(CallNotification::token)
        for (token in posted.keys - next.keys) manager.cancel(token, INCOMING_ID)
        if (next.isEmpty()) {
            posted = emptyMap()
            return
        }
        createIncomingChannel()
        if (!manager.areNotificationsEnabled()) {
            posted = emptyMap()
            return
        }

        for ((token, call) in next) {
            if (posted[token] == call) continue
            manager.notify(token, INCOMING_ID, incoming(call))
        }
        posted = next
    }

    // CallSounds rings. A channel keeps the sound it was created with, so the one that rang by itself is replaced.
    private fun createIncomingChannel() {
        manager.deleteNotificationChannel(RINGING_CHANNEL)
        manager.createNotificationChannel(
            NotificationChannel(INCOMING, context.getString(R.string.call_incoming_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
    }

    /** False when the user has turned the notifications of incoming calls off or made them silent. */
    fun mayRing(): Boolean {
        createIncomingChannel()
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(INCOMING).importance >= NotificationManager.IMPORTANCE_DEFAULT
    }

    private fun incoming(call: CallNotification): Notification {
        val decline = CallIntents.action(context, call.token, CallIntents.DECLINE)
        val accept = CallIntents.open(context, call.token, accept = true)
        val builder = builder(INCOMING, call, R.string.call_incoming)
            .setContentTitle(peerName(call))
            .setOngoing(true)
            // Cancelled when the call ends. The timeout is for the case that this news never comes.
            .setTimeoutAfter(INCOMING_TIMEOUT_MS)
        // Android throws on a CallStyle outside a foreground service unless it has a full-screen intent.
        return if (call.seen) {
            builder.addAction(Notification.Action.Builder(null, context.getString(R.string.call_decline), decline).build())
                .addAction(Notification.Action.Builder(null, context.getString(R.string.call_accept), accept).build())
                .build()
        } else {
            builder.setStyle(Notification.CallStyle.forIncomingCall(person(call), decline, accept).setIsVideo(false))
                .setFullScreenIntent(CallIntents.open(context, call.token), true)
                .build()
        }
    }

    fun startService() {
        // Android hides notifications of a low importance on the lock screen, and there this one is the way back to the call.
        manager.deleteNotificationChannel(HIDDEN_CHANNEL)
        manager.createNotificationChannel(
            NotificationChannel(ONGOING, context.getString(R.string.call_ongoing_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
        try {
            ContextCompat.startForegroundService(context, Intent(context, CallService::class.java))
        } catch (_: ForegroundServiceStartNotAllowedException) {
            Log.w(TAG, "Call service startup requires a foreground activity")
        } catch (error: SecurityException) {
            Log.w(TAG, "Call service startup was denied", error)
        }
    }

    fun ongoing(call: CallNotification): Notification {
        val style = Notification.CallStyle.forOngoingCall(
            person(call), CallIntents.action(context, call.token, CallIntents.HANG_UP)
        ).setIsVideo(false)
        return builder(ONGOING, call, R.string.call_ongoing_channel)
            .setStyle(style)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun person(call: CallNotification) = Person.Builder()
        .setName(peerName(call))
        .build()

    private fun peerName(call: CallNotification) =
        call.peer?.takeIf(String::isNotBlank) ?: context.getString(R.string.call_unknown_peer)

    private fun builder(channel: String, call: CallNotification, text: Int): Notification.Builder {
        val title = context.getString(text)
        val label = call.accountName?.let { context.getString(R.string.call_notification_account, title, it) } ?: title
        return Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_call_phone)
            .setContentText(label)
            .setContentIntent(CallIntents.open(context, call.token))
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
    }

    companion object {
        const val TAG = "CallNotifications"
        const val ONGOING_ID = 2
        private const val INCOMING_ID = 1
        private const val INCOMING_TIMEOUT_MS = 90_000L
        private const val RINGING_CHANNEL = "incoming_calls"
        private const val INCOMING = "incoming_calls_screen"
        private const val HIDDEN_CHANNEL = "ongoing_calls"
        private const val ONGOING = "ongoing_calls_visible"
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = CallIntents.token(intent) ?: return
        (context.applicationContext as TgApplication).graph.calls.runNotificationAction(intent.action, token)
    }
}

class CallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var updates: Job? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base.withAppLanguage())
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val feature = (application as TgApplication).graph.calls
        val call = feature.currentOngoingNotification()
        if (call == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val notifications = CallNotifications(this)
        try {
            ServiceCompat.startForeground(
                this, CallNotifications.ONGOING_ID, notifications.ongoing(call),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } catch (error: SecurityException) {
            Log.w(CallNotifications.TAG, "Unable to promote call service to the foreground", error)
            stopSelf(startId)
            return START_NOT_STICKY
        } catch (_: ForegroundServiceStartNotAllowedException) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        updates?.cancel()
        updates = scope.launch {
            val manager = getSystemService(NotificationManager::class.java)
            var shown = call
            feature.ongoingNotifications().collect { active ->
                if (active == null) {
                    stopSelf(startId)
                } else if (active != shown) {
                    manager.notify(CallNotifications.ONGOING_ID, notifications.ongoing(active))
                    shown = active
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
