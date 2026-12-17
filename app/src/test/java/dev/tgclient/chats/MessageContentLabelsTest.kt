package dev.tgclient.chats

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageContentLabelsTest {
    @Test
    fun everyGeneratedMessageContentHasALabel() {
        val types = TdApi::class.java.declaredClasses.filter { it.superclass == TdApi.MessageContent::class.java }
        assertTrue(types.isNotEmpty())
        for (type in types) {
            val constructor = type.getField("CONSTRUCTOR").getInt(null)
            assertNotNull(type.simpleName, messageContentLabel(constructor))
        }
    }
}
