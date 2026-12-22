package dev.tgclient.webapps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAppBridgeTest {
    @Test
    fun coloursGoBothWays() {
        assertEquals(0xFF12_ABEF.toInt(), webAppColor("#12abEF"))
        assertEquals("#12abef", webAppHex(0xFF12_ABEF.toInt()))
        for (bad in listOf(null, "", "#12345", "#12345g", "red", "#-12345")) assertNull(webAppColor(bad))
    }

    @Test
    fun internalLinksStayOnTelegram() {
        assertEquals("https://t.me/tribute/app?startapp=x", webAppInternalLink("/tribute/app?startapp=x"))
        for (bad in listOf("", "tribute", "//evil.example", "/\\evil.example", "/a b", "@evil.example")) assertNull(webAppInternalLink(bad))
        assertTrue(isInternalLink("https://t.me/tribute"))
        assertTrue(isInternalLink("https://name.t.me/app"))
        assertTrue(isInternalLink("tg://resolve?domain=name"))
        assertFalse(isInternalLink("https://t.me.evil.example/tribute"))
        assertFalse(isInternalLink("https://not-t.me/tribute"))
        assertFalse(isInternalLink("https://t.me@evil.example/"))
    }

    @Test
    fun originIgnoresPathAndDefaultPort() {
        assertEquals(webOrigin("https://app.example/a#tgWebAppData=q%3D{1}"), webOrigin("https://APP.example:443/b?c"))
        assertFalse(webOrigin("https://app.example") == webOrigin("http://app.example"))
        assertNull(webOrigin(null))
        assertNull(webOrigin("about:blank"))
    }

    @Test
    fun onlyWebPagesOpenInside() {
        assertTrue(staysInWebApp("https://pay.example/"))
        assertFalse(staysInWebApp("intent://scan/#Intent;end"))
        assertFalse(staysInWebApp("tel:+000"))
    }

    @Test
    fun mainButtonNeedsText() {
        val shown = parseWebAppEvent("web_app_setup_main_button", """{"is_visible":true,"text":"Pay","color":"#ff0000","is_active":false}""")
        val button = (shown as WebAppEvent.MainButton).button
        assertTrue(button.visible)
        assertFalse(button.enabled)
        assertEquals(0xFFFF_0000.toInt(), button.color)
        val empty = parseWebAppEvent("web_app_setup_main_button", """{"is_visible":true,"text":" "}""") as WebAppEvent.MainButton
        assertFalse(empty.button.visible)
    }

    @Test
    fun popupsAlwaysHaveAButton() {
        val popup = (parseWebAppEvent("web_app_open_popup", """{"message":"Sure?"}""") as WebAppEvent.Popup).popup
        assertEquals("close", popup.buttons.single().type)
        assertNull(parseWebAppEvent("web_app_open_popup", """{"message":""}"""))
    }

    @Test
    fun unsupportedRequestsAreAnswered() {
        val reply = parseWebAppEvent("web_app_secure_storage_get_key", """{"req_id":"7","key":"a"}""") as WebAppEvent.Reply
        assertEquals("secure_storage_failed", reply.type)
        assertEquals("7", reply.data.getString("req_id"))
        val clipboard = parseWebAppEvent("web_app_read_text_from_clipboard", """{"req_id":"8"}""") as WebAppEvent.Reply
        assertTrue(clipboard.data.isNull("data"))
    }

    @Test
    fun nonsenseIsIgnored() {
        assertNull(parseWebAppEvent("web_app_open_link", """{"url":"javascript:alert(1)"}"""))
        assertNull(parseWebAppEvent("web_app_open_link", "[1,2"))
        assertNull(parseWebAppEvent("something_new", null))
        assertEquals(WebAppEvent.Close, parseWebAppEvent("web_app_close", "null"))
    }
}
