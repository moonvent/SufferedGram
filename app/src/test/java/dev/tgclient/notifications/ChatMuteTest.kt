package dev.tgclient.notifications

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMuteTest {
    @Test
    fun muteOverridesScopeAndPreservesOtherNotificationSettings() {
        val original = TdApi.ChatNotificationSettings().apply {
            useDefaultMuteFor = true
            soundId = 42
            showPreview = true
            muteStories = true
            storySoundId = 43
            disablePinnedMessageNotifications = true
            disableMentionNotifications = true
        }

        for (duration in MuteDuration.entries) {
            val result = original.withMuteFor(duration.seconds, scopeMuted = false)
            assertFalse(result.useDefaultMuteFor)
            assertEquals(duration.seconds, result.muteFor)
            assertEquals(original.soundId, result.soundId)
            assertEquals(original.showPreview, result.showPreview)
            assertEquals(original.muteStories, result.muteStories)
            assertEquals(original.storySoundId, result.storySoundId)
            assertEquals(original.disablePinnedMessageNotifications, result.disablePinnedMessageNotifications)
            assertEquals(original.disableMentionNotifications, result.disableMentionNotifications)
        }

        assertEquals(listOf(900, 1800, 3600, 28_800, Int.MAX_VALUE), MuteDuration.entries.map { it.seconds })
    }

    @Test
    fun unmuteOverridesMutedOrUnknownScopeAndRestoresAnUnmutedDefault() {
        val settings = TdApi.ChatNotificationSettings()
        assertFalse(settings.withMuteFor(0, scopeMuted = true).useDefaultMuteFor)
        assertFalse(settings.withMuteFor(0, scopeMuted = null).useDefaultMuteFor)
        assertTrue(settings.withMuteFor(0, scopeMuted = false).useDefaultMuteFor)
        assertEquals(0, settings.withMuteFor(0, scopeMuted = true).muteFor)
    }
}
