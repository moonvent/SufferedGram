package dev.tgclient.crypto

import dev.tgclient.td.TdException
import java.io.IOException
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseEncryptionTest {
    @Test
    fun envelopeAuthenticatesTheKeyAndItsSlotAndPurpose() {
        val store = FakeKeys()
        val key = ByteArray(32) { it.toByte() }
        val payload = store.envelope.wrap(key)
        assertArrayEquals(key, store.envelope.unwrap(payload))
        assertFalse(payload.contentEquals(store.envelope.wrap(key)))
        payload[payload.lastIndex] = (payload.last().toInt() xor 1).toByte()
        assertThrows(DatabaseKeyUnavailable::class.java) { store.envelope.unwrap(payload) }
        val other = KeyEnvelope("another slot/archive".encodeToByteArray(), store::wrappingKey)
        assertThrows(DatabaseKeyUnavailable::class.java) { other.unwrap(store.envelope.wrap(key)) }
    }

    @Test
    fun newSlotPersistsKeyBeforeCreatingDatabaseAndReopensWithIt() = runBlocking {
        val store = FakeKeys()
        val db = FakeDatabase()
        assertTrue(TdDatabaseEncryption(store).open(existing = false) { key ->
            assertEquals(KeyPhase.Active, store.record?.phase)
            db.create(key)
        })
        assertTrue(TdDatabaseEncryption(store).open(existing = true, db::open))
        assertEquals(listOf(32, 32), db.openSizes)
    }

    @Test
    fun newSlotReusesPreparedKeyAfterInterruptionBeforeDatabaseCreation() = runBlocking {
        val store = FakeKeys()
        val db = FakeDatabase()
        assertThrows(IOException::class.java) {
            runBlocking { TdDatabaseEncryption(store).open(false) { throw IOException() } }
        }
        val record = store.record!!
        assertEquals(KeyPhase.Active, record.phase)
        assertTrue(TdDatabaseEncryption(store).open(false, db::create))
        assertArrayEquals(record.encrypted, store.record!!.encrypted)
    }

    @Test
    fun undetectedPlainDatabaseFallsBackToEmptyKeyAndMigrates() = runBlocking {
        val store = FakeKeys()
        val db = FakeDatabase()
        val first = TdDatabaseEncryption(store)
        assertFalse(first.open(existing = false, db::open))
        assertEquals(KeyPhase.Prepared, store.record?.phase)
        first.migrate(db::rekey)
        assertEquals(KeyPhase.Active, store.record?.phase)
        assertTrue(TdDatabaseEncryption(store).open(existing = true, db::open))
        assertEquals(listOf(32, 0, 32), db.openSizes)
    }

    @Test
    fun legacyCanRestartBeforePreparingAnyKey() = runBlocking {
        val store = FakeKeys()
        val db = FakeDatabase()
        repeat(2) { assertFalse(TdDatabaseEncryption(store).open(existing = true, db::open)) }
        assertNull(store.record)
        assertEquals(listOf(0, 0), db.openSizes)
    }

    @Test
    fun failedPrepareNeverSendsKeyAndRestartsWithEmptyKey() = runBlocking {
        val store = FakeKeys()
        val db = FakeDatabase()
        val migration = TdDatabaseEncryption(store)
        assertFalse(migration.open(true, db::open))
        store.failWrite = true
        assertThrows(IOException::class.java) {
            runBlocking { migration.migrate { error("Rekey sent before durable prepare") } }
        }
        assertFalse(TdDatabaseEncryption(store).open(true, db::open))
        assertNull(store.record)
    }

    @Test
    fun preparedKeyIsReusedIfRekeyWasNeverSentOrFailedBeforeApplying() = runBlocking {
        val store = FakeKeys()
        val db = FakeDatabase()
        val migration = TdDatabaseEncryption(store)
        assertFalse(migration.open(true, db::open))
        assertThrows(IOException::class.java) {
            runBlocking { migration.migrate { throw IOException() } }
        }
        val prepared = store.record!!
        assertEquals(KeyPhase.Prepared, prepared.phase)
        val restart = TdDatabaseEncryption(store)
        assertFalse(restart.open(true, db::open))
        restart.migrate(db::rekey)
        assertArrayEquals(prepared.encrypted, store.record!!.encrypted)
        assertEquals(KeyPhase.Active, store.record?.phase)
        assertTrue(TdDatabaseEncryption(store).open(true, db::open))
    }

    @Test
    fun crashAfterNativeChangeBeforeAcknowledgementRecoversPreparedKey() = runBlocking {
        val store = FakeKeys()
        val db = FakeDatabase()
        val migration = TdDatabaseEncryption(store)
        assertFalse(migration.open(true, db::open))
        assertThrows(IOException::class.java) {
            runBlocking {
                migration.migrate { key ->
                    db.rekey(key)
                    throw IOException()
                }
            }
        }
        assertEquals(KeyPhase.Prepared, store.record?.phase)
        assertTrue(TdDatabaseEncryption(store).open(true, db::open))
        assertEquals(KeyPhase.Active, store.record?.phase)
        assertEquals(listOf(0, 0, 32), db.openSizes)
    }

    @Test
    fun failedActiveWriteAfterOkRecoversPreparedKey() = runBlocking {
        val store = FakeKeys()
        val db = FakeDatabase()
        val migration = TdDatabaseEncryption(store)
        assertFalse(migration.open(true, db::open))
        assertThrows(IOException::class.java) {
            runBlocking {
                migration.migrate { key ->
                    db.rekey(key)
                    store.failWrite = true
                }
            }
        }
        assertEquals(KeyPhase.Prepared, store.record?.phase)
        store.failWrite = false
        assertTrue(TdDatabaseEncryption(store).open(true, db::open))
        assertEquals(KeyPhase.Active, store.record?.phase)
    }

    @Test
    fun missingWrappingKeyDoesNotTryEmptyForActiveEncryptedDatabase() = runBlocking {
        val store = FakeKeys()
        val db = FakeDatabase()
        assertTrue(TdDatabaseEncryption(store).open(false, db::create))
        store.wrappingKey = null
        assertThrows(DatabaseKeyUnavailable::class.java) {
            runBlocking { TdDatabaseEncryption(store).open(true, db::open) }
        }
        assertEquals(listOf(32), db.openSizes)
        assertEquals(KeyPhase.Active, store.record?.phase)
    }

    @Test
    fun onlyWrongDatabaseKeyTriggersPreparedKeyProbe() = runBlocking {
        val store = FakeKeys()
        store.create(KeyPhase.Prepared)
        val attempts = mutableListOf<Int>()
        assertThrows(TdException::class.java) {
            runBlocking {
                TdDatabaseEncryption(store).open(true) {
                    attempts += it.size
                    throw TdException(400, "File access failed")
                }
            }
        }
        assertEquals(listOf(0), attempts)
        assertEquals(KeyPhase.Prepared, store.record?.phase)
    }

    private class FakeKeys : WrappedKeyStore {
        var record: WrappedKey? = null
        var failWrite = false
        var wrappingKey: SecretKey? = SecretKeySpec(ByteArray(32) { 9 }, "AES")
        fun wrappingKey(create: Boolean): SecretKey =
            wrappingKey ?: if (create) error("Unexpected key replacement") else throw DatabaseKeyUnavailable()
        val envelope = KeyEnvelope("slot/tdlib".encodeToByteArray(), ::wrappingKey)

        override fun read(): WrappedKey? = record
        override fun write(record: WrappedKey) {
            if (failWrite) throw IOException()
            this.record = record
        }
        override fun unwrap(record: WrappedKey): ByteArray = envelope.unwrap(record.encrypted)
        override fun create(phase: KeyPhase): Pair<WrappedKey, ByteArray> {
            val key = ByteArray(32) { 17 }
            return WrappedKey(phase, envelope.wrap(key)).also(::write) to key
        }
    }

    private class FakeDatabase {
        val openSizes = mutableListOf<Int>()
        private var diskKey = ByteArray(0)
        fun create(key: ByteArray) {
            rekey(key)
            open(key)
        }
        fun open(key: ByteArray) {
            openSizes += key.size
            if (!key.contentEquals(diskKey)) throw TdException(401, "Wrong database encryption key")
        }
        fun rekey(key: ByteArray) {
            diskKey = key.copyOf()
        }
    }
}
