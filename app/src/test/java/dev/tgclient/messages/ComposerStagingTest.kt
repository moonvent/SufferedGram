package dev.tgclient.messages

import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerStagingTest {
    private val staging = ComposerStaging(mutableStateOf(true), mutableStateOf(null), mutableStateOf(true), mutableStateOf(false))

    @Test
    fun aMessageCountsAsSentOnceAndOnlyWhenAccepted() {
        staging.submit("text", ComposerState(accepted = 2))
        assertNull(staging.takeAccepted(ComposerState(accepted = 2)))
        assertEquals("text", staging.takeAccepted(ComposerState(accepted = 3)))
        assertNull(staging.takeAccepted(ComposerState(accepted = 4)))
    }
}
