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
import android.content.SharedPreferences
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
import dev.tgclient.startupTrace
import dev.tgclient.withAppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class BackgroundConnection(
    private val app: Application,
    hasSignedInAccount: StateFlow<Boolean?>,
    private val demoReady: StateFlow<Boolean>,
    private val scope: CoroutineScope,
    private val initialDisplay: Deferred<Unit>
) : Application.ActivityLifecycleCallbacks {
    private data class Preferences(
        val store: SharedPreferences,
        val enabled: Boolean,
        val notificationAsked: Boolean,
        val batteryAsked: Boolean
    )

    private val preferenceIo = Dispatchers.IO.limitedParallelism(1)
    private val enabledState = MutableStateFlow(false)
    val enabled = enabledState.asStateFlow()
    private val saved = scope.async(preferenceIo) {
        startupTrace("tg:NotificationPreferences") {
            val prefs = preferences(app)
            Preferences(prefs, prefs.getBoolean(KEY_ENABLED, true), prefs.getBoolean(KEY_NOTIFICATION_ASKED, false),
                prefs.getBoolean(KEY_BATTERY_ASKED, false))
        }.also { enabledState.value = it.enabled }
    }
    private lateinit var preferences: Preferences
    private var notificationAsked = false
    private var batteryAsked = false
    private val foregroundState = MutableStateFlow(false)
    val foreground = foregroundState.asStateFlow()
    private val permissionState = MutableStateFlow(!requiresNotificationPermission(Build.VERSION.SDK_INT))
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
            initialDisplay.await()
            permissionState.value = withContext(Dispatchers.IO) { canPostNotifications() }
            preferences = saved.await()
            notificationAsked = preferences.notificationAsked
            batteryAsked = preferences.batteryAsked
            demoReady.collect { if (it) askForPermissions() }
        }
        scope.launch(Dispatchers.Main.immediate) {
            initialDisplay.await()
            val stored = saved.await()
            hasSignedInAccount.collect { signedIn ->
                if (signedIn == null) return@collect
                withContext(preferenceIo) { stored.store.edit().putBoolean(KEY_LOGGED_IN, signedIn).apply() }
                loggedIn = signedIn
                if (loggedIn) {
                    if (enabled.value) startService(app)
                    askForPermissions()
                } else {
                    app.stopService(Intent(app, BackgroundConnectionService::class.java))
                    batteryDialog?.dismiss()
                }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        scope.launch(Dispatchers.Main.immediate) {
            val stored = saved.await().store
            enabledState.value = enabled
            withContext(preferenceIo) { stored.edit().putBoolean(KEY_ENABLED, enabled).apply() }
            if (enabled != enabledState.value) return@launch
            if (enabled && loggedIn) startService(app)
            else app.stopService(Intent(app, BackgroundConnectionService::class.java))
        }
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
        if (!initialDisplay.isCompleted) return
        scope.launch(Dispatchers.Main.immediate) {
            permissionState.value = withContext(Dispatchers.IO) { canPostNotifications() }
            if (resumedActivity !== activity) return@launch
            if (loggedIn && enabled.value) startService(app)
            askForPermissions()
        }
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
        if (!::preferences.isInitialized || (!loggedIn && !demoReady.value) || activity.isFinishing ||
            batteryDialog != null || notificationPromptInFlight
        ) return
        if (requiresNotificationPermission(Build.VERSION.SDK_INT) && !notificationAsked) {
            if (!permissionState.value) {
                val launcher = permissionLauncher ?: return
                notificationAsked = true
                write(preferences.store, KEY_NOTIFICATION_ASKED, true)
                notificationPromptInFlight = true
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
            notificationAsked = true
            write(preferences.store, KEY_NOTIFICATION_ASKED, true)
        }

        if (!loggedIn || batteryAsked) return
        val power = app.getSystemService(PowerManager::class.java)
        if (power.isIgnoringBatteryOptimizations(app.packageName)) return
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
                batteryAsked = true
                write(preferences.store, KEY_BATTERY_ASKED, true)
                show()
            }
    }

    private fun write(prefs: SharedPreferences, key: String, value: Boolean) {
        scope.launch(preferenceIo) { prefs.edit().putBoolean(key, value).apply() }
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

        internal fun startService(context: Context) {
            try {
                startupTrace("tg:BackgroundConnection.start") {
                    context.startForegroundService(Intent(context, BackgroundConnectionService::class.java))
                }
            } catch (error: ForegroundServiceStartNotAllowedException) {
                Log.w(NOTIFICATION_LOG, "Background connection start deferred", error)
            }
        }
    }
}

class BackgroundConnectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val result = goAsync()
        val app = context.applicationContext as TgApplication
        app.graph.finishStartup()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (BackgroundConnection.hasLoginState(app)) {
                    if (BackgroundConnection.shouldRun(app)) BackgroundConnection.startService(app)
                    return@launch
                }
                // Upgrades without a saved login flag can restore an existing TDLib session.
                val signedIn = withTimeoutOrNull(5_000L) { app.graph.accounts.loggedIn.first { it != null } }
                if (signedIn == true) {
                    BackgroundConnection.recordLogin(app)
                    if (BackgroundConnection.shouldRun(app)) BackgroundConnection.startService(app)
                }
            } finally {
                result.finish()
            }
        }
    }
}

class BackgroundConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base.withAppLanguage())
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        (application as TgApplication).graph.finishStartup()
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
            .setContentIntent(NotificationIntents.openSetting(this, "background_connection"))
            .setShowWhen(false)
            .setLocalOnly(true)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0 // Android 12 and 13 allow an untyped foreground service.
        }
        ServiceCompat.startForeground(this, ID, notification, type)
        scope.launch {
            val enabled = withContext(Dispatchers.IO) { BackgroundConnection.shouldRun(this@BackgroundConnectionService) }
            if (!enabled) stopSelf(startId)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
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
