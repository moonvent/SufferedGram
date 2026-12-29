package dev.tgclient

import dev.tgclient.notifications.InAppAlertHost
import androidx.compose.ui.Alignment
import dev.tgclient.ui.grouped
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.os.BundleCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.archive.LocalMessageArchive
import dev.tgclient.media.LocalCallAudioBusy
import dev.tgclient.media.VideoNoteFullscreenHost
import dev.tgclient.auth.AuthScreen
import dev.tgclient.auth.AuthStep
import dev.tgclient.calls.CallsFeature
import dev.tgclient.chats.ChatNavigation
import dev.tgclient.notifications.NotificationOpenTarget
import dev.tgclient.notifications.LocalOpenChatTracker
import dev.tgclient.notifications.NotificationIntents
import dev.tgclient.profile.LocalOpenProfile
import dev.tgclient.profile.LocalProfileRepository
import dev.tgclient.profile.ProfileDestination
import dev.tgclient.profile.ProfileScreen
import dev.tgclient.settings.DisclaimerScreen
import dev.tgclient.settings.WhatsNewScreen
import dev.tgclient.settings.AccessibilityOptions
import dev.tgclient.sharing.IncomingShareNotice
import dev.tgclient.sharing.IncomingSharePicker
import dev.tgclient.sharing.LocalShareRouting
import dev.tgclient.sharing.ShareDestination
import dev.tgclient.sharing.ShareRouting
import dev.tgclient.sharing.ShareRequest
import dev.tgclient.sharing.ShareViewModel
import dev.tgclient.sharing.isShareIntent
import dev.tgclient.td.TdEnvironment
import dev.tgclient.ui.rememberGuardedUriHandler
import dev.tgclient.ui.TgTheme
import dev.tgclient.ui.openInOtherApp
import dev.tgclient.webapps.LocalGuardedLinks
import dev.tgclient.webapps.LocalWebApps
import dev.tgclient.webapps.WebAppHost
import dev.tgclient.webapps.isInternalLink
import kotlinx.coroutines.launch

private val DefaultAccessibility = AccessibilityOptions()

class MainActivity : ComponentActivity() {
    private var requestedNotificationMessage by mutableStateOf<NotificationOpenTarget?>(null)
    private var requestedSetting by mutableStateOf<String?>(null)
    private var requestedLink by mutableStateOf<String?>(null)
    private val shares by viewModels<ShareViewModel>()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyOverrideConfiguration(appLanguageConfiguration())
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?): Unit = startupTrace("tg:MainActivity.onCreate") {
        super.onCreate(savedInstanceState)
        requestedNotificationMessage = savedInstanceState?.getLong(NOTIFICATION_CHAT)?.takeIf { it != 0L }?.let {
            NotificationOpenTarget(
                it, savedInstanceState.getLong(NOTIFICATION_MESSAGE), savedInstanceState.getBoolean(NOTIFICATION_REACTION),
                savedInstanceState.getInt(NOTIFICATION_SLOT)
            )
        }
        requestedSetting = savedInstanceState?.getString(SETTING)
        handleNotificationIntent(intent)
        requestedLink = savedInstanceState?.getString(LINK)
        if (savedInstanceState == null) handleLinkIntent(intent)
        if (shares.request.value == null) {
            val restoredIntent = savedInstanceState?.let { BundleCompat.getParcelable(it, SHARE_INTENT, Intent::class.java) }
            val shareIntent = restoredIntent ?: intent
            if (shareIntent.isShareIntent() && (savedInstanceState == null || restoredIntent != null)) {
                val restoredChat = savedInstanceState?.getLong(SHARE_CHAT)?.takeIf { it != 0L }?.let {
                    ShareDestination(savedInstanceState.getInt(SHARE_SLOT), it, savedInstanceState.getString(SHARE_TITLE).orEmpty())
                }
                setIntent(shareIntent)
                shares.start(
                    shareIntent, cold = savedInstanceState?.getBoolean(SHARE_COLD) ?: true,
                    restoredId = savedInstanceState?.getString(SHARE_ID), destination = restoredChat
                )
            }
        }
        enableEdgeToEdge()
        val graph = (application as TgApplication).graph
        if (savedInstanceState == null) graph.calls.openFromNotification(intent)

        setContent {
            val accessibility by graph.settings.accessibility.collectAsStateWithLifecycle()
            val share by shares.request.collectAsStateWithLifecycle()
            TgTheme(accessibility ?: DefaultAccessibility) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    val accepted by graph.settings.disclaimerAccepted.collectAsStateWithLifecycle()
                    when (accepted) {
                        null -> share?.let { BackHandler { finishShare(it) } }
                        false -> {
                            share?.let {
                                IncomingShareNotice(it.id, R.string.incoming_share_disclaimer)
                                BackHandler { finishShare(it) }
                            }
                            DisclaimerScreen(
                                onAccept = graph.settings::acceptDisclaimer,
                                onClose = { graph.settings.declineDisclaimer(::finishAndRemoveTask) },
                                onBack = share?.let { { finishShare(it) } }
                            )
                        }
                        true -> Box(Modifier.fillMaxSize()) {
                            NormalFlow(graph, share)
                            graph.calls.Host()
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun NormalFlow(graph: AppGraph, share: ShareRequest?) {
        val active by graph.accounts.active.collectAsStateWithLifecycle()
        val message by graph.accounts.message.collectAsStateWithLifecycle()
        val target = requestedNotificationMessage
        LaunchedEffect(message) {
            message?.let {
                Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                graph.accounts.clearMessage()
            }
        }
        LaunchedEffect(target) {
            if (target != null && (!graph.accounts.openFromNotification(target.slotId) || target.chatId == 0L)) {
                requestedNotificationMessage = null
            }
        }
        val account = active ?: return
        key(account.slot.id) {
            val auth by account.auth.state.collectAsStateWithLifecycle()
            if (auth.step == AuthStep.Ready) {
                graph.accounts.graph(account.slot.id)?.let { AccountFlow(it, share) }
            } else {
                val canCancel = account.canCancel && !auth.busy &&
                    auth.step != AuthStep.SigningOut && auth.step != AuthStep.CleanupFailed
                BackHandler(enabled = account.canCancel) { if (canCancel) graph.accounts.cancelLogin() }
                AuthScreen(auth, account.auth, if (canCancel) graph.accounts::cancelLogin else null)
                share?.let {
                    if (auth.step != AuthStep.Starting) IncomingShareNotice(it.id, R.string.incoming_share_sign_in)
                    BackHandler { finishShare(it) }
                }
            }
        }
    }

    @Composable
    private fun AccountFlow(graph: AccountGraph, share: ShareRequest?) = CallsFeature.ProvideAccount(graph.calls) {
        val app = (application as TgApplication).graph
        val target = requestedNotificationMessage
        var profile by remember { mutableStateOf<ProfileDestination?>(null) }
        var listShown by remember { mutableStateOf(true) }
        LaunchedEffect(share?.id, share?.destination) {
            val destination = share?.destination
            if (destination != null && destination.slotId != graph.slot.id) shares.shortcutUnavailable(share.id)
            if (destination != null) profile = null
        }
        val failures = share?.draft?.failed ?: 0
        if (share?.destination != null && share.shortcut != null && failures > 0) {
            val warning = pluralStringResource(R.plurals.incoming_share_files_failed, failures, failures.grouped())
            LaunchedEffect(share.id) { Toast.makeText(this@MainActivity, warning, Toast.LENGTH_SHORT).show() }
        }
        val systemUriHandler = LocalUriHandler.current
        val defaultUriHandler = remember(systemUriHandler) {
            object : UriHandler {
                // This app may be the system's choice for these links, which would bring them straight back.
                override fun openUri(uri: String) =
                    if (isInternalLink(uri)) openInOtherApp(this@MainActivity, uri) else systemUriHandler.openUri(uri)
            }
        }
        val uriHandler = if (graph.slot.environment == TdEnvironment.Demo) {
            remember {
                object : UriHandler {
                    override fun openUri(uri: String) {
                        Toast.makeText(this@MainActivity, R.string.demo_external_link, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else rememberGuardedUriHandler(defaultUriHandler)
        val linkScope = rememberCoroutineScope()
        // Links to chats and mini apps open here; the rest, and what TDLib cannot resolve, asks before leaving the app.
        val internalLinks = remember(graph, uriHandler, linkScope) {
            object : UriHandler {
                override fun openUri(uri: String) {
                    if (!isInternalLink(uri)) uriHandler.openUri(uri)
                    else linkScope.launch { if (!graph.webApps.openLink(uri)) uriHandler.openUri(uri) }
                }
            }
        }
        LaunchedEffect(requestedLink) {
            requestedLink?.let(internalLinks::openUri)
            requestedLink = null
        }
        LaunchedEffect(graph) {
            graph.webApps.sharedTexts.collect { text ->
                profile = null
                setIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text))
                shares.start(intent, cold = false)
            }
        }
        val routing = remember(share?.id) {
            ShareRouting(move = shares::move, sent = { share?.let { shares.sent(it.id) } })
        }
        CompositionLocalProvider(
            LocalShareRouting provides routing,
            LocalUriHandler provides internalLinks,
            LocalGuardedLinks provides uriHandler,
            LocalWebApps provides graph.webApps,
            LocalMessageArchive provides graph.archive,
            LocalCallAudioBusy provides graph.callAudioBusy,
            LocalProfileRepository provides graph.profiles,
            LocalOpenChatTracker provides graph.notifications,
            LocalOpenProfile provides { destination ->
                profile = destination.copy(
                    onOpenChat = { chatId ->
                        profile = null
                        destination.onOpenChat(chatId)
                    },
                    onOpenMedia = destination.onOpenMedia?.let { open ->
                        {
                            profile = null
                            open()
                        }
                    },
                    onSearchTag = destination.onSearchTag?.let { search ->
                        { tag ->
                            profile = null
                            search(tag)
                        }
                    }
                )
            }
        ) {
            val choosing = share != null && share.destination == null
            val whatsNew by app.whatsNew.pending.collectAsStateWithLifecycle()
            // Never in the way of a share or a chat opened from a notification: it waits for a plain launch.
            val showWhatsNew = whatsNew.isNotEmpty() && share == null && target == null && requestedLink == null && requestedSetting == null
            Box(Modifier.fillMaxSize()) {
                Box(if (choosing || showWhatsNew) Modifier.clearAndSetSemantics {} else Modifier) {
                    ChatNavigation(
                        graph, target?.takeIf { it.slotId == graph.slot.id && it.chatId != 0L }, profileOpen = profile != null,
                        onNotificationOpened = {
                            requestedNotificationMessage = null
                            profile = null
                        },
                        onLinkOpened = { profile = null },
                        requestedSetting = requestedSetting,
                        onSettingOpened = {
                            requestedSetting = null
                            profile = null
                        },
                        onListShown = { listShown = it },
                        share = share,
                        onShareClosed = ::finishShare,
                        onShareReopen = { shares.reopen(it.id) },
                        onFirstChatListDraw = app::finishStartup
                    )
                    profile?.let { ProfileScreen(it, graph.files, onClose = { profile = null }) }
                    VideoNoteFullscreenHost(graph.playback, graph.files)
                    WebAppHost(graph.webApps)
                }
                if (choosing) {
                    key(share.id, graph.slot.id) {
                        IncomingSharePicker(graph, share, shares) { finishShare(share) }
                    }
                }
                if (showWhatsNew) WhatsNewScreen(whatsNew, onDone = app.whatsNew::dismiss)
                // The chat list shows new messages of its own account by itself.
                InAppAlertHost(
                    app.inAppAlerts, hidden = { choosing || showWhatsNew || listShown && profile == null && it.slotId == graph.slot.id },
                    Modifier.align(Alignment.TopCenter)
                ) {
                    requestedNotificationMessage = NotificationOpenTarget(it.chatId, it.messageId, false, it.slotId, keepScreens = true)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if ((application as TgApplication).graph.calls.openFromNotification(intent)) {
            setIntent(intent)
        } else if (intent.isShareIntent()) {
            setIntent(intent)
            requestedNotificationMessage = null
            requestedLink = null
            shares.start(intent, cold = shares.request.value?.cold == true)
        } else if (handleNotificationIntent(intent) || handleLinkIntent(intent)) {
            shares.clear()
            setIntent(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        requestedNotificationMessage?.let {
            outState.putLong(NOTIFICATION_CHAT, it.chatId)
            outState.putLong(NOTIFICATION_MESSAGE, it.messageId)
            outState.putBoolean(NOTIFICATION_REACTION, it.reaction)
            outState.putInt(NOTIFICATION_SLOT, it.slotId)
        }
        requestedLink?.let { outState.putString(LINK, it) }
        requestedSetting?.let { outState.putString(SETTING, it) }
        shares.request.value?.let {
            outState.putParcelable(SHARE_INTENT, intent)
            outState.putString(SHARE_ID, it.id)
            outState.putBoolean(SHARE_COLD, it.cold)
            it.destination?.let { destination ->
                outState.putInt(SHARE_SLOT, destination.slotId)
                outState.putLong(SHARE_CHAT, destination.chatId)
                outState.putString(SHARE_TITLE, destination.title)
            }
        }
    }

    private fun finishShare(request: ShareRequest) {
        if (shares.request.value?.id != request.id) return
        shares.clear()
        if (intent.isShareIntent()) setIntent(Intent(Intent.ACTION_MAIN))
        if (request.cold) finishAndRemoveTask()
    }

    private fun handleNotificationIntent(intent: Intent?): Boolean {
        val setting = NotificationIntents.settingEntry(this, intent)
        if (setting != null) requestedSetting = setting
        else requestedNotificationMessage = NotificationIntents.openTarget(this, intent) ?: return false
        intent?.action = null
        intent?.data = null
        return true
    }

    /** A t.me or tg: link opened in another app. It waits for the sign-in like a notification does. */
    private fun handleLinkIntent(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_VIEW) return false
        val link = intent.dataString?.takeIf(::isInternalLink) ?: return false
        // Reopening the app from the recent apps repeats the intent that started it.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return false
        requestedNotificationMessage = null
        requestedLink = link
        intent.action = null
        intent.data = null
        return true
    }

    private companion object {
        const val LINK = "link"
        const val SETTING = "setting"
        const val NOTIFICATION_CHAT = "notification_chat"
        const val NOTIFICATION_MESSAGE = "notification_message"
        const val NOTIFICATION_REACTION = "notification_reaction"
        const val NOTIFICATION_SLOT = "notification_slot"
        const val SHARE_INTENT = "share_intent"
        const val SHARE_ID = "share_id"
        const val SHARE_COLD = "share_cold"
        const val SHARE_SLOT = "share_slot"
        const val SHARE_CHAT = "share_chat"
        const val SHARE_TITLE = "share_title"
    }
}
