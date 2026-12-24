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
import android.media.AudioAttributes
import android.media.RingtoneManager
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

internal data class CallNotification(val token: String, val peer: String?, val accountName: String?)
internal data class CallOpenRequest(val token: String, val accept: Boolean)

internal object CallIntents {
    private const val OPEN = "dev.tgclient.calls.OPEN"
    private const val ACCEPT = "dev.tgclient.calls.ACCEPT"
    const val DECLINE = "dev.tgclient.calls.DECLINE"
    const val HANG_UP = "dev.tgclient.calls.HANG_UP"

    fun open(context: Context, token: String, accept: Boolean = false): PendingIntent {
        val intent = Intent(if (accept) ACCEPT else OPEN, uri(token))
            .setClassName(context, activityAlias(context))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    fun action(context: Context, token: String, action: String): PendingIntent {
        val intent = Intent(context, CallActionReceiver::class.java).setAction(action).setData(uri(token))
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    fun openRequest(context: Context, intent: Intent?): CallOpenRequest? {
        if (intent?.component?.className != activityAlias(context)) return null
        val accept = when (intent.action) {
            OPEN -> false
            ACCEPT -> true
            else -> return null
        }
        return token(intent)?.let { CallOpenRequest(it, accept) }
    }

    fun token(intent: Intent): String? =
        intent.data?.takeIf { it.scheme == "tgclient" && it.host == "call" }?.pathSegments?.singleOrNull()

    private fun activityAlias(context: Context) = "${context.packageName}.calls.OpenCall"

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
        manager.createNotificationChannel(
            NotificationChannel(INCOMING, context.getString(R.string.call_incoming_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
                )
                enableVibration(true)
                setShowBadge(false)
            }
        )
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

    /** Not a CallStyle one: Android throws on it outside a foreground service unless it has a full-screen intent. */
    private fun incoming(call: CallNotification): Notification {
        val decline = CallIntents.action(context, call.token, CallIntents.DECLINE)
        val accept = CallIntents.open(context, call.token, accept = true)
        return builder(INCOMING, call, R.string.call_incoming)
            .setContentTitle(peerName(call))
            .setOngoing(true)
            // Cancelled when the call ends. The timeout only stops the ringing if that news never comes.
            .setTimeoutAfter(RING_TIMEOUT_MS)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.call_decline), decline).build())
            .addAction(Notification.Action.Builder(null, context.getString(R.string.call_accept), accept).build())
            .build().apply { flags = flags or Notification.FLAG_INSISTENT }
    }

    fun startService() {
        manager.createNotificationChannel(
            NotificationChannel(ONGOING, context.getString(R.string.call_ongoing_channel), NotificationManager.IMPORTANCE_LOW).apply {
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
        private const val RING_TIMEOUT_MS = 90_000L
        private const val INCOMING = "incoming_calls"
        private const val ONGOING = "ongoing_calls"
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
