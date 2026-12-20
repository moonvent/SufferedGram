package dev.tgclient.messages

import androidx.compose.runtime.Immutable
import org.drinkless.tdlib.TdApi

/** What the current user may send in a group or private chat (channels go by posting rights instead). */
@Immutable
internal data class SendRights(
    val text: Boolean,
    val voice: Boolean,
    val videoNote: Boolean,
    val photos: Boolean,
    val videos: Boolean,
    val documents: Boolean,
    val stickers: Boolean
) {
    infix fun and(other: SendRights) = SendRights(
        text && other.text, voice && other.voice, videoNote && other.videoNote, photos && other.photos,
        videos && other.videos, documents && other.documents, stickers && other.stickers
    )

    /** In a private chat: the partner may refuse voice and video messages, or new chats from non-Premium users. */
    fun withPartnerLimits(notesRestricted: Boolean, newChatsRestricted: Boolean): SendRights = when {
        newChatsRestricted -> None
        notesRestricted -> copy(voice = false, videoNote = false)
        else -> this
    }

    companion object {
        val None = SendRights(false, false, false, false, false, false, false)
        val All = SendRights(true, true, true, true, true, true, true)

        fun of(permissions: TdApi.ChatPermissions) = SendRights(
            permissions.canSendBasicMessages, permissions.canSendVoiceNotes, permissions.canSendVideoNotes,
            permissions.canSendPhotos, permissions.canSendVideos, permissions.canSendDocuments,
            permissions.canSendOtherMessages
        )

        /**
         * Rights in a group from its default [permissions] and the user's own [status] there: administrators are
         * not bound by the defaults, a restricted member gets the stricter of the defaults and their own limits.
         * An unknown status (not loaded yet) or a left member keeps the defaults, so the composer does not flicker
         * off while the group loads.
         */
        fun inGroup(permissions: TdApi.ChatPermissions, status: TdApi.ChatMemberStatus?, active: Boolean): SendRights =
            if (!active) None else when (status) {
                is TdApi.ChatMemberStatusCreator -> if (status.isMember) All else None
                is TdApi.ChatMemberStatusAdministrator -> All
                is TdApi.ChatMemberStatusRestricted ->
                    if (status.isMember) of(permissions) and of(status.permissions) else None
                is TdApi.ChatMemberStatusBanned -> None
                else -> of(permissions)
            }
    }
}
