package dev.tgclient.notifications

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.tgclient.MainActivity
import dev.tgclient.R
import dev.tgclient.TgApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class BackgroundConnection(
    private val app: Application,
    hasSignedInAccount: StateFlow<Boolean?>,
    private val demoReady: StateFlow<Boolean>,
    scope: CoroutineScope
) : Application.ActivityLifecycleCallbacks {
    private val prefs = preferences(app)
    private val enabledState = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled = enabledState.asStateFlow()
    private val foregroundState = MutableStateFlow(false)
    val foreground = foregroundState.asStateFlow()
    private val permissionState = MutableStateFlow(canPostNotifications())
    val notificationPermission = permissionState.asStateFlow()
    private var startedActivities = 0
    private var resumedActivity: MainActivity? = null
    private var permissionLauncher: ActivityResultLauncher<String>? = null
    private var batteryDialog: AlertDialog? = null
    private var loggedIn = false
    private var notificationPromptInFlight = false

    init {
        app.registerActivityLifecycleCallbacks(this)
        scope.launch(Dispatchers.Main.immediate) {
            demoReady.collect { if (it) askForPermissions() }
        }
        scope.launch(Dispatchers.Main.immediate) {
            hasSignedInAccount.collect { signedIn ->
                loggedIn = signedIn ?: return@collect
                prefs.edit().putBoolean(KEY_LOGGED_IN, loggedIn).apply()
                if (loggedIn) {
                    startIfEnabled(app)
                    askForPermissions()
                } else {
                    app.stopService(Intent(app, BackgroundConnectionService::class.java))
                    batteryDialog?.dismiss()
                }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        enabledState.value = enabled
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) startIfEnabled(app)
        else app.stopService(Intent(app, BackgroundConnectionService::class.java))
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        if (activity !is MainActivity || !requiresNotificationPermission(Build.VERSION.SDK_INT)) return
        permissionLauncher = activity.activityResultRegistry.register(
            "notificationPermission", activity, ActivityResultContracts.RequestPermission()
        ) {
            notificationPromptInFlight = false
            permissionState.value = canPostNotifications()
            askForPermissions()
        }
    }

    override fun onActivityStarted(activity: Activity) {
        startedActivities++
        foregroundState.value = true
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity !is MainActivity) return
        resumedActivity = activity
        permissionState.value = canPostNotifications()
        if (loggedIn) startIfEnabled(app)
        askForPermissions()
    }

    override fun onActivityPaused(activity: Activity) {
        if (resumedActivity === activity) resumedActivity = null
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivities--
        foregroundState.value = startedActivities > 0
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) {
        if (batteryDialog?.ownerActivity === activity) batteryDialog?.dismiss()
    }

    private fun askForPermissions() {
        val activity = resumedActivity ?: return
        if ((!loggedIn && !demoReady.value) || activity.isFinishing || batteryDialog != null || notificationPromptInFlight) return
        if (requiresNotificationPermission(Build.VERSION.SDK_INT) && !prefs.getBoolean(KEY_NOTIFICATION_ASKED, false)) {
            prefs.edit().putBoolean(KEY_NOTIFICATION_ASKED, true).apply()
            if (!canPostNotifications()) {
                val launcher = permissionLauncher ?: return
                notificationPromptInFlight = true
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }

        if (!loggedIn) return
        val power = app.getSystemService(PowerManager::class.java)
        if (prefs.getBoolean(KEY_BATTERY_ASKED, false) || power.isIgnoringBatteryOptimizations(app.packageName)) return
        batteryDialog = AlertDialog.Builder(activity)
            .setTitle(R.string.notification_battery_title)
            .setMessage(R.string.notification_battery_explanation)
            .setPositiveButton(R.string.notification_battery_continue) { _, _ ->
                val request = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.fromParts("package", app.packageName, null)
                )
                try {
                    activity.startActivity(request)
                } catch (_: ActivityNotFoundException) {
                    Log.w(NOTIFICATION_LOG, "Battery optimization settings unavailable")
                }
            }
            .setNegativeButton(R.string.notification_battery_skip, null)
            .create().apply {
                setOwnerActivity(activity)
                setOnDismissListener { batteryDialog = null }
                prefs.edit().putBoolean(KEY_BATTERY_ASKED, true).apply()
                show()
            }
    }

    private fun canPostNotifications() =
        !requiresNotificationPermission(Build.VERSION.SDK_INT) ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

    companion object {
        private const val KEY_ENABLED = "background_enabled"
        private const val KEY_LOGGED_IN = "logged_in"
        private const val KEY_NOTIFICATION_ASKED = "notification_asked"
        private const val KEY_BATTERY_ASKED = "battery_asked"

        private fun preferences(context: Context) =
            context.getSharedPreferences("notifications", Context.MODE_PRIVATE)

        internal fun shouldRun(context: Context): Boolean = preferences(context).let {
            it.getBoolean(KEY_ENABLED, true) && it.getBoolean(KEY_LOGGED_IN, false)
        }

        internal fun hasLoginState(context: Context): Boolean = preferences(context).contains(KEY_LOGGED_IN)

        internal fun recordLogin(context: Context) {
            preferences(context).edit().putBoolean(KEY_LOGGED_IN, true).apply()
        }

        internal fun startIfEnabled(context: Context) {
            if (!shouldRun(context)) return
            try {
                context.startForegroundService(Intent(context, BackgroundConnectionService::class.java))
            } catch (error: ForegroundServiceStartNotAllowedException) {
                Log.w(NOTIFICATION_LOG, "Background connection start deferred", error)
            }
        }
    }
}

class BackgroundConnectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (BackgroundConnection.hasLoginState(context)) {
            BackgroundConnection.startIfEnabled(context)
            return
        }

        // Upgrades from releases without a saved login flag can restore an existing TDLib session.
        val result = goAsync()
        val app = context.applicationContext as TgApplication
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val signedIn = withTimeoutOrNull(5_000L) { app.graph.accounts.loggedIn.first { it != null } }
                if (signedIn == true) {
                    BackgroundConnection.recordLogin(app)
                    BackgroundConnection.startIfEnabled(app)
                }
            } finally {
                result.finish()
            }
        }
    }
}

class BackgroundConnectionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        OLD_CHANNELS.forEach(manager::deleteNotificationChannel)
        // An app cannot hide a foreground service notification itself: Android shows an app-created NONE or MIN
        // channel at LOW for it. Only the user can block the channel (Settings has a row that opens it); the
        // service then keeps running and Android lists it under active apps.
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL, getString(R.string.notification_background_connection), NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = getString(R.string.notification_background_channel_description)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_background_connection))
            .setContentText(getString(R.string.notification_background_running))
            .setContentIntent(NotificationIntents.open(this))
            .setShowWhen(false)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0 // Android 12 and 13 allow an untyped foreground service.
        }
        ServiceCompat.startForeground(this, ID, notification, type)
        if (BackgroundConnection.shouldRun(this)) return START_STICKY
        stopSelf(startId)
        return START_NOT_STICKY
    }

    private companion object {
        val OLD_CHANNELS = listOf("background_connection", "background_connection_hidden")
        const val CHANNEL = BACKGROUND_CONNECTION_CHANNEL
        const val ID = 1
    }
}

internal const val BACKGROUND_CONNECTION_CHANNEL = "background_connection_quiet"

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
internal fun requiresNotificationPermission(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU
