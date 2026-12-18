package dev.tgclient.crypto

import dev.tgclient.td.TdException

internal class TdDatabaseEncryption(keys: WrappedKeyStore) {
    private val keys = keys

    // Existing DB: no record -> open empty -> durably store Prepared before sending the
    // rekey -> Active only after Ok. If killed with Prepared, try empty first. TDLib's
    // wrong-key response means the binlog switched, so retry with the same prepared key
    // and mark Active when that open succeeds. TDLib stores its independent SQLite cache
    // key in that binlog. A new DB stores Active before creating any TDLib files.
    private var prepared: WrappedKey? = null

    suspend fun open(existing: Boolean, setParameters: suspend (ByteArray) -> Unit): Boolean {
        val record = keys.read()
        if (record?.phase == KeyPhase.Active || record == null && !existing) {
            val (active, key) = record?.let { it to keys.unwrap(it) } ?: keys.create(KeyPhase.Active)
            try {
                openWithKey(key, setParameters)
                return true
            } catch (failure: DatabaseKeyUnavailable) {
                if (record != null) throw failure
                // Safety net: a plain database we did not detect (e.g. a binlog under another name). Never offer
                // a reset for it: open it with the empty key and migrate it like any existing database.
                val fallback = active.copy(phase = KeyPhase.Prepared)
                keys.write(fallback)
                prepared = fallback
                setParameters(ByteArray(0))
                return false
            }
        }

        prepared = record
        try {
            setParameters(ByteArray(0))
            return false
        } catch (failure: TdException) {
            if (!failure.isWrongDatabaseKey()) throw failure
            if (record == null) throw DatabaseKeyUnavailable(failure)
        }

        openWithKey(keys.unwrap(record), setParameters)
        keys.write(record.copy(phase = KeyPhase.Active))
        prepared = null
        return true
    }

    private suspend fun openWithKey(key: ByteArray, setParameters: suspend (ByteArray) -> Unit) {
        try {
            setParameters(key)
        } catch (failure: TdException) {
            if (failure.isWrongDatabaseKey()) throw DatabaseKeyUnavailable(failure)
            throw failure
        } finally {
            key.fill(0)
        }
    }

    suspend fun migrate(changeKey: suspend (ByteArray) -> Unit) {
        val (record, key) = prepared?.let { it to keys.unwrap(it) } ?: keys.create(KeyPhase.Prepared)
        prepared = record
        try {
            changeKey(key)
        } finally {
            key.fill(0)
        }
        keys.write(record.copy(phase = KeyPhase.Active))
        prepared = null
    }
}

private fun TdException.isWrongDatabaseKey() = code == 401 && message == "Wrong database encryption key"
