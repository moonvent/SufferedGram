package dev.tgclient.messages

import dev.tgclient.R
import dev.tgclient.td.TdBackend
import dev.tgclient.td.TdClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChannelAdsTest {
    private val chatId = -100_123L

    private class FakeBackend(val reply: (TdApi.Function<*>) -> TdApi.Object) : TdBackend {
        val sent = mutableListOf<TdApi.Function<*>>()
        override fun start(update: (TdApi.Update) -> Unit) = Unit
        override suspend fun send(function: TdApi.Function<*>): TdApi.Object {
            sent += function
            return reply(function)
        }
    }

    private fun sponsored(content: TdApi.MessageContent) = TdApi.SponsoredMessages(
        arrayOf(
            TdApi.SponsoredMessage(
                77L, false, true, content, TdApi.AdvertisementSponsor("https://example.org", null, "Sponsor"),
                "Title", "Open", 0, 0L, ""
            )
        ),
        0
    )

    private val text = TdApi.MessageText(TdApi.FormattedText("Hello", emptyArray()), null, null)

    // Unconfined runs each launched job to completion inside the call, since the fake never suspends.
    private fun ads(
        backend: FakeBackend,
        download: suspend (Int) -> String? = { "/files/$it" },
        body: (TdApi.MessageContent) -> MessageBody = { MessageBody(MessageKind.Text) },
        notify: (Int) -> Unit = {}
    ) = ChannelAds(chatId, TdClient(backend = backend), download, CoroutineScope(Dispatchers.Unconfined), body, notify)

    @Test
    fun textAdLoadsOnceAndIsMarkedViewedOnce() {
        val backend = FakeBackend { fn ->
            if (fn is TdApi.GetChatSponsoredMessages) sponsored(text) else TdApi.Ok()
        }
        val ads = ads(backend)
        ads.load()
        ads.load()
        val ad = requireNotNull(ads.ad.value)
        assertEquals("Title", ad.title)
        assertEquals("https://example.org", ad.url)
        ads.viewed()
        ads.viewed()
        val views = backend.sent.filterIsInstance<TdApi.ViewMessages>()
        assertEquals(1, views.size)
        assertArrayEquals(longArrayOf(77L), views.single().messageIds)
        assertEquals(1, backend.sent.count { it is TdApi.GetChatSponsoredMessages })
    }

    @Test
    fun mediaAdIsHiddenUntilItsFileIsDownloaded() {
        val photo = TdApi.MessagePhoto(TdApi.Photo(false, null, emptyArray()), null, null, false, false, false)
        val backend = FakeBackend { sponsored(photo) }
        val ads = ads(
            backend, download = { null },
            body = { MessageBody(MessageKind.Photo, image = MediaImage(9, null, 1f, 0)) }
        )
        ads.load()
        assertNull(ads.ad.value)
    }

    @Test
    fun failedRequestShowsNoAd() {
        val ads = ads(FakeBackend { TdApi.Error(400, "CHANNEL_INVALID") })
        ads.load()
        assertNull(ads.ad.value)
    }

    @Test
    fun reportAsksForAnOptionThenRemovesTheAd() {
        val option = TdApi.ReportOption(byteArrayOf(1, 2), "Spam")
        val backend = FakeBackend { fn ->
            when (fn) {
                is TdApi.GetChatSponsoredMessages -> sponsored(text)
                is TdApi.ReportChatSponsoredMessage -> if (fn.optionId.isEmpty()) {
                    TdApi.ReportSponsoredResultOptionRequired("Why?", arrayOf(option))
                } else TdApi.ReportSponsoredResultOk()
                else -> TdApi.Ok()
            }
        }
        val notes = mutableListOf<Int>()
        val ads = ads(backend, notify = { notes += it })
        ads.load()
        ads.report()
        val choice = ads.report.value!!
        assertEquals("Why?", choice.title)
        ads.report(choice.options.single())
        assertNull(ads.report.value)
        assertNull(ads.ad.value)
        assertEquals(listOf(R.string.ad_reported), notes)
        assertArrayEquals(byteArrayOf(1, 2), backend.sent.filterIsInstance<TdApi.ReportChatSponsoredMessage>().last().optionId)
    }

    @Test
    fun clickIsReportedWithItsSource() {
        val backend = FakeBackend { fn -> if (fn is TdApi.GetChatSponsoredMessages) sponsored(text) else TdApi.Ok() }
        val ads = ads(backend)
        ads.load()
        ads.clicked(media = true)
        val click = backend.sent.filterIsInstance<TdApi.ClickChatSponsoredMessage>().single()
        assertEquals(77L, click.messageId)
        assertEquals(true, click.isMediaClick)
    }
}
