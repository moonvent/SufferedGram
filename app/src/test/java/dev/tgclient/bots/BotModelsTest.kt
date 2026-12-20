package dev.tgclient.bots

import kotlinx.collections.immutable.persistentListOf
import org.drinkless.tdlib.TdApi
import org.junit.Assert.*
import org.junit.Test

class BotModelsTest {
    @Test
    fun inlineRowsKeepOrderAndUseViaBot() {
        val url = TdApi.InlineKeyboardButtonTypeUrl("https://example.com/")
        val callback = TdApi.InlineKeyboardButtonTypeCallback(byteArrayOf(1))
        val message = TdApi.Message().apply {
            id = 4L
            senderId = TdApi.MessageSenderUser(8L)
            viaBotUserId = 12L
            replyMarkup = TdApi.ReplyMarkupInlineKeyboard(arrayOf(
                arrayOf(TdApi.InlineKeyboardButton("Open", 0, null, url),
                    TdApi.InlineKeyboardButton("Run", 0, null, callback)),
                emptyArray(),
                arrayOf(TdApi.InlineKeyboardButton("Again", 0, null, callback))
            ), false)
        }
        val model = requireNotNull(message.inlineKeyboard())
        assertEquals(4L, model.messageId)
        assertEquals(12L, model.botId)
        assertEquals(listOf(listOf("Open", "Run"), listOf("Again")), model.rows.map { row -> row.map { it.label } })
        assertSame(url, model.rows.first().first().type)
        assertNull(message.inlineKeyboard(null))
    }

    @Test
    fun replyKeyboardMustMatchTheChatPointerAndHaveButtons() {
        val message = keyboardMessage()
        assertNull(replyKeyboard(0L, message))
        assertNull(replyKeyboard(message.id + 1, message))
        assertNull(replyKeyboard(message.id, message, TdApi.ReplyMarkupRemoveKeyboard(false)))
        assertNull(replyKeyboard(message.id, message, TdApi.ReplyMarkupShowKeyboard()))
        val model = requireNotNull(replyKeyboard(message.id, message))
        assertEquals(listOf("Alpha", "Beta"), model.rows.single().map { it.label })
        assertEquals("Choose", model.placeholder)
        assertTrue(model.personal)
    }

    @Test
    fun oneTimeKeyboardHidesButItsToggleStaysAvailable() {
        val keyboard = requireNotNull(replyKeyboard(4L, keyboardMessage()))
        val shown = ReplyKeyboardState(keyboard, open = true)
        val hidden = shown.pressed()
        assertFalse(hidden.open)
        assertTrue(hidden.toggleVisible)
        assertTrue(shown.copy(keyboard = keyboard.copy(persistent = false)).pressed().toggleVisible)
        assertTrue(shown.copy(keyboard = keyboard.copy(oneTime = false)).pressed().open)
        assertTrue(shown.copy(open = false).toggleVisible)
    }

    @Test
    fun commandFilteringRetainsMatchingBotsAndMatchesPrefixesIgnoringCase() {
        val alpha = BotCommandGroup(1L, "Alpha", "alpha_bot", persistentListOf(
            BotCommandEntry("help", "Help"), BotCommandEntry("hello", "Greeting"), BotCommandEntry("start", "Start")
        ))
        val beta = BotCommandGroup(2L, "Beta", "beta_bot", persistentListOf(BotCommandEntry("menu", "Menu")))
        val groups = listOf(alpha, beta)
        assertEquals(groups, filterBotCommands(groups, "/"))
        val result = filterBotCommands(groups, "/HE")
        assertEquals(listOf(1L), result.map { it.userId })
        assertEquals(listOf("help", "hello"), result.single().commands.map { it.name })
        assertTrue(filterBotCommands(groups, "/lo").isEmpty())
    }

    @Test
    fun commandAddsUsernameOnlyForUnqualifiedGroupCommands() {
        assertEquals("/help@demo_bot", botCommandText("help", true, "demo_bot"))
        assertEquals("/help@other_bot", botCommandText("/help@other_bot", true, "demo_bot"))
        assertEquals("/help", botCommandText("/help", false, "demo_bot"))
        assertEquals("/help", botCommandText("help", true, null))
    }

    @Test
    fun switchInlineHonorsDestinationTypes() {
        val chosen = TdApi.TargetChatChosen(TdApi.TargetChatTypes(false, true, true, false))
        assertTrue(chosen.allowsSwitchInline(BotChatType.Bot))
        assertTrue(chosen.allowsSwitchInline(BotChatType.Group))
        assertFalse(chosen.allowsSwitchInline(BotChatType.User))
        assertFalse(chosen.allowsSwitchInline(BotChatType.Channel))
        assertTrue(TdApi.TargetChatCurrent().allowsSwitchInline(BotChatType.User))
        assertFalse(TdApi.TargetChatInternalLink().allowsSwitchInline(BotChatType.Group))
    }

    private fun keyboardMessage() = TdApi.Message().apply {
        id = 4L
        replyMarkup = TdApi.ReplyMarkupShowKeyboard(arrayOf(arrayOf(
            TdApi.KeyboardButton("Alpha", 0, null, TdApi.KeyboardButtonTypeText()),
            TdApi.KeyboardButton("Beta", 0, null, TdApi.KeyboardButtonTypeText())
        )), true, true, true, true, false, "Choose")
    }
}
