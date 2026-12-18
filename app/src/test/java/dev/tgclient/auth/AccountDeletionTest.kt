package dev.tgclient.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountDeletionTest {
    @Test
    fun confirmationRequiresTheCompleteWordIgnoringCase() {
        listOf("DELETE", "delete", "DeLeTe").forEach { assertTrue(it, isAccountDeletionConfirmed(it)) }
        listOf("", "DELET", "DELETE!", " DELETE", "DELETE\n", "DELETE ACCOUNT").forEach {
            assertFalse(it, isAccountDeletionConfirmed(it))
        }
    }

    @Test
    fun passwordErrorsRequestThePassword() {
        listOf(
            "PASSWORD_HASH_INVALID", "PASSWORD_MISSING", "PASSWORD_REQUIRED", "SESSION_PASSWORD_NEEDED",
            "SRP_PASSWORD_CHANGED", "Bad Request: PASSWORD_HASH_INVALID"
        ).forEach { assertEquals(it, AccountDeletionFailure.Password, accountDeletionFailure(it)) }
    }

    @Test
    fun scheduledDeletionIsDistinctFromARecentSessionOrPassword() {
        assertEquals(AccountDeletionFailure.Scheduled, accountDeletionFailure("2FA_CONFIRM_WAIT_604800"))
        listOf("SESSION_TOO_FRESH", "SESSION_TOO_FRESH_3600", "PASSWORD_TOO_FRESH", "PASSWORD_TOO_FRESH_3600").forEach {
            assertEquals(it, AccountDeletionFailure.TooRecent, accountDeletionFailure(it))
        }
    }

    @Test
    fun otherErrorsKeepTheOriginalServerResponse() {
        listOf("", "FLOOD_WAIT_30", "SESSION_REVOKED", "PASSWORD_HASH_INVALIDATED", "Please try again tomorrow").forEach {
            assertEquals(it, AccountDeletionFailure.Other, accountDeletionFailure(it))
        }
    }
}
