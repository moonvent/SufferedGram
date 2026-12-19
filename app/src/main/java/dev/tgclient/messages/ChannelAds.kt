package dev.tgclient.messages

import androidx.compose.runtime.Immutable
import dev.tgclient.R
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

// An official sponsored message, shown once after the newest post of a channel (Telegram API terms, 3.3).
@Immutable
internal data class ChannelAd(
    val messageId: Long,
    val recommended: Boolean,
    val canReport: Boolean,
    val title: String,
    val body: MessageBody,
    val button: String,
    val url: String,
    val sponsorInfo: String,
    val additionalInfo: String
)

@Immutable
internal class AdReportOption(val id: ByteArray, val text: String)

@Immutable
internal data class AdReportChoice(val title: String, val options: ImmutableList<AdReportOption>)

internal class ChannelAds(
    private val chatId: Long,
    private val client: TdClient,
    private val download: suspend (fileId: Int) -> String?,
    private val scope: CoroutineScope,
    private val body: (TdApi.MessageContent) -> MessageBody,
    private val notify: (Int) -> Unit
) {
    private val mutableAd = MutableStateFlow<ChannelAd?>(null)
    val ad = mutableAd.asStateFlow()
    private val mutableReport = MutableStateFlow<AdReportChoice?>(null)
    val report = mutableReport.asStateFlow()

    private var loading: Job? = null
    @Volatile private var viewed = false

    // Called once the history is on screen, so the request never delays opening the channel.
    fun load() {
        if (loading != null) return
        loading = scope.launch {
            val message = try {
                client.send(TdApi.GetChatSponsoredMessages(chatId)).messages.firstOrNull()
            } catch (_: TdException) {
                null
            } ?: return@launch
            val content = body(message.content)
            if (!downloadContent(message.content, content)) return@launch
            mutableAd.value = ChannelAd(
                messageId = message.messageId,
                recommended = message.isRecommended,
                canReport = message.canBeReported,
                title = message.title,
                body = content,
                button = message.buttonText,
                url = message.sponsor.url,
                sponsorInfo = message.sponsor.info,
                additionalInfo = message.additionalInfo
            )
        }
    }

    // TDLib: the content must be fully downloaded before the message is shown.
    private suspend fun downloadContent(content: TdApi.MessageContent, shown: MessageBody): Boolean {
        val fileId = when (content) {
            is TdApi.MessageText -> return true
            is TdApi.MessagePhoto -> shown.image?.fileId
            is TdApi.MessageVideo -> content.video.video.id
            is TdApi.MessageAnimation -> content.animation.animation.id
            else -> null
        } ?: return false
        return try {
            download(fileId) != null
        } catch (_: TdException) {
            false
        }
    }

    // TDLib: a sponsored message counts as viewed only once its whole text is on screen.
    fun viewed() {
        val ad = mutableAd.value ?: return
        if (viewed) return
        viewed = true
        scope.launch {
            try {
                client.send(TdApi.ViewMessages(chatId, longArrayOf(ad.messageId), TdApi.MessageSourceChatHistory(), false))
            } catch (_: TdException) {
                viewed = false
            }
        }
    }

    fun clicked(media: Boolean) {
        val ad = mutableAd.value ?: return
        scope.launch {
            try {
                client.send(TdApi.ClickChatSponsoredMessage(chatId, ad.messageId, media, false))
            } catch (_: TdException) {
                // The link still opens; the click is only a statistic.
            }
        }
    }

    fun report(option: AdReportOption? = null) {
        val ad = mutableAd.value ?: return
        mutableReport.value = null
        scope.launch {
            val result = try {
                client.send(TdApi.ReportChatSponsoredMessage(chatId, ad.messageId, option?.id ?: ByteArray(0)))
            } catch (_: TdException) {
                TdApi.ReportSponsoredResultFailed()
            }
            when (result) {
                is TdApi.ReportSponsoredResultOptionRequired -> mutableReport.value = AdReportChoice(
                    result.title, result.options.map { AdReportOption(it.id, it.text) }.toImmutableList()
                )
                is TdApi.ReportSponsoredResultOk -> {
                    mutableAd.value = null
                    notify(R.string.ad_reported)
                }
                is TdApi.ReportSponsoredResultAdsHidden -> {
                    mutableAd.value = null
                    notify(R.string.ad_hidden)
                }
                is TdApi.ReportSponsoredResultPremiumRequired -> notify(R.string.ad_premium_required)
                else -> notify(R.string.ad_report_failed)
            }
        }
    }

    fun dismissReport() {
        mutableReport.value = null
    }
}
