package dev.tgclient.messages

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendRightsTest {
    private fun permissions(voice: Boolean = true, text: Boolean = true) = TdApi.ChatPermissions().apply {
        canSendBasicMessages = text
        canSendVoiceNotes = voice
        canSendVideoNotes = voice
        canSendPhotos = true
        canSendVideos = true
        canSendDocuments = true
        canSendOtherMessages = true
    }

    @Test
    fun partnerRefusingNotesKeepsTextButNotVoice() {
        val rights = SendRights.of(permissions()).withPartnerLimits(notesRestricted = true, newChatsRestricted = false)
        assertTrue(rights.text)
        assertTrue(rights.photos)
        assertFalse(rights.voice)
        assertFalse(rights.videoNote)
    }

    @Test
    fun premiumOnlyPartnerBlocksEverything() {
        assertEquals(
            SendRights.None,
            SendRights.of(permissions()).withPartnerLimits(notesRestricted = false, newChatsRestricted = true)
        )
    }

    @Test
    fun administratorIgnoresGroupDefaults() {
        val admin = TdApi.ChatMemberStatusAdministrator()
        assertEquals(SendRights.All, SendRights.inGroup(permissions(voice = false, text = false), admin, true))
    }

    @Test
    fun restrictedMemberGetsTheStricterOfBoth() {
        val restricted = TdApi.ChatMemberStatusRestricted().apply {
            isMember = true
            permissions = permissions(voice = false)
        }
        val rights = SendRights.inGroup(permissions(), restricted, true)
        assertTrue(rights.text)
        assertFalse(rights.voice)
        assertFalse(SendRights.inGroup(permissions(text = false), restricted, true).text)
    }

    @Test
    fun unknownStatusKeepsDefaultsAndBannedOrInactiveGetsNothing() {
        assertEquals(SendRights.of(permissions(voice = false)), SendRights.inGroup(permissions(voice = false), null, true))
        assertEquals(SendRights.None, SendRights.inGroup(permissions(), TdApi.ChatMemberStatusBanned(), true))
        assertEquals(SendRights.None, SendRights.inGroup(permissions(), TdApi.ChatMemberStatusMember(), false))
    }
}
