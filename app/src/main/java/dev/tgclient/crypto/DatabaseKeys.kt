package dev.tgclient.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import dev.tgclient.td.AccountSlot
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.KeyStore
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class DatabaseEncryption { Opening, RestartRequired, Encrypted, MigrationFailed, Unavailable, Demo }

internal class DatabaseKeyUnavailable(cause: Throwable? = null) : IOException("Local database key unavailable", cause)

internal enum class KeyPhase(val marker: Byte) { Prepared(1), Active(2) }

internal data class WrappedKey(val phase: KeyPhase, val encrypted: ByteArray)

internal interface WrappedKeyStore {
    fun read(): WrappedKey?
    fun write(record: WrappedKey)
    fun unwrap(record: WrappedKey): ByteArray
    fun create(phase: KeyPhase): Pair<WrappedKey, ByteArray>
}

internal class KeyEnvelope(context: ByteArray, key: (create: Boolean) -> SecretKey) {
    private val context = context
    private val key = key

    fun wrap(data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(context)
        check(cipher.iv.size == IV_SIZE)
        return cipher.iv + cipher.doFinal(data)
    }

    fun unwrap(data: ByteArray): ByteArray {
        if (data.size != IV_SIZE + KEY_SIZE + TAG_BITS / 8) throw DatabaseKeyUnavailable()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(TAG_BITS, data, 0, IV_SIZE))
            cipher.updateAAD(context)
            return cipher.doFinal(data, IV_SIZE, data.size - IV_SIZE)
        } catch (failure: AEADBadTagException) {
            throw DatabaseKeyUnavailable(failure)
        } catch (failure: KeyPermanentlyInvalidatedException) {
            throw DatabaseKeyUnavailable(failure)
        }
    }

    companion object {
        const val KEY_SIZE = 32
        private const val IV_SIZE = 12
        private const val TAG_BITS = 128
    }
}

internal fun Context.databaseKeys(slot: AccountSlot, purpose: String): WrappedKeyStore {
    val alias = slot.localName("local_database")
    val file = File(noBackupFilesDir, "$alias.$purpose.key")
    val envelope = KeyEnvelope("$alias/$purpose".encodeToByteArray()) { create ->
        wrappingKey(alias, create)
    }
    return object : WrappedKeyStore {
        override fun read(): WrappedKey? {
            if (Files.notExists(file.toPath())) return null
            val bytes = file.readBytes()
            val phase = KeyPhase.entries.firstOrNull { it.marker == bytes.firstOrNull() }
                ?: throw DatabaseKeyUnavailable()
            return WrappedKey(phase, bytes.copyOfRange(1, bytes.size))
        }

        override fun write(record: WrappedKey) {
            val temporary = File(file.path + ".new")
            FileOutputStream(temporary).use {
                it.write(record.phase.marker.toInt())
                it.write(record.encrypted)
                it.fd.sync()
            }
            replaceDatabaseFile(temporary, file)
        }

        override fun unwrap(record: WrappedKey): ByteArray = dev.tgclient.startupTrace("tg:Keystore.unwrap.$purpose") {
            envelope.unwrap(record.encrypted)
        }

        override fun create(phase: KeyPhase): Pair<WrappedKey, ByteArray> {
            val key = ByteArray(KeyEnvelope.KEY_SIZE).also(SecureRandom()::nextBytes)
            try {
                return WrappedKey(phase, envelope.wrap(key)).also(::write) to key
            } catch (failure: Exception) {
                key.fill(0)
                throw failure
            }
        }
    }
}

// TDLib startup and archive IO can need the same alias concurrently on first launch.
@Synchronized
private fun wrappingKey(alias: String, create: Boolean): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val existing = try {
        store.getKey(alias, null) as? SecretKey
    } catch (failure: UnrecoverableKeyException) {
        throw DatabaseKeyUnavailable(failure)
    }
    if (existing != null) return existing
    if (!create) throw DatabaseKeyUnavailable()

    fun generate(strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(false)
                .setIsStrongBoxBacked(strongBox)
                .build()
        )
        return generator.generateKey()
    }

    // TEE, not StrongBox: the key is unwrapped on every start and StrongBox operations cost tens of milliseconds.
    return generate(strongBox = false)
}

internal fun replaceDatabaseFile(source: File, target: File) {
    Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    val directory = Os.open(target.parentFile!!.path, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(directory)
    } finally {
        Os.close(directory)
    }
}

internal fun Context.deleteDatabaseKeys(slot: AccountSlot) {
    val alias = slot.localName("local_database")
    for (purpose in listOf("tdlib", "archive")) {
        Files.deleteIfExists(File(noBackupFilesDir, "$alias.$purpose.key").toPath())
        Files.deleteIfExists(File(noBackupFilesDir, "$alias.$purpose.key.new").toPath())
    }
    try {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    } catch (failure: java.security.GeneralSecurityException) {
        throw IOException("Could not remove database wrapping key", failure)
    }
}
