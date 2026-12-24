package dev.tgclient.account

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyRulesTest {
    @Test
    fun rulesSurviveARoundTrip() {
        for (audience in PrivacyAudience.entries) for (bots in listOf(null, true, false)) {
            val rules = PrivacyRules(audience, listOf(2, -5), listOf(3, -6), premium = true, bots = bots)
            assertEquals(rules, PrivacyRules.from(rules.toTd()))
        }
    }

    @Test
    fun exceptionsComeBeforeTheAudienceAndPeopleBeforeGroups() {
        val rules = PrivacyRules(PrivacyAudience.Contacts, listOf(-5, 2), listOf(3, -6)).toTd().rules
        assertEquals(
            listOf(
                TdApi.UserPrivacySettingRuleAllowUsers::class, TdApi.UserPrivacySettingRuleRestrictUsers::class,
                TdApi.UserPrivacySettingRuleAllowChatMembers::class, TdApi.UserPrivacySettingRuleRestrictChatMembers::class,
                TdApi.UserPrivacySettingRuleAllowContacts::class, TdApi.UserPrivacySettingRuleRestrictAll::class
            ),
            rules.map { it::class }
        )
    }

    @Test
    fun anExceptionIsOnOneSideOnly() {
        val rules = PrivacyRules(PrivacyAudience.Contacts, allowed = listOf(2, 3), restricted = listOf(4))
        assertEquals(PrivacyRules(PrivacyAudience.Contacts, listOf(2), listOf(3)), rules.restricting(listOf(3, 3)))
        assertEquals(PrivacyRules(PrivacyAudience.Contacts, listOf(4), emptyList()), rules.allowing(listOf(4)))
    }

    @Test
    fun exceptionsThatRepeatTheAudienceAreDropped() {
        val rules = PrivacyRules(PrivacyAudience.Contacts, listOf(2), listOf(3), premium = true)
        assertEquals(PrivacyRules(PrivacyAudience.Everyone, emptyList(), listOf(3)), rules.with(PrivacyAudience.Everyone))
        assertEquals(PrivacyRules(PrivacyAudience.Nobody, listOf(2), emptyList(), premium = true), rules.with(PrivacyAudience.Nobody))
    }

    @Test
    fun missingRulesLetNobodyIn() {
        assertEquals(PrivacyAudience.Nobody, PrivacyRules.from(TdApi.UserPrivacySettingRules(emptyArray())).audience)
        assertTrue(PrivacyRules(PrivacyAudience.Nobody).toTd().rules.single() is TdApi.UserPrivacySettingRuleRestrictAll)
    }
}
