package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageTagsTest {
    @Test
    fun fallbackRecognizesTagsWithoutLinkingPricesOrUrlFragments() {
        val text = "See #café_2 and \$ACME. Costs \$20. https://example.com/#fragment"
        assertEquals(listOf("#café_2", "\$ACME"), annotations(text))
    }

    @Test
    fun fallbackRespectsCodeAndSpoilersAndDoesNotDuplicateTdlibTags() {
        val text = "🚀 #news #code \$NOTE #hidden"
        fun entity(value: String, type: TdApi.TextEntityType) =
            TdApi.TextEntity(text.indexOf(value), value.length, type)
        val entities = arrayOf(
            entity("#news", TdApi.TextEntityTypeHashtag()),
            entity("#code", TdApi.TextEntityTypeCode()),
            entity("\$NOTE", TdApi.TextEntityTypeCashtag()),
            entity("#hidden", TdApi.TextEntityTypeSpoiler())
        )
        assertEquals(listOf("#news", "\$NOTE"), annotations(text, entities))
        assertEquals(listOf("#news", "\$NOTE", "#hidden"), annotations(text, entities, setOf(text.indexOf("#hidden"))))
    }

    private fun annotations(
        text: String,
        entities: Array<TdApi.TextEntity> = emptyArray(),
        revealed: Set<Int> = emptySet()
    ) = formatMessageText(TdApi.FormattedText(text, entities), '*', revealed) { }.flatMap { block ->
        block.text.getStringAnnotations(MESSAGE_TAG, 0, block.text.length).map { it.item }
    }
}
