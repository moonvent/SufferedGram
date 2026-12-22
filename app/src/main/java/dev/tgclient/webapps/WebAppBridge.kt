package dev.tgclient.webapps

import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class WebAppButton(
    val text: String = "",
    val visible: Boolean = false,
    val enabled: Boolean = true,
    val progress: Boolean = false,
    val color: Int? = null,
    val textColor: Int? = null
)

internal data class WebAppPopup(val title: String, val message: String, val buttons: List<Button>) {
    data class Button(val id: String, val type: String, val text: String)
}

/** What a mini app asked for. Everything the app cannot do is answered at once through [WebAppEvent.Reply]. */
internal sealed interface WebAppEvent {
    data object Ready : WebAppEvent
    data object Close : WebAppEvent
    data object Theme : WebAppEvent
    data object Viewport : WebAppEvent
    data object WriteAccess : WebAppEvent
    data object Phone : WebAppEvent
    data object HideKeyboard : WebAppEvent
    data class MainButton(val button: WebAppButton) : WebAppEvent
    data class SecondaryButton(val button: WebAppButton) : WebAppEvent
    data class BackButton(val visible: Boolean) : WebAppEvent
    data class ConfirmClosing(val needed: Boolean) : WebAppEvent
    data class HeaderColor(val key: String?, val color: Int?) : WebAppEvent
    data class BackgroundColor(val color: Int) : WebAppEvent
    data class OpenLink(val url: String) : WebAppEvent
    data class OpenInternalLink(val url: String) : WebAppEvent
    data class Popup(val popup: WebAppPopup) : WebAppEvent
    data class SendData(val data: String) : WebAppEvent
    data class Haptic(val strong: Boolean) : WebAppEvent
    data class CustomMethod(val requestId: String, val method: String, val params: String) : WebAppEvent
    data class Invoice(val slug: String) : WebAppEvent
    data class Reply(val type: String, val data: JSONObject) : WebAppEvent
}

/** `#rrggbb` as an opaque colour. */
internal fun webAppColor(value: String?): Int? {
    val hex = value?.takeIf { it.length == 7 && it[0] == '#' }?.substring(1) ?: return null
    if (hex.any { it.digitToIntOrNull(16) == null }) return null
    return hex.toInt(16) or 0xFF00_0000.toInt()
}

internal fun webAppHex(color: Int): String = "#%06x".format(java.util.Locale.ROOT, color and 0xFF_FFFF)

/** The t.me address for the path a mini app gave, or null if it tries to lead somewhere else. */
internal fun webAppInternalLink(path: String): String? =
    path.takeIf { it.startsWith('/') && !it.startsWith("//") && it.none { char -> char.isWhitespace() || char.isISOControl() || char == '\\' } }
        ?.let { "https://t.me$it" }

/** Scheme, host and port: what "the same origin" compares. */
internal fun webOrigin(url: String?): String? {
    val uri = try {
        java.net.URI((url ?: return null).substringBefore('#').substringBefore('?'))
    } catch (_: java.net.URISyntaxException) {
        return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val port = uri.port.takeIf { it != -1 } ?: if (scheme == "https") 443 else 80
    return "$scheme://$host:$port"
}

/** Links a page may navigate to inside the mini app's own window. */
internal fun staysInWebApp(url: String): Boolean = url.startsWith("https://", true) || url.startsWith("http://", true) ||
    url.startsWith("about:", true) || url.startsWith("blob:", true) || url.startsWith("data:", true)

private fun unsupported(type: String, key: String = "error", value: Any = "UNSUPPORTED") =
    WebAppEvent.Reply(type, JSONObject().put(key, value))

internal fun parseWebAppEvent(type: String, raw: String?): WebAppEvent? {
    val data = try {
        JSONObject(raw?.takeIf { it.isNotBlank() && it != "null" } ?: "{}")
    } catch (_: JSONException) {
        return null
    }
    fun text(name: String) = if (data.isNull(name)) null else data.optString(name)
    fun button() = WebAppButton(
        text("text").orEmpty(), data.optBoolean("is_visible") && !text("text").isNullOrBlank(), data.optBoolean("is_active", true),
        data.optBoolean("is_progress_visible"), webAppColor(text("color")), webAppColor(text("text_color"))
    )
    // Several storages answer with the same shape, so one failure serves them all.
    fun storageFailure(kind: String) = WebAppEvent.Reply(
        "${kind}_failed", JSONObject().put("req_id", text("req_id").orEmpty()).put("error", "UNSUPPORTED")
    )
    return when (type) {
        "web_app_ready" -> WebAppEvent.Ready
        "web_app_close" -> WebAppEvent.Close
        "web_app_request_theme" -> WebAppEvent.Theme
        "web_app_expand", "web_app_request_viewport" -> WebAppEvent.Viewport
        "web_app_setup_main_button" -> WebAppEvent.MainButton(button())
        "web_app_setup_secondary_button" -> WebAppEvent.SecondaryButton(button())
        "web_app_setup_back_button" -> WebAppEvent.BackButton(data.optBoolean("is_visible"))
        "web_app_setup_closing_behavior" -> WebAppEvent.ConfirmClosing(data.optBoolean("need_confirmation"))
        "web_app_set_header_color" -> WebAppEvent.HeaderColor(text("color_key"), webAppColor(text("color")))
        "web_app_set_background_color" -> webAppColor(text("color"))?.let { WebAppEvent.BackgroundColor(it) }
        "web_app_open_link" -> text("url")?.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
            ?.let { WebAppEvent.OpenLink(it) }
        "web_app_open_tg_link" -> text("path_full")?.let(::webAppInternalLink)?.let { WebAppEvent.OpenInternalLink(it) }
        "web_app_open_popup" -> popup(data)?.let { WebAppEvent.Popup(it) }
        "web_app_data_send" -> text("data")?.takeIf(String::isNotEmpty)?.let { WebAppEvent.SendData(it) }
        "web_app_trigger_haptic_feedback" -> WebAppEvent.Haptic(
            text("type") == "notification" || text("impact_style") in setOf("heavy", "rigid", "medium")
        )
        "web_app_request_write_access" -> WebAppEvent.WriteAccess
        "web_app_request_phone" -> WebAppEvent.Phone
        "web_app_hide_keyboard" -> WebAppEvent.HideKeyboard
        "web_app_invoke_custom_method" -> {
            val id = text("req_id") ?: return null
            val method = text("method") ?: return null
            WebAppEvent.CustomMethod(id, method, (data.opt("params") ?: JSONObject()).toString())
        }
        "web_app_open_invoice" -> text("slug")?.let { WebAppEvent.Invoice(it) }

        // The clipboard is private: the app gets the same answer as when it is empty.
        "web_app_read_text_from_clipboard" ->
            WebAppEvent.Reply("clipboard_text_received", JSONObject().put("req_id", text("req_id").orEmpty()).put("data", JSONObject.NULL))
        "web_app_request_safe_area" -> WebAppEvent.Reply("safe_area_changed", noInsets())
        "web_app_request_content_safe_area" -> WebAppEvent.Reply("content_safe_area_changed", noInsets())
        "web_app_biometry_get_info" -> unsupported("biometry_info_received", "available", false)
        "web_app_request_fullscreen" -> unsupported("fullscreen_failed")
        "web_app_start_accelerometer" -> unsupported("accelerometer_failed")
        "web_app_start_gyroscope" -> unsupported("gyroscope_failed")
        "web_app_start_device_orientation" -> unsupported("device_orientation_failed")
        "web_app_add_to_home_screen" -> unsupported("home_screen_failed")
        "web_app_check_home_screen" -> unsupported("home_screen_checked", "status", "unsupported")
        "web_app_set_emoji_status" -> unsupported("emoji_status_failed")
        "web_app_request_emoji_status_access" -> unsupported("emoji_status_access_requested", "status", "cancelled")
        "web_app_check_location" -> unsupported("location_checked", "available", false)
        "web_app_request_location" -> unsupported("location_requested", "available", false)
        "web_app_request_file_download" -> unsupported("file_download_requested", "status", "cancelled")
        "web_app_send_prepared_message" -> unsupported("prepared_message_failed")
        "web_app_open_scan_qr_popup" -> WebAppEvent.Reply("scan_qr_popup_closed", JSONObject())
        else -> when {
            type.startsWith("web_app_device_storage_") -> storageFailure("device_storage")
            type.startsWith("web_app_secure_storage_") -> storageFailure("secure_storage")
            else -> null
        }
    }
}

private fun noInsets() = JSONObject().put("top", 0).put("bottom", 0).put("left", 0).put("right", 0)

private fun popup(data: JSONObject): WebAppPopup? {
    val message = data.optString("message").take(256).ifBlank { return null }
    val source = data.optJSONArray("buttons") ?: JSONArray()
    val buttons = (0 until minOf(source.length(), 3)).mapNotNull { index ->
        source.optJSONObject(index)?.let {
            WebAppPopup.Button(it.optString("id"), it.optString("type", "default"), it.optString("text").take(64))
        }
    }
    return WebAppPopup(data.optString("title").take(64), message, buttons.ifEmpty { listOf(WebAppPopup.Button("", "close", "")) })
}

internal fun TdApi.ThemeParameters.toJson(): JSONObject = JSONObject().apply {
    put("bg_color", webAppHex(backgroundColor))
    put("secondary_bg_color", webAppHex(secondaryBackgroundColor))
    put("header_bg_color", webAppHex(headerBackgroundColor))
    put("bottom_bar_bg_color", webAppHex(bottomBarBackgroundColor))
    put("section_bg_color", webAppHex(sectionBackgroundColor))
    put("section_separator_color", webAppHex(sectionSeparatorColor))
    put("text_color", webAppHex(textColor))
    put("accent_text_color", webAppHex(accentTextColor))
    put("section_header_text_color", webAppHex(sectionHeaderTextColor))
    put("subtitle_text_color", webAppHex(subtitleTextColor))
    put("destructive_text_color", webAppHex(destructiveTextColor))
    put("hint_color", webAppHex(hintColor))
    put("link_color", webAppHex(linkColor))
    put("button_color", webAppHex(buttonColor))
    put("button_text_color", webAppHex(buttonTextColor))
}
