package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageActionsTest {
    @Test
    fun quickReactionRespectsAvailabilityAndPremium() {
        val first = Reaction.Emoji("❤️")
        val default = Reaction.Emoji("👍")
        val custom = Reaction.Custom(42L)
        val choices = listOf(ReactionChoice(custom, true), ReactionChoice(first, false), ReactionChoice(default, false))
        assertEquals(default, quickReaction(default, choices))
        assertEquals(first, quickReaction(custom, choices))
        assertEquals(first, quickReaction(null, choices))
        assertEquals(custom, quickReaction(custom, choices, allowUnlistedDefault = true))
        assertNull(quickReaction(null, choices.take(1)))
        assertNull(quickReaction(Reaction.Paid, emptyList(), allowUnlistedDefault = true))
    }

    @Test
    fun parsesTdlibDefaultReactionOption() {
        assertEquals(Reaction.Emoji("👍"), defaultReaction("👍"))
        assertEquals(Reaction.Custom(0x0102030405060708), defaultReaction("#CAcGBQQDAgE="))
        assertNull(defaultReaction("#invalid"))
        assertNull(defaultReaction("-"))
        assertNull(defaultReaction("$"))
    }

    @Test
    fun choicesPreserveTopOrderAndSkipPaid() {
        val top = TdApi.AvailableReaction(TdApi.ReactionTypeEmoji("❤️"), false)
        val custom = TdApi.AvailableReaction(TdApi.ReactionTypeCustomEmoji(42L), true)
        val paid = TdApi.AvailableReaction(TdApi.ReactionTypePaid(), false)
        val list = TdApi.AvailableReactions(arrayOf(top, paid), arrayOf(custom), arrayOf(top), false, false, null)
        assertEquals(listOf(ReactionChoice(Reaction.Emoji("❤️"), false), ReactionChoice(Reaction.Custom(42L), true)), list.choices())
    }

    @Test
    fun interactionInfoKeepsPaidCountsAndGoneReactionsClearTheRow() {
        val reactions = TdApi.MessageReactions(
            arrayOf(
                TdApi.MessageReaction(TdApi.ReactionTypeCustomEmoji(42L), 3, true, null, emptyArray()),
                TdApi.MessageReaction(TdApi.ReactionTypePaid(), 8, false, null, emptyArray())
            ),
            false, emptyArray(), true
        )
        val chips = reactions.chips(123L)
        assertEquals(
            listOf(
                ReactionChip(123L, Reaction.Custom(42L), 3, true, true),
                ReactionChip(123L, Reaction.Paid, 8, false, true)
            ),
            chips
        )
        assertFalse(chips[1].chosen)
        assertTrue((null as TdApi.MessageReactions?).chips(123L).isEmpty())
    }

    @Test
    fun pinnedPagesKeepNewestFirstWithOneEntryPerMessage() {
        val newest = PinnedMessage(100L, "Newest")
        val boundary = PinnedMessage(70L, "Boundary")
        val updated = boundary.copy(preview = "Edited boundary")
        val older = PinnedMessage(20L, "Older")
        assertEquals(listOf(newest, updated, older), mergePinned(listOf(newest, boundary), listOf(older, updated)))
    }
}
