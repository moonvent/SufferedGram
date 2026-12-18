package dev.tgclient.accounts

import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdEnvironment
import dev.tgclient.td.normalizePhoneNumber

internal const val ACCOUNT_LIMIT = 8

internal enum class AccountStatus {
    Legacy, Login, Ready, Removing, Resetting;

    val cleaningUp get() = this == Removing || this == Resetting
}

internal data class AccountEntry(
    val slot: AccountSlot,
    val status: AccountStatus,
    val title: String = "",
    val phone: String = "",
    val avatarId: Int = 0,
    val firstName: String = ""
)

internal data class AccountRegistry(
    val entries: List<AccountEntry>,
    val activeId: Int,
    val nextId: Int = AccountSlot.FirstNewId,
    val returnId: Int? = null
) {
    fun entry(id: Int) = entries.firstOrNull { it.slot.id == id }

    fun headerAccount(id: Int): AccountEntry? {
        if (id != activeId || entries.count { it.status == AccountStatus.Ready } < 2) return null
        return entry(id)?.takeIf { it.status == AccountStatus.Ready }
    }

    fun duplicate(slot: AccountSlot, phone: String): AccountEntry? {
        val digits = normalizePhoneNumber(phone)
        return entries.firstOrNull {
            digits.isNotEmpty() && it.slot.id != slot.id && it.slot.environment == slot.environment &&
                it.status == AccountStatus.Ready && normalizePhoneNumber(it.phone) == digits
        }
    }

    fun update(entry: AccountEntry) = copy(entries = entries.map { if (it.slot.id == entry.slot.id) entry else it })

    fun addLogin(): AccountRegistry {
        val slot = AccountSlot(nextId, TdEnvironment.Production)
        return copy(
            entries = entries + AccountEntry(slot, AccountStatus.Login),
            activeId = nextId,
            nextId = nextId + 1,
            returnId = activeId.takeIf { entry(it)?.status == AccountStatus.Ready }
        )
    }

    fun enterDemo(loginId: Int, keepLogin: Boolean): AccountRegistry {
        val login = entry(loginId) ?: return this
        if (activeId != loginId || (login.status != AccountStatus.Login && login.status != AccountStatus.Legacy)) return this
        val existing = entries.firstOrNull { it.slot.environment == TdEnvironment.Demo }
        val remaining = if (keepLogin) update(login.copy(status = AccountStatus.Login)).entries
            else entries.filterNot { it.slot.id == loginId }
        if (existing != null) {
            if (existing.status.cleaningUp) return this
            return copy(entries = remaining, activeId = existing.slot.id, returnId = null)
        }
        val slot = AccountSlot(nextId, TdEnvironment.Demo)
        val demo = AccountEntry(slot, AccountStatus.Ready)
        return copy(
            entries = remaining + demo,
            activeId = nextId, nextId = nextId + 1
        )
    }

    fun remove(id: Int, signInAgain: Boolean = false): AccountRegistry {
        val remaining = entries.filter { it.slot.id != id }
        val fallback = remaining.firstOrNull { it.slot.id == returnId && it.status == AccountStatus.Ready }
            ?: remaining.firstOrNull { it.status == AccountStatus.Ready }
            ?: remaining.firstOrNull { !it.status.cleaningUp }
        val result = copy(
            entries = remaining,
            activeId = if (activeId == id) fallback?.slot?.id ?: -1 else activeId,
            returnId = returnId.takeUnless { id == activeId || it == id }
        )
        return if (result.activeId == -1 || signInAgain && activeId == id) result.addLogin() else result
    }

    fun encode(): Map<String, String> = buildMap {
        val accounts = this@AccountRegistry.entries
        put("order", accounts.joinToString(",") { it.slot.id.toString() })
        put("active", activeId.toString())
        put("next", nextId.toString())
        returnId?.let { put("return", it.toString()) }
        for (entry in accounts) {
            val prefix = "slot.${entry.slot.id}."
            put(prefix + "environment", entry.slot.environment.key)
            put(prefix + "status", entry.status.name)
            put(prefix + "title", entry.title)
            put(prefix + "phone", entry.phone)
            put(prefix + "avatar", entry.avatarId.toString())
            put(prefix + "firstName", entry.firstName)
        }
    }

    companion object {
        fun read(values: Map<String, *>): AccountRegistry? {
            val order = values["order"] as? String ?: return null
            val entries = order.split(',').mapNotNull { it.toIntOrNull() }.map { id ->
                val prefix = "slot.$id."
                AccountEntry(
                    AccountSlot(id, TdEnvironment.fromKey(values[prefix + "environment"] as? String)),
                    AccountStatus.valueOf(values[prefix + "status"] as String),
                    (values[prefix + "title"] as? String).orEmpty(),
                    (values[prefix + "phone"] as? String).orEmpty(),
                    (values[prefix + "avatar"] as? String)?.toIntOrNull() ?: 0,
                    (values[prefix + "firstName"] as? String).orEmpty()
                )
            }
            return AccountRegistry(
                entries, (values.getValue("active") as String).toInt(),
                (values.getValue("next") as String).toInt(), (values["return"] as? String)?.toIntOrNull()
            )
        }

        fun migrate(legacy: Map<String, *>, hasDatabase: (AccountSlot) -> Boolean): AccountRegistry {
            val selected = if (TdEnvironment.fromKey(legacy["tdEnvironment"] as? String) == TdEnvironment.Test) {
                AccountSlot.LegacyTest
            } else AccountSlot.Production
            val entries = listOf(AccountSlot.Production, AccountSlot.LegacyTest).mapNotNull { slot ->
                val cleanup = legacy[slot.localName("deleted_account_cleanup")] == true
                if (cleanup || slot == selected || hasDatabase(slot)) {
                    AccountEntry(slot, if (cleanup) AccountStatus.Removing else AccountStatus.Legacy)
                } else null
            }
            return AccountRegistry(entries, selected.id)
        }
    }
}
