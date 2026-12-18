package dev.tgclient.archive

import android.database.sqlite.SQLiteException
import android.os.SystemClock
import android.util.Log
import dev.tgclient.crypto.DatabaseKeyUnavailable
import dev.tgclient.crypto.KeyPhase
import dev.tgclient.crypto.WrappedKeyStore
import dev.tgclient.crypto.replaceDatabaseFile
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase

// A failed open must preserve both the source archive and any encrypted archive.
internal val preserveArchive = DatabaseErrorHandler { _, failure -> throw failure }

internal class ArchiveUnavailable(cause: Throwable? = null) : SQLiteException("Local archive unavailable", cause)

internal class ArchiveEncryption(file: File, keys: WrappedKeyStore, slotId: Int) {
    private val file = file
    private val keys = keys
    private val slotId = slotId

    fun password(): ByteArray {
        val plain = file.hasPlainHeader()
        val record = keys.read()
        if (record == null && !plain && file.exists() &&
            (file.length() > 0 || archiveSidecars(file).any(File::exists))
        ) throw DatabaseKeyUnavailable()
        val random = record?.let(keys::unwrap) ?: keys.create(KeyPhase.Active).second
        // SQLCipher supports a raw key. This key is already uniformly random.
        val password = try {
            "x'${random.toHexString()}'".encodeToByteArray()
        } finally {
            random.fill(0)
        }

        if (plain) {
            val started = SystemClock.elapsedRealtime()
            val sourceBytes = file.length() + File(file.path + "-wal").length()
            try {
                export(password)
                Log.i(
                    "ArchiveCrypto",
                    "Slot $slotId: archive migration verified in ${SystemClock.elapsedRealtime() - started} ms, " +
                        "$sourceBytes -> ${file.length()} bytes"
                )
            } catch (failure: Exception) {
                password.fill(0)
                throw failure
            }
        }
        return password
    }

    private fun export(password: ByteArray) {
        val temporary = File(file.path + ".encrypting")
        deleteArchiveFiles(temporary)
        try {
            // ATTACH inherits the main connection's open flags, which omit CREATE.
            Files.createFile(temporary.toPath())
            val (version, counts) = SQLiteDatabase.openDatabase(
                file.path, null as ByteArray?, null, SQLiteDatabase.OPEN_READWRITE, preserveArchive, null
            ).use { source ->
                // Checkpoint WAL before replacement. Any crash before rename leaves an intact plain DB.
                val mode = source.rawQuery("PRAGMA journal_mode=DELETE", emptyArray<String>()).use {
                    check(it.moveToFirst())
                    it.getString(0)
                }
                check(mode.equals("delete", ignoreCase = true)) { "Could not checkpoint the old archive" }
                val version = source.version
                val counts = source.tableCounts()
                source.execSQL(
                    "ATTACH DATABASE ? AS encrypted KEY ?",
                    arrayOf(temporary.path, password)
                )
                source.rawQuery("SELECT sqlcipher_export('encrypted')", emptyArray<String>()).use {
                    check(it.moveToFirst())
                }
                source.execSQL("PRAGMA encrypted.user_version = $version")
                source.execSQL("DETACH DATABASE encrypted")
                version to counts
            }

            val exportedCounts = SQLiteDatabase.openDatabase(
                temporary.path, password, null, SQLiteDatabase.OPEN_READONLY, preserveArchive, null
            ).use { candidate ->
                check(temporary.length() > 0 && !temporary.hasPlainHeader()) { "Archive export is not encrypted" }
                check(candidate.version == version) { "Archive schema version changed during export" }
                candidate.tableCounts()
            }
            publishVerifiedArchive(counts, exportedCounts) {
                FileOutputStream(temporary, true).use { it.fd.sync() }
                // The old journal was checkpointed. Stale sidecars must never accompany the
                // encrypted file if the process dies immediately after rename.
                deleteArchiveSidecars(file)
                replaceDatabaseFile(temporary, file)
            }
        } finally {
            deleteArchiveFiles(temporary)
        }
    }

    private fun SQLiteDatabase.tableCounts(): Map<String, Long> {
        val tables = rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT GLOB 'sqlite_*' ORDER BY name",
            emptyArray<String>()
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        return tables.associateWith { name ->
            val quoted = name.replace("\"", "\"\"")
            rawQuery("SELECT count(*) FROM \"$quoted\"", emptyArray<String>()).use {
                check(it.moveToFirst())
                it.getLong(0)
            }
        }
    }
}

internal fun publishVerifiedArchive(source: Map<String, Long>, candidate: Map<String, Long>, publish: () -> Unit) {
    if (source != candidate) throw IOException("Archive table counts differ after export")
    publish()
}

internal fun File.hasPlainHeader(): Boolean {
    if (!exists()) return false
    val header = "SQLite format 3\u0000".encodeToByteArray()
    val actual = ByteArray(header.size)
    return try {
        DataInputStream(inputStream()).use { it.readFully(actual) }
        actual.contentEquals(header)
    } catch (_: EOFException) {
        false
    }
}

internal fun deleteArchiveFiles(file: File) {
    deleteArchiveSidecars(file)
    Files.deleteIfExists(file.toPath())
}

private fun deleteArchiveSidecars(file: File) {
    for (sidecar in archiveSidecars(file)) Files.deleteIfExists(sidecar.toPath())
}

private fun archiveSidecars(file: File) = listOf("-wal", "-shm", "-journal").map { File(file.path + it) }
