package dev.tgclient.messages

import org.junit.Assert.assertEquals
import org.junit.Test

class MessageDeletionOptionsTest {
    @Test
    fun privateChatShowsEachPermittedScope() {
        assertEquals(
            MessageDeletionOptions(forSelf = true, forEveryone = true, plainLabel = false),
            MessageDeletionOptions.forChat(self = true, everyone = true, kind = ChatKind.Private, savedMessages = false)
        )
        assertEquals(
            MessageDeletionOptions(forSelf = true, forEveryone = false, plainLabel = false),
            MessageDeletionOptions.forChat(self = true, everyone = false, kind = ChatKind.Private, savedMessages = false)
        )
    }

    @Test
    fun savedMessagesShowsOneAction() {
        assertEquals(
            MessageDeletionOptions(forSelf = true, forEveryone = false, plainLabel = true),
            MessageDeletionOptions.forChat(self = true, everyone = true, kind = ChatKind.Private, savedMessages = true)
        )
        assertEquals(
            MessageDeletionOptions(forSelf = false, forEveryone = true, plainLabel = true),
            MessageDeletionOptions.forChat(self = false, everyone = true, kind = ChatKind.Private, savedMessages = true)
        )
    }

    @Test
    fun channelsUseChannelWideDeletionWhenPermitted() {
        assertEquals(
            MessageDeletionOptions(forSelf = false, forEveryone = true, plainLabel = true),
            MessageDeletionOptions.forChat(self = false, everyone = true, kind = ChatKind.Channel, savedMessages = false)
        )
        assertEquals(
            MessageDeletionOptions(forSelf = false, forEveryone = false, plainLabel = true),
            MessageDeletionOptions.forChat(self = false, everyone = false, kind = ChatKind.Channel, savedMessages = false)
        )
    }
}
