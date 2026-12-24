package dev.tgclient.messages

import dev.tgclient.stars.StarsForm
import dev.tgclient.stars.StarsOffer
import dev.tgclient.stars.StarsPayment
import dev.tgclient.stars.lacksStars
import dev.tgclient.stars.messagePrice
import dev.tgclient.stars.pay
import dev.tgclient.stars.starBalance
import dev.tgclient.stars.starsForm
import dev.tgclient.R
import dev.tgclient.td.TdException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.TdApi

/** Messages that cost Stars: the price of one, the question before paying, and paid media. */
internal class PaidMessages(chat: OpenChat) : OpenChatPart(chat) {

    private val mutableOffer = MutableStateFlow<StarsOffer?>(null)
    val offer = mutableOffer.asStateFlow()
    private var answer: CompletableDeferred<Boolean>? = null
    private val question = Mutex()
    private var agreedPrice = 0L
    private val unpaidMessages = sortedSetOf<Long>()
    private var unpaidJob: Job? = null

    /**
     * The price of one message once the user has agreed to pay for [count] of them, 0 when writing is free, or null when
     * they declined. The server refuses a price that is out of date, so nobody pays more than the question said.
     */
    suspend fun approve(count: Int, mode: SendMode? = null, recording: Boolean = false, resend: Boolean = false): Long? {
        if (mutableComposer.value.messagePrice == 0L) return 0L
        if (mode?.schedule != null) {
            report(R.string.stars_no_schedule)
            return null
        }
        return question.withLock {
            val price = mutableComposer.value.messagePrice
            if (price == agreedPrice && !resend) return@withLock price
            price.takeIf { ask(price * count, count, recording, resend, canRemember = true) }
        }
    }

    private suspend fun ask(
        total: Long, count: Int, recording: Boolean = false, resend: Boolean = false, canRemember: Boolean = false
    ): Boolean {
        val balance = client.starBalance()
        if (!active) return false
        val reply = CompletableDeferred<Boolean>()
        answer = reply
        mutableOffer.value = StarsOffer(total, count, balance, recording, resend, canRemember)
        return try {
            reply.await()
        } finally {
            answer = null
            mutableOffer.value = null
        }
    }

    /** Asks once about messages for several chats, whose prices differ. */
    suspend fun approveTotal(total: Long, count: Int): Boolean = question.withLock { ask(total, count) }

    /** The chat is being left: whoever waits for the answer gets a no. */
    fun cancel() {
        answer?.complete(false)
    }

    fun answer(offer: StarsOffer, accept: Boolean, remember: Boolean) = scope.launch {
        if (mutableOffer.value !== offer) return@launch
        if (accept && remember && offer.canRemember) agreedPrice = offer.total / offer.count
        answer?.complete(accept)
    }

    fun setPrice(price: Long) {
        if (mutableComposer.value.messagePrice != price) mutableComposer.value = mutableComposer.value.copy(messagePrice = price)
    }

    /** A message can fail because its price was not known yet or has changed: offer to send it again for the right one. */
    fun onUnpaid(message: TdApi.Message) {
        val failed = message.sendingState as? TdApi.MessageSendingStateFailed ?: return
        if (message.chatId != chatId || !failed.canRetry || failed.requiredPaidMessageStarCount <= 0L) return
        setPrice(failed.requiredPaidMessageStarCount)
        unpaidMessages += message.id
        if (unpaidJob?.isActive == true) return
        unpaidJob = scope.launch {
            // The parts of an album fail one after another.
            delay(300)
            while (unpaidMessages.isNotEmpty()) {
                val ids = unpaidMessages.toLongArray()
                unpaidMessages.clear()
                val price = approve(ids.size, resend = true) ?: continue
                try {
                    client.send(TdApi.ResendMessages(chatId, ids, null, price * ids.size))
                } catch (failure: TdException) {
                    report(if (failure.lacksStars) R.string.stars_not_enough else R.string.stars_payment_failed)
                }
            }
        }
    }

    suspend fun mediaPurchase(messageId: Long): StarsForm? =
        onSession { client.starsForm(TdApi.InputInvoiceMessage(chatId, messageId)) }

    // Leaving the chat must not lose the answer to a payment that is already on its way.
    suspend fun pay(form: StarsForm): StarsPayment = appScope.async { client.pay(form) }.await()
}
