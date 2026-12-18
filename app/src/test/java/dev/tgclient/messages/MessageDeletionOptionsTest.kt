package dev.tgclient.messages

import org.junit.Assert.assertEquals
import org.junit.Test

class MessageDeletionOptionsTest {
    @Test
    fun showsEachPermittedScopeAndUsesOneLabelForASingleScope() {
        assertEquals(
            MessageDeletionOptions(forSelf = true, forEveryone = true, plainLabel = false),
            MessageDeletionOptions.forChat(self = true, everyone = true, savedMessages = false)
        )
        assertEquals(
            MessageDeletionOptions(forSelf = true, forEveryone = false, plainLabel = true),
            MessageDeletionOptions.forChat(self = true, everyone = false, savedMessages = false)
        )
        assertEquals(
            MessageDeletionOptions(forSelf = false, forEveryone = true, plainLabel = true),
            MessageDeletionOptions.forChat(self = false, everyone = true, savedMessages = false)
        )
    }

    @Test
    fun savedMessagesShowsOneAction() {
        assertEquals(
            MessageDeletionOptions(forSelf = true, forEveryone = false, plainLabel = true),
            MessageDeletionOptions.forChat(self = true, everyone = true, savedMessages = true)
        )
        assertEquals(
            MessageDeletionOptions(forSelf = false, forEveryone = true, plainLabel = true),
            MessageDeletionOptions.forChat(self = false, everyone = true, savedMessages = true)
        )
    }

    @Test
    fun noCommonScopeOffersNoAction() {
        assertEquals(
            MessageDeletionOptions(forSelf = false, forEveryone = false, plainLabel = true),
            MessageDeletionOptions.forChat(self = false, everyone = false, savedMessages = false)
        )
    }
}
