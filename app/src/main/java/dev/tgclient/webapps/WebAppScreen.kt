package dev.tgclient.webapps

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.ui.grouped
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal val LocalWebApps = staticCompositionLocalOf<WebApps?> { null }

/** Host of the page that demo mode serves from the app's assets instead of the network. */
internal const val DEMO_WEB_APP = "https://demo.invalid/"

private fun ColorScheme.webAppTheme() = TdApi.ThemeParameters(
    surface.rgb(), surfaceContainer.rgb(), surfaceContainer.rgb(), surfaceContainer.rgb(), surfaceContainerLow.rgb(),
    outlineVariant.rgb(), onSurface.rgb(), primary.rgb(), primary.rgb(), onSurfaceVariant.rgb(), error.rgb(),
    onSurfaceVariant.rgb(), primary.rgb(), primary.rgb(), onPrimary.rgb()
)

private fun Color.rgb() = toArgb() and 0xFF_FFFF

/** Shows the running mini app, its first-start question and invitations to chats over everything else. */
@Composable
internal fun WebAppHost(apps: WebApps) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val theme = remember(colors) { colors.webAppTheme() }
    LaunchedEffect(apps, theme) { apps.setTheme(theme) }
    LaunchedEffect(apps) {
        apps.notices.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
    val stage by apps.stage.collectAsStateWithLifecycle()
    when (val current = stage) {
        null -> Unit
        is WebAppStage.Confirm -> StartQuestion(current, onDismiss = apps::close) { apps.confirm(current, it) }
        is WebAppStage.Loading -> WebAppWindow(apps::close) {
            WebAppBar(current.botName, colors.surfaceContainer, back = false, onNavigate = apps::close)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        is WebAppStage.Running -> key(current.app.number) { RunningApp(apps, current.app, theme) }
    }
    val invite by apps.invite.collectAsStateWithLifecycle()
    invite?.let { InviteDialog(it, apps) }
}

@Composable
private fun WebAppWindow(onBack: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Dialog(onBack, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BackHandler(onBack = onBack)
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer).safeDrawingPadding().imePadding(),
            content = content
        )
    }
}

@Composable
private fun WebAppBar(title: String, color: Color, back: Boolean, onNavigate: () -> Unit, onReload: (() -> Unit)? = null) {
    val ink = if (color.luminance() > 0.4f) Color.Black else Color.White
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(color).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onNavigate) {
            Icon(
                painterResource(if (back) R.drawable.ic_back else R.drawable.ic_close),
                stringResource(if (back) R.string.back else R.string.web_app_close), tint = ink
            )
        }
        Text(
            title, Modifier.weight(1f).semantics { heading() }, color = ink, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (onReload != null) Box {
            IconButton(onClick = { menu = true }) {
                Icon(painterResource(R.drawable.ic_overflow), stringResource(R.string.web_app_menu), tint = ink)
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.web_app_reload)) }, onClick = { menu = false; onReload() })
            }
        }
    }
}

/** State of one running page and its side of the JavaScript bridge. All of it lives on the main thread. */
private class WebAppPage(
    val app: RunningWebApp, private val apps: WebApps, private val scope: CoroutineScope,
    private val density: Float, private val notify: (Int) -> Unit
) {
    var view: WebView? = null
    var theme = TdApi.ThemeParameters()
    var links: UriHandler? = null
    var haptics: HapticFeedback? = null
    var keyboard: SoftwareKeyboardController? = null

    var main by mutableStateOf(WebAppButton())
    var secondary by mutableStateOf(WebAppButton())
    var back by mutableStateOf(false)
    var confirmClosing by mutableStateOf(false)
    var header by mutableStateOf<Int?>(null)
    var background by mutableStateOf<Int?>(null)
    var loading by mutableStateOf(true)
    var failed by mutableStateOf(false)
    var popup by mutableStateOf<WebAppPopup?>(null)
    var question by mutableStateOf<Question?>(null)
    var closing by mutableStateOf(false)

    enum class Question { Write, Phone }

    private val origin = webOrigin(app.url)
    private var touchedAt = 0L

    fun touched() {
        touchedAt = SystemClock.uptimeMillis()
    }

    // A page may lead the user elsewhere only as an answer to their touch.
    fun afterTouch() = SystemClock.uptimeMillis() - touchedAt < 10_000L

    fun send(type: String, data: JSONObject = JSONObject()) {
        view?.evaluateJavascript(
            "window.Telegram&&window.Telegram.WebView&&window.Telegram.WebView.receiveEvent(${JSONObject.quote(type)},$data)", null
        )
    }

    fun sendTheme() = send("theme_changed", JSONObject().put("theme_params", theme.toJson()))

    fun sendViewport() {
        val page = view ?: return
        send("viewport_changed", JSONObject().put("height", page.height / density).put("width", page.width / density)
            .put("is_state_stable", true).put("is_expanded", true))
    }

    fun started() {
        loading = true
        failed = false
    }

    /**
     * Forgets what the previous document asked for. Called before the next one is requested: a fast page sets up
     * its buttons before onPageStarted arrives.
     */
    fun leaving() {
        main = WebAppButton()
        secondary = WebAppButton()
        back = false
        confirmClosing = false
    }

    fun reload() {
        leaving()
        view?.reload()
    }

    /** The keyboard shrinks the page and may cover the field it was opened for. */
    fun showFocusedField() {
        view?.evaluateJavascript(
            "(e=>{if(e&&e!==document.body)e.scrollIntoView({block:'nearest'})})(document.activeElement)", null
        )
    }

    fun requestClose() {
        if (confirmClosing) closing = true else apps.close()
    }

    fun navigateBack() {
        if (back && !failed) send("back_button_pressed") else requestClose()
    }

    fun receive(type: String, raw: String?) {
        val page = view ?: return
        if (app.sameOriginOnly && webOrigin(page.url) != origin) return
        when (val event = parseWebAppEvent(type, raw)) {
            null -> Unit
            WebAppEvent.Ready -> loading = false
            WebAppEvent.Close -> apps.close()
            WebAppEvent.Theme -> sendTheme()
            WebAppEvent.Viewport -> sendViewport()
            WebAppEvent.HideKeyboard -> keyboard?.hide()
            is WebAppEvent.MainButton -> main = event.button
            is WebAppEvent.SecondaryButton -> secondary = event.button
            is WebAppEvent.BackButton -> back = event.visible
            is WebAppEvent.ConfirmClosing -> confirmClosing = event.needed
            is WebAppEvent.HeaderColor -> header = event.color ?: when (event.key) {
                "bg_color" -> theme.backgroundColor or OPAQUE
                "secondary_bg_color" -> theme.secondaryBackgroundColor or OPAQUE
                else -> null
            }
            is WebAppEvent.BackgroundColor -> background = event.color
            is WebAppEvent.OpenLink -> if (afterTouch()) links?.openUri(event.url)
            is WebAppEvent.OpenInternalLink -> if (afterTouch()) links?.openUri(event.url)
            is WebAppEvent.Popup -> if (popup == null) popup = event.popup
            is WebAppEvent.Haptic -> haptics?.performHapticFeedback(
                if (event.strong) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove
            )
            is WebAppEvent.Reply -> send(event.type, event.data)
            is WebAppEvent.Invoice -> {
                notify(R.string.web_app_no_payments)
                send("invoice_closed", JSONObject().put("slug", event.slug).put("status", "cancelled"))
            }
            is WebAppEvent.SendData -> scope.launch {
                if (apps.sendData(app, event.data)) apps.close() else notify(R.string.web_app_no_data)
            }
            is WebAppEvent.CustomMethod -> scope.launch {
                val reply = JSONObject().put("req_id", event.requestId)
                apps.customMethod(app, event.method, event.params).fold(
                    { result ->
                        val value = try {
                            JSONTokener(result).nextValue()
                        } catch (_: JSONException) {
                            result
                        }
                        reply.put("result", value)
                    },
                    { reply.put("error", it.message.orEmpty()) }
                )
                send("custom_method_invoked", reply)
            }
            WebAppEvent.WriteAccess -> if (question == null) scope.launch {
                if (apps.canWrite(app)) send("write_access_requested", JSONObject().put("status", "allowed"))
                else question = Question.Write
            }
            WebAppEvent.Phone -> if (question == null) question = Question.Phone
        }
    }

    fun answer(asked: Question, allowed: Boolean) {
        question = null
        scope.launch {
            when (asked) {
                Question.Write -> send("write_access_requested", JSONObject().put(
                    "status", if (allowed && apps.allowWriting(app)) "allowed" else "cancelled"
                ))
                Question.Phone -> send("phone_requested", JSONObject().put(
                    "status", if (allowed && apps.sharePhone(app)) "sent" else "cancelled"
                ))
            }
        }
    }

    fun answerPopup(button: String?) {
        popup = null
        send("popup_closed", JSONObject().apply { if (button != null) put("button_id", button) })
    }

    private companion object {
        const val OPAQUE = 0xFF00_0000.toInt()
    }
}

/** `window.TelegramWebviewProxy` of the page. It is called on a thread of the WebView. */
private class WebAppProxy(private val page: WebAppPage, private val view: WebView) {
    @JavascriptInterface
    fun postEvent(type: String?, data: String?) {
        view.post { if (type != null) page.receive(type, data) }
    }
}

private class WebAppClient(private val page: WebAppPage, private val apps: WebApps) : WebViewClient() {
    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = page.started()

    override fun onPageFinished(view: WebView, url: String?) {
        page.loading = false
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url.toString()
        if (!isInternalLink(url) && staysInWebApp(url)) {
            if (request.isForMainFrame) page.leaving()
            return false
        }
        if (request.isForMainFrame && page.afterTouch()) page.links?.openUri(url)
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (!apps.demo) return null
        // Demo mode never touches the network, not even for a page's resources.
        val page = try {
            if (request.url.toString().startsWith(DEMO_WEB_APP) && request.isForMainFrame) {
                view.context.assets.open("demo/mini_app.html")
            } else null
        } catch (_: IOException) {
            null
        }
        return WebResourceResponse("text/html", "utf-8", page ?: ByteArray(0).inputStream())
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) {
            Log.w("WebApps", "Mini app page failed to load: ${error.errorCode}")
            page.failed = true
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        apps.close()
        return true
    }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
private fun RunningApp(apps: WebApps, app: RunningWebApp, theme: TdApi.ThemeParameters) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val page = remember(app) {
        WebAppPage(app, apps, scope, density) { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
    val links by rememberUpdatedState(LocalUriHandler.current)
    val colors = MaterialTheme.colorScheme
    WebAppWindow(page::navigateBack) {
        val haptics = LocalHapticFeedback.current
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(theme, links, haptics, keyboard) {
            page.links = links
            page.haptics = haptics
            page.keyboard = keyboard
            if (page.theme != theme) {
                page.theme = theme
                page.sendTheme()
            }
        }
        WebAppBar(
            app.botName, page.header?.let(::Color) ?: colors.surfaceContainer, page.back,
            onNavigate = page::navigateBack, onReload = page::reload
        )
        Box(Modifier.weight(1f).fillMaxWidth().background(page.background?.let(::Color) ?: colors.surface)) {
            AndroidView(
                factory = { viewContext ->
                    WebView(viewContext).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            setGeolocationEnabled(false)
                            setSupportMultipleWindows(false)
                        }
                        webViewClient = WebAppClient(page, apps)
                        addJavascriptInterface(WebAppProxy(page, this), "TelegramWebviewProxy")
                        setOnTouchListener { _, event ->
                            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_DOWN) page.touched()
                            false
                        }
                        addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) page.sendViewport()
                            if (bottom - top < oldBottom - oldTop) page.showFocusedField()
                        }
                        page.theme = theme
                        page.view = this
                        loadUrl(app.url)
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { view ->
                    page.view = null
                    view.destroy()
                }
            )
            if (page.failed) Column(
                Modifier.fillMaxSize().background(colors.surface), Arrangement.Center, Alignment.CenterHorizontally
            ) {
                Text(stringResource(R.string.web_app_page_error))
                TextButton(onClick = page::reload) { Text(stringResource(R.string.web_app_reload)) }
            } else if (page.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (!page.failed && (page.main.visible || page.secondary.visible)) Row(
            Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            WebAppAction(page.secondary, colors.secondaryContainer, colors.onSecondaryContainer, Modifier.weight(1f)) {
                page.touched()
                page.send("secondary_button_pressed")
            }
            WebAppAction(page.main, colors.primary, colors.onPrimary, Modifier.weight(1f)) {
                page.touched()
                page.send("main_button_pressed")
            }
        }
    }
    page.popup?.let { popup ->
        AlertDialog(
            onDismissRequest = { page.answerPopup(null) },
            title = popup.title.takeIf(String::isNotBlank)?.let { { Text(it) } },
            text = { Text(popup.message) },
            confirmButton = {
                popup.buttons.forEach { button ->
                    TextButton(onClick = {
                        page.touched()
                        page.answerPopup(button.id)
                    }) {
                        Text(
                            when (button.type) {
                                "ok" -> stringResource(R.string.web_app_ok)
                                "close" -> stringResource(R.string.web_app_close_confirm)
                                "cancel" -> stringResource(R.string.web_app_cancel)
                                else -> button.text
                            },
                            color = if (button.type == "destructive") colors.error else Color.Unspecified
                        )
                    }
                }
            }
        )
    }
    page.question?.let { asked ->
        val text = if (asked == WebAppPage.Question.Phone) R.string.web_app_phone_question else R.string.web_app_write_question
        AlertDialog(
            onDismissRequest = { page.answer(asked, false) },
            text = { Text(stringResource(text, app.botName)) },
            confirmButton = { TextButton(onClick = { page.answer(asked, true) }) { Text(stringResource(R.string.web_app_allow)) } },
            dismissButton = { TextButton(onClick = { page.answer(asked, false) }) { Text(stringResource(R.string.web_app_cancel)) } }
        )
    }
    if (page.closing) AlertDialog(
        onDismissRequest = { page.closing = false },
        text = { Text(stringResource(R.string.web_app_close_question)) },
        confirmButton = { TextButton(onClick = apps::close) { Text(stringResource(R.string.web_app_close_confirm)) } },
        dismissButton = { TextButton(onClick = { page.closing = false }) { Text(stringResource(R.string.web_app_cancel)) } }
    )
}

@Composable
private fun WebAppAction(button: WebAppButton, color: Color, ink: Color, modifier: Modifier, onClick: () -> Unit) {
    if (!button.visible) return
    val container = button.color?.let(::Color) ?: color
    val content = button.textColor?.let(::Color) ?: ink
    Button(
        onClick, modifier.heightIn(min = 48.dp).semantics { contentDescription = button.text }, enabled = button.enabled && !button.progress,
        colors = ButtonDefaults.buttonColors(container, content, container.copy(alpha = 0.5f), content.copy(alpha = 0.7f))
    ) {
        if (button.progress) CircularProgressIndicator(Modifier.size(20.dp), content, strokeWidth = 2.dp)
        else Text(button.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun StartQuestion(stage: WebAppStage.Confirm, onDismiss: () -> Unit, onOpen: (Boolean) -> Unit) {
    var allowWrite by remember(stage) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.web_app_open_question, stage.botName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.web_app_open_notice))
                if (stage.asksToWrite) Row(
                    Modifier.toggleable(allowWrite, role = Role.Checkbox) { allowWrite = it }.heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(allowWrite, onCheckedChange = null)
                    Text(stringResource(R.string.web_app_allow_write, stage.botName))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onOpen(allowWrite) }) { Text(stringResource(R.string.web_app_open)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.web_app_cancel)) } }
    )
}

@Composable
private fun InviteDialog(offer: InviteOffer, apps: WebApps) {
    val links = LocalGuardedLinks.current
    AlertDialog(
        onDismissRequest = apps::dismissInvite,
        title = { Text(offer.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (offer.members > 0) Text(
                    pluralStringResource(
                        if (offer.channel) R.plurals.invite_subscribers else R.plurals.invite_members, offer.members, offer.members.grouped()
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (offer.description.isNotBlank()) Text(offer.description, maxLines = 8, overflow = TextOverflow.Ellipsis)
                if (offer.paid) Text(stringResource(R.string.invite_paid))
                else if (offer.request) Text(stringResource(R.string.invite_request_notice))
            }
        },
        confirmButton = {
            if (offer.paid) TextButton(onClick = {
                apps.dismissInvite()
                links?.openUri(offer.link)
            }) { Text(stringResource(R.string.invite_other_app)) }
            else TextButton(onClick = { apps.join(offer) }) {
                Text(stringResource(if (offer.request) R.string.invite_request else R.string.invite_join))
            }
        },
        dismissButton = { TextButton(onClick = apps::dismissInvite) { Text(stringResource(R.string.web_app_cancel)) } }
    )
}

/** Opens a link outside this app after the usual question, even one that this app could follow itself. */
internal val LocalGuardedLinks = staticCompositionLocalOf<UriHandler?> { null }
