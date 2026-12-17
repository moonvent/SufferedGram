package dev.tgclient.archive

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

private const val snapshotColumns =
    "chat_id, message_id, sender_id, sender_is_user, date, edit_date, content_at, outgoing, channel, can_copy, signature, content, deleted_at"

private const val activityLimit = 5

internal class ArchiveDatabase(context: Context) : SQLiteOpenHelper(context, "archive.db", null, 4) {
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
        createMediaTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..3 && newVersion == 4) { "Missing archive migration from $oldVersion to $newVersion" }
        if (oldVersion < 3) db.execSQL("""
            DELETE FROM activity WHERE (user_id, time, kind) IN (
                SELECT user_id, time, kind FROM (
                    SELECT user_id, time, kind,
                        row_number() OVER (PARTITION BY user_id ORDER BY time DESC, kind DESC) AS position
                    FROM activity
                ) WHERE position > $activityLimit
            )
        """.trimIndent())
        db.execSQL("DROP TABLE IF EXISTS downloaded_files")
        createMediaTables(db)
    }

    private fun createMediaTables(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE media_refs (
                remote_id TEXT NOT NULL, chat_id INTEGER NOT NULL, message_id INTEGER NOT NULL, file_key TEXT NOT NULL,
                PRIMARY KEY (remote_id, chat_id, message_id)
            ) WITHOUT ROWID
        """.trimIndent())
        db.execSQL("CREATE INDEX media_by_message ON media_refs(chat_id, message_id)")
        db.execSQL("CREATE INDEX media_by_file ON media_refs(file_key)")
        db.execSQL("CREATE TABLE archive_media (file_key TEXT PRIMARY KEY, path TEXT NOT NULL) WITHOUT ROWID")
        db.execSQL("""
            CREATE TABLE gallery_candidates (
                file_id TEXT PRIMARY KEY, media_id TEXT NOT NULL, mime TEXT NOT NULL
            ) WITHOUT ROWID
        """.trimIndent())
        db.execSQL("CREATE INDEX gallery_candidates_by_media ON gallery_candidates(media_id)")
        db.execSQL("""
            CREATE TABLE gallery_media (
                media_id TEXT PRIMARY KEY, uri TEXT NOT NULL, published INTEGER NOT NULL
            ) WITHOUT ROWID
        """.trimIndent())
    }

    fun registerMedia(remoteId: String, chatId: Long, id: Long, fileKey: String) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO media_refs VALUES (?, ?, ?, ?)", arrayOf<Any>(remoteId, chatId, id, fileKey)
        )
    }

    fun mediaMessages(fileKey: String): List<Pair<Long, Long>> = readableDatabase.rawQuery(
        "SELECT chat_id, message_id FROM media_refs WHERE file_key = ?", arrayOf(fileKey)
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getLong(1)) } }

    fun mediaPath(fileKey: String): String? =
        readableDatabase.rawQuery("SELECT path FROM archive_media WHERE file_key = ?", arrayOf(fileKey)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun saveMediaPath(fileKey: String, path: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO archive_media VALUES (?, ?)", arrayOf(fileKey, path))
    }

    fun mediaPaths(chatId: Long, id: Long): Map<String, String> = readableDatabase.rawQuery(
        "SELECT remote_id, path FROM media_refs JOIN archive_media USING (file_key) WHERE chat_id = ? AND message_id = ?",
        key(chatId, id)
    ).use { cursor -> buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1)) } }

    fun clearMedia() {
        writableDatabase.delete("archive_media", null, null)
        writableDatabase.delete("media_refs", null, null)
    }

    fun registerGalleryFile(fileId: String, mediaId: String, mime: String) {
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO gallery_candidates VALUES (?, ?, ?)", arrayOf(fileId, mediaId, mime)
        )
    }

    fun galleryCandidate(fileId: String): Pair<String, String>? = readableDatabase.rawQuery(
        "SELECT media_id, mime FROM gallery_candidates WHERE file_id = ?", arrayOf(fileId)
    ).use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }

    fun galleryEntry(mediaId: String): Pair<String, Boolean>? = readableDatabase.rawQuery(
        "SELECT uri, published FROM gallery_media WHERE media_id = ?", arrayOf(mediaId)
    ).use { if (it.moveToFirst()) it.getString(0) to (it.getInt(1) != 0) else null }

    fun rememberGalleryEntry(mediaId: String, uri: String, published: Boolean) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO gallery_media VALUES (?, ?, ?)", arrayOf<Any>(mediaId, uri, if (published) 1 else 0))
    }

    fun finishGalleryEntry(mediaId: String, uri: String) {
        rememberGalleryEntry(mediaId, uri, published = true)
        writableDatabase.delete("gallery_candidates", "media_id = ?", arrayOf(mediaId))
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
