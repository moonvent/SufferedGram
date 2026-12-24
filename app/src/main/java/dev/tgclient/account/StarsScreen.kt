package dev.tgclient.account

import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import dev.tgclient.R
import dev.tgclient.profile.ProfileRepository
import dev.tgclient.profile.rememberChatRows
import dev.tgclient.settings.PageHeading
import dev.tgclient.settings.PageNote
import dev.tgclient.settings.SettingsSubpage
import dev.tgclient.settings.pageHeading
import dev.tgclient.settings.pageNote
import dev.tgclient.settings.rememberPageActions
import dev.tgclient.settings.rememberRemote
import dev.tgclient.settings.remote
import dev.tgclient.ui.grouped
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import kotlin.math.abs
import org.drinkless.tdlib.TdApi

@Composable
internal fun StarsScreen(account: AccountControls, profiles: ProfileRepository, onBack: () -> Unit) {
    val page = rememberPageActions()
    val stars = rememberRemote(account) { account.stars("") }
    val transactions = stars.value?.transactions.orEmpty()
    val names = rememberChatRows(remember(transactions) { transactions.mapNotNull { it.type.counterpart }.distinct() }, profiles)
    SettingsSubpage(stringResource(R.string.stars_title), onBack, page) {
        remote(stars) { value ->
            item("balance") { PageHeading(stringResource(R.string.stars_balance_title)) }
            item("amount") { InfoRow("⭐ ${value.balance.text(signed = false)}", null) }
            pageNote(R.string.stars_note)
            pageHeading(R.string.stars_history)
            if (value.transactions.isEmpty()) pageNote(R.string.stars_history_empty)
            // A refund repeats the ID of its payment, so an ID alone is not a key.
            itemsIndexed(value.transactions, key = { index, it -> "$index:${it.id}" }) { _, transaction ->
                val title = stringResource(if (transaction.isRefund) R.string.stars_refund else transaction.type.title)
                val who = transaction.type.counterpart?.let { names[it]?.title }?.ifBlank { null }
                InfoRow(title, listOfNotNull(who, dateTimeText(transaction.date)).joinToString("\n")) {
                    Text(
                        transaction.starAmount.text(signed = true),
                        color = if (transaction.starAmount.negative) Color.Unspecified else MaterialTheme.colorScheme.primary
                    )
                }
            }
            if (value.next.isNotEmpty()) item("more:${value.next}") {
                LaunchedEffect(Unit) {
                    page.run {
                        val more = account.stars(value.next)
                        stars.value = StarsPage(more.balance, value.transactions + more.transactions, more.next)
                    }
                }
                PageNote("…")
            }
        }
    }
}

private val TdApi.StarAmount.negative get() = starCount < 0 || nanostarCount < 0

/** Whole Stars with up to nine decimals; the server gives both parts the same sign. */
internal fun TdApi.StarAmount.text(signed: Boolean): String {
    val fraction = BigDecimal.valueOf(abs(nanostarCount.toLong()), 9).stripTrailingZeros().toPlainString().substringAfter('.', "")
    val digits = abs(starCount).grouped() + if (fraction.isEmpty()) "" else "${DecimalFormatSymbols.getInstance().decimalSeparator}$fraction"
    return when {
        negative -> "−$digits"
        signed -> "+$digits"
        else -> digits
    }
}

/** The person or chat on the other side, when there is one. */
private val TdApi.StarTransactionType.counterpart: Long?
    get() = when (this) {
        is TdApi.StarTransactionTypeUserDeposit -> userId
        is TdApi.StarTransactionTypeGiveawayDeposit -> chatId
        is TdApi.StarTransactionTypeBotPaidMediaPurchase -> userId
        is TdApi.StarTransactionTypeBotPaidMediaSale -> userId
        is TdApi.StarTransactionTypeChannelPaidMediaPurchase -> chatId
        is TdApi.StarTransactionTypeChannelPaidMediaSale -> userId
        is TdApi.StarTransactionTypeBotInvoicePurchase -> userId
        is TdApi.StarTransactionTypeBotInvoiceSale -> userId
        is TdApi.StarTransactionTypeBotSubscriptionPurchase -> userId
        is TdApi.StarTransactionTypeBotSubscriptionSale -> userId
        is TdApi.StarTransactionTypeChannelSubscriptionPurchase -> chatId
        is TdApi.StarTransactionTypeChannelSubscriptionSale -> userId
        is TdApi.StarTransactionTypeGiftPurchase -> senderId(ownerId)
        is TdApi.StarTransactionTypeGiftTransfer -> senderId(ownerId)
        is TdApi.StarTransactionTypeGiftSale -> userId
        is TdApi.StarTransactionTypeGiftUpgrade -> userId
        is TdApi.StarTransactionTypeUpgradedGiftPurchase -> userId
        is TdApi.StarTransactionTypeUpgradedGiftSale -> userId
        is TdApi.StarTransactionTypeChannelPaidReactionSend -> chatId
        is TdApi.StarTransactionTypeChannelPaidReactionReceive -> userId
        is TdApi.StarTransactionTypeAffiliateProgramCommission -> chatId
        is TdApi.StarTransactionTypePaidMessageSend -> chatId
        is TdApi.StarTransactionTypePaidMessageReceive -> senderId(senderId)
        is TdApi.StarTransactionTypePaidGroupCallMessageSend -> chatId
        is TdApi.StarTransactionTypePaidGroupCallMessageReceive -> senderId(senderId)
        is TdApi.StarTransactionTypePaidGroupCallReactionSend -> chatId
        is TdApi.StarTransactionTypePaidGroupCallReactionReceive -> senderId(senderId)
        is TdApi.StarTransactionTypeSuggestedPostPaymentSend -> chatId
        is TdApi.StarTransactionTypeSuggestedPostPaymentReceive -> userId
        is TdApi.StarTransactionTypePremiumPurchase -> userId
        is TdApi.StarTransactionTypeBusinessBotTransferSend -> userId
        is TdApi.StarTransactionTypeBusinessBotTransferReceive -> userId
        else -> null
    }?.takeIf { it != 0L }

@get:StringRes
private val TdApi.StarTransactionType.title: Int
    get() = when (this) {
        is TdApi.StarTransactionTypePremiumBotDeposit, is TdApi.StarTransactionTypeAppStoreDeposit,
        is TdApi.StarTransactionTypeGooglePlayDeposit, is TdApi.StarTransactionTypeFragmentDeposit -> R.string.stars_type_top_up
        is TdApi.StarTransactionTypeUserDeposit -> R.string.stars_type_gifted
        is TdApi.StarTransactionTypeGiveawayDeposit -> R.string.stars_type_giveaway
        is TdApi.StarTransactionTypeFragmentWithdrawal, is TdApi.StarTransactionTypeTelegramAdsWithdrawal -> R.string.stars_type_withdrawal
        is TdApi.StarTransactionTypeBotPaidMediaPurchase, is TdApi.StarTransactionTypeBotPaidMediaSale,
        is TdApi.StarTransactionTypeChannelPaidMediaPurchase, is TdApi.StarTransactionTypeChannelPaidMediaSale -> R.string.stars_type_media
        is TdApi.StarTransactionTypeBotInvoicePurchase, is TdApi.StarTransactionTypeBotInvoiceSale -> R.string.stars_type_purchase
        is TdApi.StarTransactionTypeBotSubscriptionPurchase, is TdApi.StarTransactionTypeBotSubscriptionSale,
        is TdApi.StarTransactionTypeChannelSubscriptionPurchase,
        is TdApi.StarTransactionTypeChannelSubscriptionSale -> R.string.stars_type_subscription
        is TdApi.StarTransactionTypeGiftAuctionBid, is TdApi.StarTransactionTypeGiftPurchase, is TdApi.StarTransactionTypeGiftPurchaseOffer,
        is TdApi.StarTransactionTypeGiftTransfer, is TdApi.StarTransactionTypeGiftOriginalDetailsDrop, is TdApi.StarTransactionTypeGiftSale,
        is TdApi.StarTransactionTypeGiftUpgrade, is TdApi.StarTransactionTypeGiftUpgradePurchase,
        is TdApi.StarTransactionTypeUpgradedGiftPurchase, is TdApi.StarTransactionTypeUpgradedGiftSale -> R.string.stars_type_gift
        is TdApi.StarTransactionTypeChannelPaidReactionSend, is TdApi.StarTransactionTypeChannelPaidReactionReceive,
        is TdApi.StarTransactionTypePaidGroupCallReactionSend,
        is TdApi.StarTransactionTypePaidGroupCallReactionReceive -> R.string.stars_type_reaction
        is TdApi.StarTransactionTypePaidMessageSend, is TdApi.StarTransactionTypePaidMessageReceive,
        is TdApi.StarTransactionTypePaidGroupCallMessageSend, is TdApi.StarTransactionTypePaidGroupCallMessageReceive -> R.string.stars_type_message
        is TdApi.StarTransactionTypeAffiliateProgramCommission -> R.string.stars_type_commission
        is TdApi.StarTransactionTypePremiumPurchase -> R.string.stars_type_premium
        else -> R.string.stars_type_other
    }
