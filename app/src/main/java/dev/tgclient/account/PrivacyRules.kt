package dev.tgclient.account

import org.drinkless.tdlib.TdApi

internal enum class PrivacyAudience { Everyone, Contacts, Nobody }

/**
 * Who a privacy setting lets in: an [audience] with exceptions. The server applies the first rule that fits a person.
 * [allowed] and [restricted] hold IDs of people (positive) and groups (negative).
 */
internal data class PrivacyRules(
    val audience: PrivacyAudience,
    val allowed: List<Long> = emptyList(),
    val restricted: List<Long> = emptyList(),
    val premium: Boolean = false,
    /** True lets bots in, false keeps them out, null says nothing about them. */
    val bots: Boolean? = null
) {
    /** Exceptions that repeat the audience are dropped: nobody has to be let in where everybody is. */
    fun with(audience: PrivacyAudience) = copy(
        audience = audience,
        allowed = if (audience == PrivacyAudience.Everyone) emptyList() else allowed,
        restricted = if (audience == PrivacyAudience.Nobody) emptyList() else restricted,
        premium = premium && audience != PrivacyAudience.Everyone
    )

    fun allowing(ids: List<Long>) = copy(allowed = ids.distinct(), restricted = restricted - ids.toSet())
    fun restricting(ids: List<Long>) = copy(restricted = ids.distinct(), allowed = allowed - ids.toSet())

    /** People come before groups, so that an exception for a person wins over one for a group they are in. */
    fun toTd(): TdApi.UserPrivacySettingRules = TdApi.UserPrivacySettingRules(buildList<TdApi.UserPrivacySettingRule> {
        val (allowedUsers, allowedChats) = allowed.partition { it > 0 }
        val (restrictedUsers, restrictedChats) = restricted.partition { it > 0 }
        if (allowedUsers.isNotEmpty()) add(TdApi.UserPrivacySettingRuleAllowUsers(allowedUsers.toLongArray()))
        if (restrictedUsers.isNotEmpty()) add(TdApi.UserPrivacySettingRuleRestrictUsers(restrictedUsers.toLongArray()))
        if (allowedChats.isNotEmpty()) add(TdApi.UserPrivacySettingRuleAllowChatMembers(allowedChats.toLongArray()))
        if (restrictedChats.isNotEmpty()) add(TdApi.UserPrivacySettingRuleRestrictChatMembers(restrictedChats.toLongArray()))
        if (premium) add(TdApi.UserPrivacySettingRuleAllowPremiumUsers())
        if (bots != null) add(if (bots) TdApi.UserPrivacySettingRuleAllowBots() else TdApi.UserPrivacySettingRuleRestrictBots())
        if (audience == PrivacyAudience.Contacts) add(TdApi.UserPrivacySettingRuleAllowContacts())
        add(if (audience == PrivacyAudience.Everyone) TdApi.UserPrivacySettingRuleAllowAll() else TdApi.UserPrivacySettingRuleRestrictAll())
    }.toTypedArray())

    companion object {
        fun from(rules: TdApi.UserPrivacySettingRules): PrivacyRules {
            val list = rules.rules
            return PrivacyRules(
                audience = when {
                    list.any { it is TdApi.UserPrivacySettingRuleAllowAll } -> PrivacyAudience.Everyone
                    list.any { it is TdApi.UserPrivacySettingRuleAllowContacts } -> PrivacyAudience.Contacts
                    else -> PrivacyAudience.Nobody
                },
                allowed = list.flatMap {
                    when (it) {
                        is TdApi.UserPrivacySettingRuleAllowUsers -> it.userIds.toList()
                        is TdApi.UserPrivacySettingRuleAllowChatMembers -> it.chatIds.toList()
                        else -> emptyList()
                    }
                },
                restricted = list.flatMap {
                    when (it) {
                        is TdApi.UserPrivacySettingRuleRestrictUsers -> it.userIds.toList()
                        is TdApi.UserPrivacySettingRuleRestrictChatMembers -> it.chatIds.toList()
                        else -> emptyList()
                    }
                },
                premium = list.any { it is TdApi.UserPrivacySettingRuleAllowPremiumUsers },
                bots = when {
                    list.any { it is TdApi.UserPrivacySettingRuleAllowBots } -> true
                    list.any { it is TdApi.UserPrivacySettingRuleRestrictBots } -> false
                    else -> null
                }
            )
        }
    }
}
