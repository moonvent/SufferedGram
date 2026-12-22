package dev.tgclient.stars

import androidx.compose.runtime.Immutable
import dev.tgclient.R
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdException
import org.drinkless.tdlib.TdApi

/** What sending costs and needs a yes for: [total] Stars for [count] messages. */
@Immutable
internal data class StarsOffer(
    val total: Long, val count: Int, val balance: Long?,
    /** A recording is lost if it is not sent, so only a button may close the question. */
    val recording: Boolean = false,
    /** The messages failed because their price was unknown or had changed. */
    val resend: Boolean = false,
    /** Whether a yes can cover the next messages to this chat too. */
    val canRemember: Boolean = false
) {
    val affordable get() = balance == null || balance >= total
}

/** A purchase as the server offers it. It charges the amount of this form, so [price] is what the user agrees to. */
@Immutable
internal class StarsForm(val invoice: TdApi.InputInvoice, val id: Long, val price: Long, val balance: Long?) {
    val affordable get() = balance == null || balance >= price
}

internal enum class StarsPayment(val message: Int?) {
    Paid(null),
    NotEnough(R.string.stars_not_enough),
    Failed(R.string.stars_payment_failed)
}

/** The user's Stars as the server knows them now, or null when it does not say. */
internal suspend fun TdClient.starBalance(): Long? = try {
    val me = TdApi.MessageSenderUser(send(TdApi.GetMe()).id)
    send(TdApi.GetStarTransactions(me, "", null, "", 1)).starAmount?.starCount
} catch (_: TdException) {
    null
}

/** What one message to the chat costs this user; 0 when it is free or unknown. A wrong price is refused, never charged. */
internal suspend fun TdClient.messagePrice(chatId: Long): Long = try {
    when (val type = send(TdApi.GetChat(chatId)).type) {
        is TdApi.ChatTypePrivate -> userMessagePrice(type.userId)
        is TdApi.ChatTypeSupergroup -> if (type.isChannel) 0L else groupMessagePrice(send(TdApi.GetSupergroup(type.supergroupId)))
        else -> 0L
    }
} catch (_: TdException) {
    0L
}

internal suspend fun TdClient.userMessagePrice(userId: Long): Long =
    send(TdApi.CanSendMessageToUser(userId, false)).messagePrice

internal val TdApi.CanSendMessageToUserResult.messagePrice: Long
    get() = (this as? TdApi.CanSendMessageToUserResultUserHasPaidMessages)?.outgoingPaidMessageStarCount ?: 0L

/** Administrators and exempt members of a paid group write for free, which only its full info tells. */
internal suspend fun TdClient.groupMessagePrice(group: TdApi.Supergroup): Long =
    if (group.isChannel || group.paidMessageStarCount == 0L) 0L
    else send(TdApi.GetSupergroupFullInfo(group.id)).outgoingPaidMessageStarCount

/** The Stars form for [invoice]; null when it asks for real money or a subscription instead. */
internal suspend fun TdClient.starsForm(invoice: TdApi.InputInvoice): StarsForm? {
    val form = send(TdApi.GetPaymentForm(invoice, null))
    val price = (form.type as? TdApi.PaymentFormTypeStars)?.starCount ?: return null
    return StarsForm(invoice, form.id, price, starBalance())
}

internal suspend fun TdClient.pay(form: StarsForm): StarsPayment = try {
    if (send(TdApi.SendPaymentForm(form.invoice, form.id, "", "", null, 0L)).success) StarsPayment.Paid else StarsPayment.Failed
} catch (failure: TdException) {
    if (failure.lacksStars) StarsPayment.NotEnough else StarsPayment.Failed
}

internal val TdException.lacksStars: Boolean
    get() = message.contains("BALANCE_TOO_LOW") || message.contains("not enough", ignoreCase = true)
