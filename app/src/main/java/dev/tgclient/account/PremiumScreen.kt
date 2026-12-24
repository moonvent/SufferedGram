package dev.tgclient.account

import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import dev.tgclient.R
import dev.tgclient.settings.PageButton
import dev.tgclient.settings.PageNote
import dev.tgclient.settings.RowDivider
import dev.tgclient.settings.SettingRow
import dev.tgclient.settings.SettingsLabels
import dev.tgclient.settings.SettingsSubpage
import dev.tgclient.settings.pageHeading
import dev.tgclient.settings.pageNote
import dev.tgclient.settings.rememberPageActions
import dev.tgclient.settings.rememberRemote
import dev.tgclient.settings.remote
import dev.tgclient.ui.grouped
import org.drinkless.tdlib.TdApi

@Composable
internal fun PremiumScreen(account: AccountControls, onBack: () -> Unit) {
    val page = rememberPageActions()
    val premium = rememberRemote(account) { account.premium() }
    val uri = LocalUriHandler.current
    SettingsSubpage(stringResource(R.string.premium_title), onBack, page) {
        remote(premium) { value ->
            val state = value.state.state?.text.orEmpty()
            item("state") {
                PageNote(state.ifBlank { stringResource(if (value.active) R.string.premium_active else R.string.premium_inactive) })
            }
            val link = value.features.paymentLink
            if (!value.active && link != null) {
                item("subscribe") {
                    PageButton(stringResource(R.string.premium_subscribe), !page.busy) { page.run { uri.openUri(account.link(link)) } }
                }
                pageNote(R.string.premium_subscribe_note)
            }
            val features = value.features.features.mapNotNull { it.title }.distinct()
            if (features.isNotEmpty()) pageHeading(R.string.premium_features)
            items(features, key = { "feature:$it" }) { InfoRow(stringResource(it), null) }
            val limits = value.features.limits.mapNotNull { limit -> limit.type.title?.let { it to limit } }
            if (limits.isNotEmpty()) pageHeading(R.string.premium_limits)
            items(limits, key = { "limit:${it.first}" }) { (title, limit) ->
                InfoRow(
                    stringResource(title), stringResource(R.string.premium_limit, limit.defaultValue.grouped(), limit.premiumValue.grouped())
                )
            }
        }
    }
}

/** A row that only tells something. */
@Composable
internal fun InfoRow(title: String, summary: String?, trailing: (@Composable () -> Unit)? = null) {
    SettingRow(SettingsLabels(AnnotatedString(title), summary?.let(::AnnotatedString)), Modifier, trailing = trailing)
    RowDivider()
}

/** Features this app can show for what they are. Those it doesn't know are left out. */
@get:StringRes
private val TdApi.PremiumFeature.title: Int?
    get() = when (this) {
        is TdApi.PremiumFeatureIncreasedLimits -> R.string.premium_feature_limits
        is TdApi.PremiumFeatureIncreasedUploadFileSize -> R.string.premium_feature_uploads
        is TdApi.PremiumFeatureImprovedDownloadSpeed -> R.string.premium_feature_downloads
        is TdApi.PremiumFeatureVoiceRecognition -> R.string.premium_feature_voice
        is TdApi.PremiumFeatureDisabledAds -> R.string.premium_feature_ads
        is TdApi.PremiumFeatureUniqueReactions -> R.string.premium_feature_reactions
        is TdApi.PremiumFeatureUniqueStickers -> R.string.premium_feature_stickers
        is TdApi.PremiumFeatureCustomEmoji -> R.string.premium_feature_emoji
        is TdApi.PremiumFeatureAdvancedChatManagement -> R.string.premium_feature_chats
        is TdApi.PremiumFeatureProfileBadge -> R.string.premium_feature_badge
        is TdApi.PremiumFeatureEmojiStatus -> R.string.premium_feature_status
        is TdApi.PremiumFeatureAnimatedProfilePhoto -> R.string.premium_feature_photo
        is TdApi.PremiumFeatureRealTimeChatTranslation -> R.string.premium_feature_translation
        is TdApi.PremiumFeatureUpgradedStories -> R.string.premium_feature_stories
        is TdApi.PremiumFeatureChatBoost -> R.string.premium_feature_boosts
        is TdApi.PremiumFeatureAccentColor -> R.string.premium_feature_colors
        is TdApi.PremiumFeatureSavedMessagesTags -> R.string.premium_feature_tags
        is TdApi.PremiumFeatureMessagePrivacy -> R.string.premium_feature_privacy
        is TdApi.PremiumFeatureLastSeenTimes -> R.string.premium_feature_last_seen
        is TdApi.PremiumFeatureBusiness -> R.string.premium_feature_business
        is TdApi.PremiumFeatureMessageEffects -> R.string.premium_feature_effects
        is TdApi.PremiumFeatureChecklists -> R.string.premium_feature_checklists
        else -> null
    }

@get:StringRes
private val TdApi.PremiumLimitType.title: Int?
    get() = when (this) {
        is TdApi.PremiumLimitTypeSupergroupCount -> R.string.premium_limit_groups
        is TdApi.PremiumLimitTypePinnedChatCount -> R.string.premium_limit_pinned
        is TdApi.PremiumLimitTypeCreatedPublicChatCount -> R.string.premium_limit_public
        is TdApi.PremiumLimitTypeSavedAnimationCount -> R.string.premium_limit_gifs
        is TdApi.PremiumLimitTypeFavoriteStickerCount -> R.string.premium_limit_stickers
        is TdApi.PremiumLimitTypeChatFolderCount -> R.string.premium_limit_folders
        is TdApi.PremiumLimitTypeChatFolderChosenChatCount -> R.string.premium_limit_folder_chats
        is TdApi.PremiumLimitTypeMessageTextLength -> R.string.premium_limit_message
        is TdApi.PremiumLimitTypeCaptionLength -> R.string.premium_limit_caption
        is TdApi.PremiumLimitTypeBioLength -> R.string.premium_limit_bio
        else -> null
    }
