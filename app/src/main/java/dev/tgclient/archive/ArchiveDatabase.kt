package dev.tgclient.archive

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

private const val snapshotColumns =
    "chat_id, message_id, sender_id, sender_is_user, date, edit_date, content_at, outgoing, channel, can_copy, signature, content, deleted_at"

private const val activityLimit = 5

internal class ArchiveDatabase(context: Context) : SQLiteOpenHelper(context, "archive.db", null, 3) {
    private val snapshotSchema = """
        chat_id INTEGER NOT NULL, message_id INTEGER NOT NULL, sender_id INTEGER NOT NULL,
        sender_is_user INTEGER NOT NULL, date INTEGER NOT NULL, edit_date INTEGER NOT NULL,
        content_at INTEGER NOT NULL, outgoing INTEGER NOT NULL, channel INTEGER NOT NULL,
        can_copy INTEGER NOT NULL, signature TEXT NOT NULL, content BLOB NOT NULL,
        deleted_at INTEGER NOT NULL
    """.trimIndent()

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE messages ($snapshotSchema, PRIMARY KEY (chat_id, message_id)) WITHOUT ROWID")
        db.execSQL("CREATE INDEX deleted_messages ON messages(chat_id, message_id) WHERE deleted_at > 0")
        db.execSQL("CREATE TABLE versions (sequence INTEGER PRIMARY KEY, $snapshotSchema)")
        db.execSQL("CREATE INDEX message_versions ON versions(chat_id, message_id, sequence)")
        db.execSQL("""
            CREATE TABLE activity (
                user_id INTEGER NOT NULL, time INTEGER NOT NULL, kind TEXT NOT NULL,
                PRIMARY KEY (user_id, time, kind)
            ) WITHOUT ROWID
        """.trimIndent())
        createDownloadTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..2 && newVersion == 3) { "Missing archive migration from $oldVersion to $newVersion" }
        if (oldVersion == 1) createDownloadTable(db)
        db.execSQL("""
            DELETE FROM activity WHERE (user_id, time, kind) IN (
                SELECT user_id, time, kind FROM (
                    SELECT user_id, time, kind,
                        row_number() OVER (PARTITION BY user_id ORDER BY time DESC, kind DESC) AS position
                    FROM activity
                ) WHERE position > $activityLimit
            )
        """.trimIndent())
    }

    private fun createDownloadTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE downloaded_files (remote_id TEXT PRIMARY KEY, path TEXT NOT NULL) WITHOUT ROWID")
    }

    fun rememberDownload(remoteId: String, path: String) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO downloaded_files(remote_id, path) VALUES (?, ?)", arrayOf(remoteId, path)
        )
    }

    fun downloadedPath(remoteId: String): String? =
        readableDatabase.rawQuery("SELECT path FROM downloaded_files WHERE remote_id = ?", arrayOf(remoteId)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun messages(chatId: Long, first: Long, last: Long): List<ArchivedMessage> = readableDatabase.rawQuery(
        "SELECT $snapshotColumns FROM messages WHERE chat_id = ? AND message_id BETWEEN ? AND ? AND deleted_at > 0 ORDER BY message_id",
        arrayOf(chatId.toString(), first.toString(), last.toString())
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.snapshot()) } }

    fun current(chatId: Long, id: Long): ArchivedMessage? = readableDatabase.rawQuery(
        "SELECT $snapshotColumns FROM messages WHERE chat_id = ? AND message_id = ?", key(chatId, id)
    ).use { if (it.moveToFirst()) it.snapshot() else null }

    fun versions(chatId: Long, id: Long): List<ArchivedMessage> = readableDatabase.rawQuery(
        """
        SELECT $snapshotColumns FROM (
            SELECT $snapshotColumns, sequence FROM versions WHERE chat_id = ? AND message_id = ?
            UNION ALL
            SELECT $snapshotColumns, NULL AS sequence FROM messages WHERE chat_id = ? AND message_id = ?
        ) ORDER BY sequence IS NULL, sequence
        """.trimIndent(), key(chatId, id) + key(chatId, id)
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.snapshot()) } }

    fun save(message: ArchivedMessage) {
        writableDatabase.replaceOrThrow("messages", null, ContentValues().apply {
            put("chat_id", message.chatId)
            put("message_id", message.id)
            put("sender_id", message.senderId)
            put("sender_is_user", message.senderIsUser)
            put("date", message.date)
            put("edit_date", message.editDate)
            put("content_at", message.contentAt)
            put("outgoing", message.outgoing)
            put("channel", message.channel)
            put("can_copy", message.canCopy)
            put("signature", message.signature)
            put("content", ArchiveCodec.encode(message.content))
            put("deleted_at", message.deletedAt)
        })
    }

    fun saveVersion(chatId: Long, id: Long) {
        writableDatabase.execSQL(
            "INSERT INTO versions ($snapshotColumns) SELECT $snapshotColumns FROM messages WHERE chat_id = ? AND message_id = ?",
            arrayOf(chatId, id)
        )
    }

    fun versionMedia(chatId: Long, id: Long): List<Pair<Long, ArchiveContent>> = writableDatabase.rawQuery(
        "SELECT sequence, content FROM versions WHERE chat_id = ? AND message_id = ?", key(chatId, id)
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val content = ArchiveCodec.decode(cursor.getBlob(1))
                if (content.media != null) add(cursor.getLong(0) to content)
            }
        }
    }

    fun updateVersionMedia(sequence: Long, content: ArchiveContent) {
        writableDatabase.execSQL(
            "UPDATE versions SET content = ? WHERE sequence = ?", arrayOf<Any>(ArchiveCodec.encode(content), sequence)
        )
    }

    fun setEditDate(chatId: Long, id: Long, date: Int) {
        writableDatabase.execSQL(
            "UPDATE messages SET edit_date = ? WHERE chat_id = ? AND message_id = ? AND deleted_at = 0 AND edit_date < ?",
            arrayOf<Any>(date, chatId, id, date)
        )
    }

    fun replaceId(chatId: Long, oldId: Long, id: Long) {
        if (oldId == id) return
        writableDatabase.delete("messages", "chat_id = ? AND message_id = ?", key(chatId, oldId))
        writableDatabase.execSQL(
            "UPDATE versions SET message_id = ? WHERE chat_id = ? AND message_id = ?", arrayOf(id, chatId, oldId)
        )
    }

    fun activity(userId: Long): List<ObservedEvent> = readableDatabase.rawQuery(
        "SELECT time, kind FROM activity WHERE user_id = ? ORDER BY time DESC, kind DESC LIMIT $activityLimit",
        arrayOf(userId.toString())
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(ObservedEvent(cursor.getInt(0), ActivityKind.valueOf(cursor.getString(1)))) }
    }

    fun addActivity(userId: Long, event: ObservedEvent): Boolean {
        val db = writableDatabase
        if (event.kind.isAction && db.rawQuery(
                "SELECT 1 FROM activity WHERE user_id = ? AND kind = ? AND time BETWEEN ? AND ? LIMIT 1",
                arrayOf(userId.toString(), event.kind.name, (event.time - 5).toString(), event.time.toString())
            ).use(Cursor::moveToFirst)
        ) return false
        db.execSQL(
            "INSERT OR IGNORE INTO activity(user_id, time, kind) VALUES (?, ?, ?)",
            arrayOf<Any>(userId, event.time, event.kind.name)
        )
        db.execSQL(
            """
            DELETE FROM activity WHERE user_id = ? AND (time, kind) IN (
                SELECT time, kind FROM activity WHERE user_id = ? ORDER BY time DESC, kind DESC LIMIT -1 OFFSET $activityLimit
            )
            """.trimIndent(), arrayOf(userId, userId)
        )
        return true
    }

    private fun key(chatId: Long, id: Long) = arrayOf(chatId.toString(), id.toString())

    private fun Cursor.snapshot() = ArchivedMessage(
        getLong(0), getLong(1), getLong(2), getInt(3) != 0, getInt(4), getInt(5), getInt(6),
        getInt(7) != 0, getInt(8) != 0, getInt(9) != 0, getString(10), ArchiveCodec.decode(getBlob(11)),
        getInt(12)
    )
}

internal data class ObservedEvent(val time: Int, val kind: ActivityKind)

internal enum class ActivityKind(val isAction: Boolean = false) {
    Online, Offline, Message, Read, Typing(true), RecordingVoice(true), RecordingVideo(true),
    SendingVoice(true), SendingVideo(true), SendingPhoto(true), SendingFile(true), ChoosingSticker(true),
    ChoosingLocation(true), ChoosingContact(true), PlayingGame(true), WatchingAnimations(true)
}
