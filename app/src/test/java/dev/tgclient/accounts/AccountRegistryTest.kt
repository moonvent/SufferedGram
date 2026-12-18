package dev.tgclient.accounts

import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountRegistryTest {
    private val production = AccountEntry(AccountSlot.Production, AccountStatus.Ready, "Owner", "1234567890", 37)
    private val test = AccountEntry(AccountSlot.LegacyTest, AccountStatus.Ready, "Reviewer", "9996612345", 37)

    @Test
    fun legacyAccountNamesRemainUnchanged() {
        for (name in listOf("td", "archive", "archive_media", "recordings", "media_playback", "chat_folders")) {
            assertEquals(name, AccountSlot.Production.localName(name))
            assertEquals("${name}_test", AccountSlot.LegacyTest.localName(name))
        }
        assertEquals("td_files", AccountSlot.Production.localName("td_files"))
        assertEquals("td_test_files", AccountSlot.LegacyTest.localName("td_files"))
        assertEquals("archive_a3", AccountSlot(3, TdEnvironment.Production).localName("archive"))
        assertEquals("archive_a3_test", AccountSlot(3, TdEnvironment.Test).localName("archive"))
    }

    @Test
    fun registryRoundTripsOrderActiveSlotAndCachedDetails() {
        val registry = AccountRegistry(
            listOf(test, production.copy(title = "Name, with punctuation\nand a newline", firstName = "Two Words")), 0, 9
        )
            .addLogin()
        assertEquals(registry, AccountRegistry.read(registry.encode()))
        val oldValues = registry.encode().filterKeys { !it.endsWith(".firstName") }
        assertEquals("", AccountRegistry.read(oldValues)?.entry(production.slot.id)?.firstName)
        assertNull(AccountRegistry.read(emptyMap<String, String>()))
    }

    @Test
    fun headerShowsOnlyTheActiveAccountWhenAtLeastTwoAreSignedIn() {
        val single = AccountRegistry(listOf(production), production.slot.id)
        assertNull(single.headerAccount(production.slot.id))
        for (status in listOf(AccountStatus.Legacy, AccountStatus.Login, AccountStatus.Removing)) {
            val pending = single.copy(entries = listOf(production, test.copy(status = status)))
            assertNull(pending.headerAccount(production.slot.id))
        }

        val multiple = single.copy(entries = listOf(production, test))
        assertEquals(production, multiple.headerAccount(production.slot.id))
        assertNull(multiple.headerAccount(test.slot.id))
        assertEquals(test, multiple.copy(activeId = test.slot.id).headerAccount(test.slot.id))
    }

    @Test
    fun migrationPreservesSelectedEnvironmentAndFindsTheOtherExistingSession() {
        val registry = AccountRegistry.migrate(mapOf("tdEnvironment" to "test")) { it == AccountSlot.Production }
        assertEquals(1, registry.activeId)
        assertEquals(
            listOf(production.slot, test.slot),
            registry.entries.map(AccountEntry::slot)
        )
        assertEquals(listOf(AccountStatus.Legacy, AccountStatus.Legacy), registry.entries.map(AccountEntry::status))
        val fresh = AccountRegistry.migrate(emptyMap<String, String>()) { false }
        assertEquals(listOf(production.slot), fresh.entries.map(AccountEntry::slot))
        assertEquals(0, fresh.activeId)
    }

    @Test
    fun migrationResumesAnyPendingLegacyDeletion() {
        val registry = AccountRegistry.migrate(
            mapOf("tdEnvironment" to "production", "deleted_account_cleanup_test" to true)
        ) { false }
        assertEquals(AccountStatus.Removing, registry.entry(1)?.status)
        assertEquals(AccountStatus.Legacy, registry.entry(0)?.status)
    }

    @Test
    fun duplicatesUseNormalizedPhoneAndEnvironmentAndIgnoreIncompleteSlots() {
        val registry = AccountRegistry(listOf(production, test), 0).addLogin()
        val new = registry.entry(registry.activeId)!!.slot
        assertEquals(production, registry.duplicate(new, "+123 456-7890"))
        assertEquals(test, registry.duplicate(new.copy(environment = TdEnvironment.Test), test.phone))
        assertNull(registry.duplicate(new, test.phone))
        assertNull(registry.duplicate(production.slot, production.phone))
        assertNull(registry.update(production.copy(status = AccountStatus.Removing)).duplicate(new, production.phone))
        assertNull(registry.duplicate(new, ""))
    }

    @Test
    fun cancellingReturnsToPreviousAccountAndNeverReusesAnId() {
        val registry = AccountRegistry(listOf(test, production), 0).addLogin()
        val cancelled = registry.remove(registry.activeId)
        assertEquals(listOf(test, production), cancelled.entries)
        assertEquals(0, cancelled.activeId)
        assertNull(cancelled.returnId)
        assertEquals(3, cancelled.addLogin().activeId)
    }

    @Test
    fun removalFallsBackToAReadyAccountOrCreatesAnEmptySlot() {
        val registry = AccountRegistry(listOf(production, test), 0)
        assertEquals(listOf(production), registry.remove(1).entries)
        val activeRemoved = registry.remove(0)
        assertEquals(1, activeRemoved.activeId)
        val lastRemoved = activeRemoved.remove(1)
        assertEquals(2, lastRemoved.activeId)
        assertEquals(listOf(AccountEntry(AccountSlot(2, TdEnvironment.Production), AccountStatus.Login)), lastRemoved.entries)
    }

    @Test
    fun keyLossRecoveryKeepsOtherAccountsAndOpensFreshSignIn() {
        val registry = AccountRegistry(listOf(production.copy(status = AccountStatus.Resetting), test), 0)
        val restored = AccountRegistry.read(registry.encode())!!
        assertEquals(registry, restored)
        val reset = restored.remove(0, signInAgain = true)
        assertNull(reset.entry(0))
        assertEquals(test, reset.entry(1))
        assertEquals(2, reset.activeId)
        assertEquals(AccountStatus.Login, reset.entry(reset.activeId)?.status)
        assertEquals(test.slot.id, reset.returnId)
    }

    @Test
    fun demoUsesOneIsolatedSlotAndRemovalReturnsToTheOtherAccount() {
        val initial = AccountRegistry(listOf(production, test), test.slot.id)
        val login = initial.addLogin()
        val opened = login.enterDemo(login.activeId, keepLogin = false)
        val demo = opened.entry(opened.activeId)!!
        assertEquals(TdEnvironment.Demo, demo.slot.environment)
        assertEquals(initial.entries + demo, opened.entries)
        assertEquals(opened, AccountRegistry.read(opened.encode()))
        assertEquals(initial.entries, opened.remove(demo.slot.id).entries)
        assertEquals(test.slot.id, opened.remove(demo.slot.id).activeId)

        val again = opened.copy(activeId = production.slot.id).addLogin()
        val reused = again.enterDemo(again.activeId, keepLogin = true)
        assertEquals(demo.slot.id, reused.activeId)
        assertEquals(listOf(demo), reused.entries.filter { it.slot.environment == TdEnvironment.Demo })
        assertEquals(again.entry(again.activeId), reused.entry(again.activeId))
    }
}
