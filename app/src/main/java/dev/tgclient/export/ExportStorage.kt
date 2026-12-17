package dev.tgclient.export

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import android.net.Uri
import android.provider.MediaStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.OutputStream

// Keep the full history off the heap. The spool is private and is discarded after each export.
internal class ExportSpool(file: File) : AutoCloseable {
    private val db = SQLiteDatabase.openOrCreateDatabase(file, null).apply {
        execSQL("PRAGMA synchronous = OFF")
        rawQuery("PRAGMA journal_mode = MEMORY", null).use { it.moveToFirst() }
        execSQL("""
            CREATE TABLE export (
                id INTEGER NOT NULL, revision INTEGER NOT NULL, date INTEGER NOT NULL,
                message BLOB NOT NULL, PRIMARY KEY (id, revision)
            ) WITHOUT ROWID
        """.trimIndent())
        execSQL("CREATE INDEX export_date ON export(date, id, revision)")
    }

    fun put(id: Long, date: Int, message: ExportMessage, revision: Int = Int.MAX_VALUE) {
        val bytes = ByteArrayOutputStream()
        ObjectOutputStream(bytes).use { it.writeObject(message) }
        db.execSQL("INSERT OR REPLACE INTO export VALUES (?, ?, ?, ?)", arrayOf<Any>(id, revision, date, bytes.toByteArray()))
    }

    fun <T> read(block: (Sequence<ExportMessage>) -> T): T =
        db.rawQuery("SELECT message FROM export ORDER BY date, id, revision", null).use { cursor ->
            block(sequence {
                while (cursor.moveToNext()) {
                    yield(ObjectInputStream(ByteArrayInputStream(cursor.getBlob(0))).use {
                        it.readObject() as ExportMessage
                    })
                }
            })
        }

    override fun close() = db.close()
}

internal class ExportStorage(context: Context, private val folder: String) {
    private val resolver = context.contentResolver
    private val entries = mutableListOf<Uri>()
    private val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    fun write(name: String, mime: String, subfolder: String = "", write: (OutputStream) -> Unit): Uri {
        val info = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (subfolder.isEmpty()) folder else "$folder/$subfolder")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, info) ?: throw IOException("Could not create export file")
        entries.add(uri)
        resolver.openOutputStream(uri, "wt")?.use(write) ?: throw IOException("Could not write export file")
        return uri
    }

    fun publish(checkCancelled: () -> Unit) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        for (entry in entries) {
            checkCancelled()
            if (resolver.update(entry, values, null, null) <= 0) throw IOException("Could not publish export file")
        }
    }

    fun remove() {
        for (entry in entries.asReversed()) {
            try {
                resolver.delete(entry, null, null)
            } catch (failure: RuntimeException) {
                Log.w("ChatExport", "Could not remove partial export", failure)
            }
        }
    }
}

internal fun exportFolderName(title: String, fallback: String): String {
    val invalid = "/\\:*?\"<>|"
    // Leave room for the dates and stay within the filesystem's byte limit.
    return title.map { if (it in invalid || it.isISOControl()) '_' else it }.joinToString("")
        .take(55).trim(' ', '.').ifBlank { fallback }
}
