package dev.tgclient.stars

import dev.tgclient.messages.SendMode
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdBackend
import dev.tgclient.td.TdClient
import dev.tgclient.td.TdEnvironment
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StarsTest {
    private val requests = mutableListOf<TdApi.Function<*>>()
    private var formType: TdApi.PaymentFormType = TdApi.PaymentFormTypeStars(50)
    private var payment: TdApi.Object = TdApi.PaymentResult(true, "")
    private var outgoing = 12L
    private val group = TdApi.Supergroup().apply { id = 5; paidMessageStarCount = 12 }
    private val client = TdClient(AccountSlot(AccountSlot.FirstNewId, TdEnvironment.Demo), object : TdBackend {
        override fun start(update: (TdApi.Update) -> Unit) = Unit
        override suspend fun send(function: TdApi.Function<*>): TdApi.Object {
            requests += function
            return when (function) {
                is TdApi.GetMe -> TdApi.User().apply { id = 1 }
                is TdApi.GetStarTransactions -> TdApi.StarTransactions(TdApi.StarAmount(40, 0), emptyArray(), "")
                is TdApi.GetPaymentForm -> TdApi.PaymentForm(77, formType, 0, null)
                is TdApi.SendPaymentForm -> payment
                is TdApi.GetChat -> TdApi.Chat().apply {
                    type = if (function.chatId > 0) TdApi.ChatTypePrivate(function.chatId) else TdApi.ChatTypeSupergroup(5, false)
                }
                is TdApi.CanSendMessageToUser ->
                    if (function.userId == 2L) TdApi.CanSendMessageToUserResultUserHasPaidMessages(9) else TdApi.CanSendMessageToUserResultOk()
                is TdApi.GetSupergroup -> group
                is TdApi.GetSupergroupFullInfo -> TdApi.SupergroupFullInfo().apply { outgoingPaidMessageStarCount = outgoing }
                else -> TdApi.Error(400, "unexpected ${function.javaClass.simpleName}")
            }
        }
    })

    @Test
    fun pricesComeFromTheReaderNotTheGroup() = runBlocking {
        assertEquals(9L, client.messagePrice(2))
        assertEquals(0L, client.messagePrice(3))
        assertEquals(12L, client.messagePrice(-5))
        outgoing = 0 // An administrator.
        assertEquals(0L, client.messagePrice(-5))
        group.paidMessageStarCount = 0
        outgoing = 12
        assertEquals(0L, client.messagePrice(-5))
    }

    @Test
    fun loadingAFormChargesNothing() = runBlocking {
        val form = checkNotNull(client.starsForm(TdApi.InputInvoiceMessage(-5, 10)))
        assertEquals(50L, form.price)
        assertFalse(form.affordable)
        assertTrue(requests.none { it is TdApi.SendPaymentForm })

        assertEquals(StarsPayment.Paid, client.pay(form))
        val sent = requests.filterIsInstance<TdApi.SendPaymentForm>().single()
        assertEquals(77L, sent.paymentFormId)
        assertNull(sent.credentials)
        assertEquals(0L, sent.tipAmount)
    }

    @Test
    fun formsForRealMoneyAreRefused() = runBlocking {
        formType = TdApi.PaymentFormTypeRegular()
        assertNull(client.starsForm(TdApi.InputInvoiceMessage(-5, 10)))
    }

    @Test
    fun failedPaymentsSayWhy() = runBlocking {
        val form = StarsForm(TdApi.InputInvoiceMessage(-5, 10), 1, 50, null)
        payment = TdApi.Error(400, "BALANCE_TOO_LOW")
        assertEquals(StarsPayment.NotEnough, client.pay(form))
        payment = TdApi.Error(400, "FORM_EXPIRED")
        assertEquals(StarsPayment.Failed, client.pay(form))
        payment = TdApi.PaymentResult(false, "https://example.org")
        assertEquals(StarsPayment.Failed, client.pay(form))
    }

    @Test
    fun onlyPaidMessagesCarryAPrice() {
        assertNull(SendMode().options())
        assertEquals(30L, SendMode().options(stars = 30)?.paidMessageStarCount)
        assertEquals(0L, SendMode(silent = true).options()?.paidMessageStarCount)
    }
}
