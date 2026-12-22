package dev.tgclient.notifications

import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MissedMentionsTest {
    private val scopes = NotificationScopeKind.entries.associateWith { TdApi.ScopeNotificationSettings() }
    private val author = chat(7, TdApi.ChatTypePrivate(7))
    private val group = chat(-100, TdApi.ChatTypeSupergroup(100, false))
    private val channel = chat(-200, TdApi.ChatTypeSupergroup(200, true))

    @Test
    fun aMutedGroupAloneDoesNotSilenceItsMentions() {
        group.mute()
        assertFalse(misses(mention()))
    }

    @Test
    fun mutedPrivateChatsSilenceMentions() {
        author.mute()
        assertTrue(misses(mention()))
        author.notificationSettings.useDefaultMuteFor = true
        assertFalse(misses(mention()))
        scopes.getValue(NotificationScopeKind.Private).muteFor = 3600
        assertTrue(misses(mention()))
        // An unmuted author is heard although private chats are muted by default.
        author.notificationSettings.useDefaultMuteFor = false
        author.notificationSettings.muteFor = 0
        assertFalse(misses(mention()))
    }

    @Test
    fun anonymousAdminsFollowTheGroup() {
        val message = mention().apply { senderId = TdApi.MessageSenderChat(group.id) }
        assertFalse(misses(message))
        group.mute()
        assertTrue(misses(message))
    }

    @Test
    fun onlyAMutedChannelNeedsANotificationForItsPost() {
        val post = post("news for @me_here")
        assertFalse(misses(post, channel))
        channel.mute()
        assertTrue(misses(post, channel))
        assertFalse(misses(post("news for @other"), channel))
        assertFalse(misses(post("no names"), channel))
    }

    @Test
    fun turnedOffReadAndOutgoingMentionsStaySilent() {
        author.mute()
        group.notificationSettings.useDefaultDisableMentionNotifications = false
        group.notificationSettings.disableMentionNotifications = true
        assertFalse(misses(mention()))
        group.notificationSettings.disableMentionNotifications = false
        assertTrue(misses(mention()))
        assertFalse(misses(mention().apply { isOutgoing = true }))
        group.lastReadInboxMessageId = 10
        assertFalse(misses(mention()))
        group.lastReadInboxMessageId = 0
        scopes.getValue(NotificationScopeKind.Group).disableMentionNotifications = true
        assertFalse(misses(mention()))
    }

    private fun misses(message: TdApi.Message, chat: TdApi.Chat = group) = runBlocking {
        missesMention(message, chat, { id -> author.takeIf { it.id == id } }, scopes::getValue) { "@me_here" in it.text }
    }

    private fun mention() = TdApi.Message().apply {
        id = 10
        chatId = group.id
        senderId = TdApi.MessageSenderUser(7)
        containsUnreadMention = true
        content = TdApi.MessageText(TdApi.FormattedText("@me_here hi", emptyArray()), null, null)
    }

    private fun post(text: String) = TdApi.Message().apply {
        id = 10
        chatId = channel.id
        senderId = TdApi.MessageSenderChat(channel.id)
        isChannelPost = true
        val at = text.indexOf('@')
        val entities = if (at < 0) emptyArray() else arrayOf(TdApi.TextEntity(at, text.length - at, TdApi.TextEntityTypeMention()))
        content = TdApi.MessageText(TdApi.FormattedText(text, entities), null, null)
    }

    private fun chat(id: Long, type: TdApi.ChatType) = TdApi.Chat().apply {
        this.id = id
        this.type = type
        positions = arrayOf(TdApi.ChatPosition(TdApi.ChatListMain(), 1, false, null))
        notificationSettings = TdApi.ChatNotificationSettings().apply {
            useDefaultMuteFor = true
            useDefaultDisableMentionNotifications = true
        }
    }

    private fun TdApi.Chat.mute() {
        notificationSettings.useDefaultMuteFor = false
        notificationSettings.muteFor = 3600
    }
}
