package dev.tgclient.chats

import android.content.Context
import dev.tgclient.R
import org.drinkless.tdlib.TdApi

// The archive stores TDLib constructor IDs so it can resolve the same labels without live objects.
internal fun messageContentLabel(constructor: Int): Int? = when (constructor) {
    TdApi.MessageText.CONSTRUCTOR -> R.string.message_compose
    TdApi.MessageRichMessage.CONSTRUCTOR -> R.string.rich_text
    TdApi.MessageAnimation.CONSTRUCTOR -> R.string.animation
    TdApi.MessageAudio.CONSTRUCTOR -> R.string.audio
    TdApi.MessageDocument.CONSTRUCTOR -> R.string.file
    TdApi.MessagePaidMedia.CONSTRUCTOR -> R.string.paid_media
    TdApi.MessagePhoto.CONSTRUCTOR -> R.string.photo
    TdApi.MessageSticker.CONSTRUCTOR -> R.string.sticker
    TdApi.MessageVideo.CONSTRUCTOR -> R.string.video
    TdApi.MessageVideoNote.CONSTRUCTOR -> R.string.video_note
    TdApi.MessageVoiceNote.CONSTRUCTOR -> R.string.voice_note
    TdApi.MessageExpiredPhoto.CONSTRUCTOR -> R.string.content_expired_photo
    TdApi.MessageExpiredVideo.CONSTRUCTOR -> R.string.content_expired_video
    TdApi.MessageExpiredVideoNote.CONSTRUCTOR -> R.string.content_expired_video_note
    TdApi.MessageExpiredVoiceNote.CONSTRUCTOR -> R.string.content_expired_voice_note
    TdApi.MessageLiveLocation.CONSTRUCTOR -> R.string.content_live_location
    TdApi.MessageLocation.CONSTRUCTOR,
    TdApi.MessageVenue.CONSTRUCTOR -> R.string.location
    TdApi.MessageContact.CONSTRUCTOR -> R.string.contact
    TdApi.MessageAnimatedEmoji.CONSTRUCTOR -> R.string.content_animated_emoji
    TdApi.MessageDice.CONSTRUCTOR,
    TdApi.MessageStakeDice.CONSTRUCTOR -> R.string.content_dice
    TdApi.MessageGame.CONSTRUCTOR -> R.string.game
    TdApi.MessagePoll.CONSTRUCTOR -> R.string.poll
    TdApi.MessageStory.CONSTRUCTOR -> R.string.story
    TdApi.MessageWidget.CONSTRUCTOR -> R.string.content_widget
    TdApi.MessageChecklist.CONSTRUCTOR -> R.string.content_checklist
    TdApi.MessageInvoice.CONSTRUCTOR -> R.string.content_invoice
    TdApi.MessageCall.CONSTRUCTOR -> R.string.content_call
    TdApi.MessageGroupCall.CONSTRUCTOR -> R.string.content_group_call
    TdApi.MessageVideoChatScheduled.CONSTRUCTOR -> R.string.content_video_chat_scheduled
    TdApi.MessageVideoChatStarted.CONSTRUCTOR -> R.string.message_video_chat_started
    TdApi.MessageVideoChatEnded.CONSTRUCTOR -> R.string.message_video_chat_ended
    TdApi.MessageInviteVideoChatParticipants.CONSTRUCTOR -> R.string.content_video_chat_invite
    TdApi.MessagePollOptionAdded.CONSTRUCTOR -> R.string.content_poll_option_added
    TdApi.MessagePollOptionDeleted.CONSTRUCTOR -> R.string.content_poll_option_removed
    TdApi.MessageBasicGroupChatCreate.CONSTRUCTOR,
    TdApi.MessageSupergroupChatCreate.CONSTRUCTOR -> R.string.chat_created
    TdApi.MessageChatChangeTitle.CONSTRUCTOR -> R.string.chat_title_changed
    TdApi.MessageChatChangePhoto.CONSTRUCTOR -> R.string.chat_photo_changed
    TdApi.MessageChatDeletePhoto.CONSTRUCTOR -> R.string.message_photo_removed
    TdApi.MessageChatOwnerLeft.CONSTRUCTOR -> R.string.content_chat_owner_left
    TdApi.MessageChatOwnerChanged.CONSTRUCTOR -> R.string.content_chat_owner_changed
    TdApi.MessageChatHasProtectedContentToggled.CONSTRUCTOR -> R.string.content_content_protection_changed
    TdApi.MessageChatHasProtectedContentDisableRequested.CONSTRUCTOR -> R.string.content_content_protection_request
    TdApi.MessageChatAddMembers.CONSTRUCTOR -> R.string.chat_joined
    TdApi.MessageChatJoinByLink.CONSTRUCTOR,
    TdApi.MessageChatJoinByRequest.CONSTRUCTOR,
    TdApi.MessageChatJoinFromCommunity.CONSTRUCTOR -> R.string.message_joined
    TdApi.MessageChatDeleteMember.CONSTRUCTOR -> R.string.chat_left
    TdApi.MessageChatAddedToCommunity.CONSTRUCTOR -> R.string.content_community_added
    TdApi.MessageChatRemovedFromCommunity.CONSTRUCTOR -> R.string.content_community_removed
    TdApi.MessageChatUpgradeTo.CONSTRUCTOR,
    TdApi.MessageChatUpgradeFrom.CONSTRUCTOR -> R.string.message_chat_upgraded
    TdApi.MessagePinMessage.CONSTRUCTOR -> R.string.message_pinned
    TdApi.MessageScreenshotTaken.CONSTRUCTOR -> R.string.message_screenshot
    TdApi.MessageChatSetBackground.CONSTRUCTOR -> R.string.message_background_changed
    TdApi.MessageChatSetTheme.CONSTRUCTOR -> R.string.message_theme_changed
    TdApi.MessageChatSetMessageAutoDeleteTime.CONSTRUCTOR -> R.string.message_auto_delete_changed
    TdApi.MessageChatBoost.CONSTRUCTOR -> R.string.content_chat_boost
    TdApi.MessageForumTopicCreated.CONSTRUCTOR -> R.string.message_topic_created
    TdApi.MessageForumTopicEdited.CONSTRUCTOR,
    TdApi.MessageForumTopicIsClosedToggled.CONSTRUCTOR,
    TdApi.MessageForumTopicIsHiddenToggled.CONSTRUCTOR -> R.string.message_topic_changed
    TdApi.MessageSuggestProfilePhoto.CONSTRUCTOR -> R.string.content_suggest_profile_photo
    TdApi.MessageSuggestBirthdate.CONSTRUCTOR -> R.string.content_suggest_birthdate
    TdApi.MessageCustomServiceAction.CONSTRUCTOR -> R.string.message_service
    TdApi.MessageGameScore.CONSTRUCTOR -> R.string.content_game_score
    TdApi.MessageManagedBotCreated.CONSTRUCTOR -> R.string.content_managed_bot_created
    TdApi.MessageBotInvite.CONSTRUCTOR -> R.string.content_bot_invite
    TdApi.MessagePaymentSuccessful.CONSTRUCTOR,
    TdApi.MessagePaymentSuccessfulBot.CONSTRUCTOR -> R.string.content_payment_successful
    TdApi.MessagePaymentRefunded.CONSTRUCTOR,
    TdApi.MessagePaidMessagesRefunded.CONSTRUCTOR -> R.string.content_payment_refunded
    TdApi.MessageGiftedPremium.CONSTRUCTOR -> R.string.content_premium_gift
    TdApi.MessagePremiumGiftCode.CONSTRUCTOR -> R.string.content_premium_gift_code
    TdApi.MessageGiveawayCreated.CONSTRUCTOR -> R.string.content_giveaway_created
    TdApi.MessageGiveaway.CONSTRUCTOR -> R.string.content_giveaway
    TdApi.MessageGiveawayCompleted.CONSTRUCTOR -> R.string.content_giveaway_completed
    TdApi.MessageGiveawayWinners.CONSTRUCTOR -> R.string.content_giveaway_winners
    TdApi.MessageGiftedStars.CONSTRUCTOR -> R.string.content_gifted_stars
    TdApi.MessageGiftedGrams.CONSTRUCTOR -> R.string.content_gifted_grams
    TdApi.MessageGiveawayPrizeStars.CONSTRUCTOR -> R.string.content_giveaway_prize
    TdApi.MessageTonWalletTransfer.CONSTRUCTOR -> R.string.content_wallet_transfer
    TdApi.MessageTonConnectRequest.CONSTRUCTOR -> R.string.content_wallet_connect
    TdApi.MessageGift.CONSTRUCTOR -> R.string.content_gift
    TdApi.MessageUpgradedGift.CONSTRUCTOR -> R.string.content_upgraded_gift
    TdApi.MessageRefundedUpgradedGift.CONSTRUCTOR -> R.string.content_gift_refunded
    TdApi.MessageUpgradedGiftPurchaseOffer.CONSTRUCTOR,
    TdApi.MessageUpgradedGiftOnChainPurchaseOffer.CONSTRUCTOR -> R.string.content_gift_offer
    TdApi.MessageUpgradedGiftPurchaseOfferRejected.CONSTRUCTOR -> R.string.content_gift_offer_rejected
    TdApi.MessagePaidMessagePriceChanged.CONSTRUCTOR,
    TdApi.MessageDirectMessagePriceChanged.CONSTRUCTOR -> R.string.content_message_price_changed
    TdApi.MessageUnpaidMessagesAllowedByLink.CONSTRUCTOR -> R.string.content_free_messages_by_link
    TdApi.MessageChecklistTasksDone.CONSTRUCTOR -> R.string.content_checklist_updated
    TdApi.MessageChecklistTasksAdded.CONSTRUCTOR -> R.string.content_checklist_tasks_added
    TdApi.MessageSuggestedPostApprovalFailed.CONSTRUCTOR -> R.string.content_suggested_post_failed
    TdApi.MessageSuggestedPostApproved.CONSTRUCTOR -> R.string.content_suggested_post_approved
    TdApi.MessageSuggestedPostDeclined.CONSTRUCTOR -> R.string.content_suggested_post_declined
    TdApi.MessageSuggestedPostPaid.CONSTRUCTOR -> R.string.content_suggested_post_paid
    TdApi.MessageSuggestedPostRefunded.CONSTRUCTOR -> R.string.content_suggested_post_refunded
    TdApi.MessageContactRegistered.CONSTRUCTOR -> R.string.message_contact_registered
    TdApi.MessageUsersShared.CONSTRUCTOR -> R.string.content_users_shared
    TdApi.MessageChatShared.CONSTRUCTOR -> R.string.content_chat_shared
    TdApi.MessageBotWriteAccessAllowed.CONSTRUCTOR -> R.string.content_bot_access
    TdApi.MessageWebAppDataSent.CONSTRUCTOR,
    TdApi.MessageWebAppDataReceived.CONSTRUCTOR -> R.string.content_web_app_data
    TdApi.MessagePassportDataSent.CONSTRUCTOR,
    TdApi.MessagePassportDataReceived.CONSTRUCTOR -> R.string.content_passport_data
    TdApi.MessageProximityAlertTriggered.CONSTRUCTOR -> R.string.content_proximity_alert
    TdApi.MessageUnsupported.CONSTRUCTOR -> R.string.message_unavailable
    else -> null
}

internal fun TdApi.MessageContent.summaryLabel(context: Context): String {
    val label = context.getString(messageContentLabel(constructor) ?: R.string.message_unavailable)
    val detail = when (this) {
        is TdApi.MessageAnimatedEmoji -> emoji
        is TdApi.MessageSticker -> return stickerLabel(context, sticker.emoji)
        is TdApi.MessageDice -> if (value > 0) context.getString(R.string.content_dice_result, emoji, value) else emoji
        is TdApi.MessageStakeDice -> value.takeIf { it > 0 }?.toString()
        is TdApi.MessageGame -> game.title
        is TdApi.MessageGameScore -> return context.getString(R.string.content_game_score_value, score)
        is TdApi.MessagePoll -> return context.getString(R.string.poll_preview, singleLine(poll.question.previewText(context)))
        is TdApi.MessagePollOptionAdded -> text.previewText(context)
        is TdApi.MessagePollOptionDeleted -> text.previewText(context)
        is TdApi.MessageContact -> "${contact.firstName} ${contact.lastName}"
        is TdApi.MessageVenue -> venue.title
        is TdApi.MessageChecklist -> list.title.previewText(context)
        is TdApi.MessageInvoice -> productInfo.title
        is TdApi.MessageUpgradedGift -> gift.title
        is TdApi.MessageChatChangeTitle -> return context.getString(R.string.message_title_changed, singleLine(title))
        is TdApi.MessageCustomServiceAction -> return singleLine(text).ifBlank { label }
        is TdApi.MessageCall -> return context.getString(when {
            discardReason is TdApi.CallDiscardReasonMissed && isVideo -> R.string.content_missed_video_call
            discardReason is TdApi.CallDiscardReasonMissed -> R.string.content_missed_call
            isVideo -> R.string.content_video_call
            else -> R.string.content_call
        })
        is TdApi.MessageGroupCall -> return context.getString(when {
            wasMissed -> R.string.content_missed_group_call
            isVideo -> R.string.content_group_video_call
            else -> R.string.content_group_call
        })
        else -> null
    }
    return detail?.let(::singleLine)?.takeIf(String::isNotBlank)?.let {
        context.getString(R.string.message_labeled_value, label, it)
    } ?: label
}

internal fun stickerLabel(context: Context, emoji: String): String =
    if (emoji.isBlank()) context.getString(R.string.sticker) else context.getString(R.string.message_sticker_emoji, emoji)
