package dev.tgclient.messages

import dev.tgclient.stars.groupMessagePrice
import dev.tgclient.stars.messagePrice
import dev.tgclient.bots.BotSession
import dev.tgclient.td.TdException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/** What the composer allows here: the chat's permissions, the user's own status in it, and the limits a private partner has set. */
internal class ComposerRights(
    chat: OpenChat,
    private val payments: PaidMessages,
    private val bots: BotSession
) : OpenChatPart(chat) {
    /** The other person of a private chat. */
    var partner: Long? = null
        private set
    private var myId = 0L
    private var partnerIsRegular = false
    private var partnerName: String? = null
    private var partnerNotesRestricted = false
    private var partnerRestrictsNewChats = false

    private var defaultPermissions: TdApi.ChatPermissions? = null
    private var memberStatus: TdApi.ChatMemberStatus? = null
    private var basicGroupId: Long? = null
    private var basicGroupActive = true
    private var supergroupId: Long? = null
    private var isChannel = false
    private var listedPrice: Long? = null

    private var pollPermission = false
    private var privatePollsAllowed = false
    private var pollGroupActive = true

    fun open(info: TdApi.Chat) {
        partner = (info.type as? TdApi.ChatTypePrivate)?.userId
        basicGroupId = (info.type as? TdApi.ChatTypeBasicGroup)?.basicGroupId
        supergroupId = (info.type as? TdApi.ChatTypeSupergroup)?.supergroupId
        isChannel = chat.kind == ChatKind.Channel
        privatePollsAllowed = chat.savedMessages
        pollPermission = info.permissions.canSendPolls
        defaultPermissions = info.permissions
        mutableComposer.value = ComposerState(
            messagePrice = mutableComposer.value.messagePrice,
            ready = true,
            pollsAllowed = privatePollsAllowed && pollPermission,
            channelPoll = isChannel
        ).with(if (isChannel) SendRights.None else SendRights.of(info.permissions))
    }

    /** Asks for the member status, the partner's limits and the price. The composer changes as the answers arrive. */
    fun load() {
        scope.launch {
            try {
                basicGroupId?.let { applyBasicGroup(client.send(TdApi.GetBasicGroup(it))) }
                supergroupId?.let { applySupergroup(client.send(TdApi.GetSupergroup(it))) }
            } catch (_: TdException) {
                // A chat with unknown membership or posting rights keeps poll creation disabled.
            }
        }
        scope.launch {
            val partner = partner ?: return@launch
            try {
                if (!isSelf()) loadPartner(client.send(TdApi.GetUser(partner)))
            } catch (_: TdException) {
                // A date can still be selected if the partner's status is unavailable.
            }
        }
    }

    /** True in the chat with oneself. */
    suspend fun isSelf(): Boolean {
        if (myId == 0L) myId = client.send(TdApi.GetMe()).id
        return myId == partner
    }

    fun handle(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateUser -> if (isOther(update.user.id)) {
                partnerIsRegular = update.user.type is TdApi.UserTypeRegular
                setPartnerStatus(update.user.status)
            }
            is TdApi.UpdateUserStatus -> if (isOther(update.userId)) setPartnerStatus(update.status)
            is TdApi.UpdateSupergroup -> applySupergroup(update.supergroup)
            is TdApi.UpdateBasicGroup -> applyBasicGroup(update.basicGroup)
            is TdApi.UpdateChatPermissions -> if (update.chatId == chatId && !isChannel && mutableComposer.value.ready) {
                defaultPermissions = update.permissions
                refreshSendRights()
                pollPermission = update.permissions.canSendPolls
                refreshPollRights()
            }
            is TdApi.UpdateSupergroupFullInfo -> if (update.supergroupId == supergroupId && !isChannel) {
                payments.setPrice(update.supergroupFullInfo.outgoingPaidMessageStarCount)
            }
            is TdApi.UpdateUserFullInfo -> if (update.userId == partner && partnerIsRegular) {
                payments.setPrice(update.userFullInfo.outgoingPaidMessageStarCount)
                val restricted = update.userFullInfo.hasRestrictedVoiceAndVideoNoteMessages
                if (restricted != partnerNotesRestricted) {
                    partnerNotesRestricted = restricted
                    refreshSendRights()
                }
            }
        }
    }

    private fun isOther(userId: Long) = userId == partner && myId != 0L && myId != userId

    private suspend fun loadPartner(user: TdApi.User) {
        bots.setPartner(user)
        if (user.type is TdApi.UserTypeBot) {
            privatePollsAllowed = client.send(TdApi.CanSendMessageToUser(user.id, false)) is TdApi.CanSendMessageToUserResultOk
            refreshPollRights()
        }
        partnerIsRegular = user.type is TdApi.UserTypeRegular
        setPartnerStatus(user.status)
        if (partnerIsRegular) loadPartnerLimits(user)
    }

    /** A user may refuse voice and video messages, or new chats from anyone without Premium: check before sending. */
    private suspend fun loadPartnerLimits(user: TdApi.User) {
        partnerName = user.firstName.ifBlank { user.lastName }.ifBlank { null }
        try {
            partnerNotesRestricted = client.send(TdApi.GetUserFullInfo(user.id)).hasRestrictedVoiceAndVideoNoteMessages
            val access = client.send(TdApi.CanSendMessageToUser(user.id, false))
            partnerRestrictsNewChats = access is TdApi.CanSendMessageToUserResultUserRestrictsNewChats
            payments.setPrice(access.messagePrice)
        } catch (_: TdException) {
            // Unknown limits leave the composer as the chat's permissions set it; a refused send still reports why.
        }
        refreshSendRights()
    }

    private fun setPartnerStatus(status: TdApi.UserStatus) {
        val available = partnerIsRegular && (status is TdApi.UserStatusOnline || status is TdApi.UserStatusOffline)
        if (mutableComposer.value.whenOnline != available) {
            mutableComposer.value = mutableComposer.value.copy(whenOnline = available)
        }
    }

    /** The composer's rights in a group or private chat, from everything known so far. */
    private fun refreshSendRights() {
        val defaults = defaultPermissions ?: return
        val rights = when (chat.kind) {
            ChatKind.Group -> SendRights.inGroup(defaults, memberStatus, basicGroupActive)
            ChatKind.Private -> SendRights.of(defaults).withPartnerLimits(partnerNotesRestricted, partnerRestrictsNewChats)
            ChatKind.Channel -> return
        }
        val name = (partnerName ?: chat.title).takeIf { chat.kind == ChatKind.Private }
        mutableComposer.value = mutableComposer.value.with(rights).copy(
            notesRefusedBy = name.takeIf { partnerNotesRestricted && !partnerRestrictsNewChats },
            premiumOnlyPartner = name.takeIf { partnerRestrictsNewChats }
        )
    }

    private fun refreshPollRights() {
        val allowed = when (chat.kind) {
            ChatKind.Private -> privatePollsAllowed && pollPermission
            ChatKind.Group -> pollGroupActive && canSendGroupPolls(memberStatus, pollPermission)
            ChatKind.Channel -> return
        }
        mutableComposer.value = mutableComposer.value.copy(pollsAllowed = allowed)
    }

    private fun applyBasicGroup(group: TdApi.BasicGroup) {
        if (group.id != basicGroupId) return
        memberStatus = group.status
        pollGroupActive = group.isActive
        basicGroupActive = group.isActive
        refreshPollRights()
        refreshSendRights()
    }

    private fun applySupergroup(group: TdApi.Supergroup) {
        if (group.id != supergroupId) return
        if (!isChannel) {
            memberStatus = group.status
            pollGroupActive = !group.isDirectMessagesGroup
            refreshPollRights()
            refreshSendRights()
            loadGroupPrice(group)
            return
        }
        val canPost = when (val status = group.status) {
            is TdApi.ChatMemberStatusCreator -> true
            is TdApi.ChatMemberStatusAdministrator -> status.rights.canPostMessages
            else -> false
        }
        mutableComposer.value = mutableComposer.value.with(if (canPost) SendRights.All else SendRights.None)
            .copy(pollsAllowed = canPost && !group.isDirectMessagesGroup)
    }

    private fun loadGroupPrice(group: TdApi.Supergroup) {
        if (listedPrice == group.paidMessageStarCount) return
        listedPrice = group.paidMessageStarCount
        scope.launch {
            try {
                payments.setPrice(client.groupMessagePrice(group))
            } catch (_: TdException) {
                // The server names the price when it refuses a message.
            }
        }
    }

    private fun ComposerState.with(rights: SendRights) = copy(
        allowed = rights.text,
        voiceAllowed = rights.voice,
        videoNoteAllowed = rights.videoNote,
        photosAllowed = rights.photos,
        videosAllowed = rights.videos,
        documentsAllowed = rights.documents,
        stickersAllowed = rights.stickers
    )
}
