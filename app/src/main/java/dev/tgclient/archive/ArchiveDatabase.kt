package dev.tgclient.archive

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.util.Log
import dev.tgclient.crypto.DatabaseEncryption
import dev.tgclient.crypto.databaseKeys
import dev.tgclient.td.AccountSlot
import dev.tgclient.td.TdEnvironment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

private const val snapshotColumns =
    "chat_id, message_id, sender_id, sender_is_user, date, edit_date, content_at, outgoing, channel, can_copy, signature, content, deleted_at, thread_id"

private const val activityLimit = 5

private const val activityColumns = "time, kind, ended, is_open"

internal class ArchiveDatabase(context: Context, name: String, slot: AccountSlot) {
    private val context = context
    private val slot = slot
    private val file by lazy { context.getDatabasePath(name) }
    private val demo = slot.environment == TdEnvironment.Demo
    private val mutableEncryption = MutableStateFlow(if (demo) DatabaseEncryption.Demo else DatabaseEncryption.Opening)
    val encryption = mutableEncryption.asStateFlow()

    private var opened: Result<SQLiteDatabase>? = null
    private var closed = false
    val writableDatabase: SQLiteDatabase get() = database().getOrThrow()
    private val readableDatabase get() = writableDatabase

    fun available(): Boolean = database().isSuccess

    // The writer, gallery and readers reach this on IO. Serialize the first open and
    // export, and prevent a retired graph from reopening files during account cleanup.
    @Synchronized
    private fun database(): Result<SQLiteDatabase> {
        if (closed) return Result.failure(ArchiveUnavailable())
        return opened ?: dev.tgclient.startupTrace("tg:Archive.open") { open() }.also { opened = it }
    }

    @Synchronized
    fun close() {
        closed = true
        opened?.getOrNull()?.close()
        opened = null
    }

    private fun open(): Result<SQLiteDatabase> = try {
        dev.tgclient.startupTrace("tg:SQLCipher.load") { System.loadLibrary("sqlcipher") }
        var state = DatabaseEncryption.Demo
        val password = if (demo) null else try {
            ArchiveEncryption(file, context.databaseKeys(slot, "archive"), slot.id).password().also {
                state = DatabaseEncryption.Encrypted
            }
        } catch (failure: Exception) {
            // A plain source can continue recording and retry export on the next launch.
            if (!file.hasPlainHeader()) throw failure
            state = DatabaseEncryption.MigrationFailed
            Log.w("ArchiveCrypto", "Slot ${slot.id}: archive migration deferred. Keeping plain archive")
            null
        }
        val helper = object : SQLiteOpenHelper(context, file.path, password, null, 7, 0, preserveArchive, null, false) {
            override fun onCreate(db: SQLiteDatabase) = this@ArchiveDatabase.createSchema(db)
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
                this@ArchiveDatabase.upgradeSchema(db, oldVersion, newVersion)
        }
        try {
            helper.setWriteAheadLoggingEnabled(true)
            val db = helper.writableDatabase
            mutableEncryption.value = state
            Result.success(db)
        } catch (failure: Exception) {
            helper.close()
            throw failure
        }
    } catch (failure: Exception) {
        archiveUnavailable(failure)
    } catch (failure: LinkageError) {
        archiveUnavailable(failure)
    }

    private fun archiveUnavailable(failure: Throwable): Result<SQLiteDatabase> {
        mutableEncryption.value = DatabaseEncryption.Unavailable
        Log.e("ArchiveCrypto", "Slot ${slot.id}: archive unavailable (${failure.javaClass.simpleName})")
        return Result.failure(ArchiveUnavailable(failure))
    }

    private val snapshotSchema = """
        chat_id INTEGER NOT NULL, message_id INTEGER NOT NULL, sender_id INTEGER NOT NULL,
        sender_is_user INTEGER NOT NULL, date INTEGER NOT NULL, edit_date INTEGER NOT NULL,
        content_at INTEGER NOT NULL, outgoing INTEGER NOT NULL, channel INTEGER NOT NULL,
        can_copy INTEGER NOT NULL, signature TEXT NOT NULL, content BLOB NOT NULL,
        deleted_at INTEGER NOT NULL, thread_id INTEGER
    """.trimIndent()

    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE messages ($snapshotSchema, PRIMARY KEY (chat_id, message_id)) WITHOUT ROWID")
        db.execSQL("CREATE INDEX deleted_messages ON messages(chat_id, message_id) WHERE deleted_at > 0")
        db.execSQL("CREATE TABLE versions (sequence INTEGER PRIMARY KEY, $snapshotSchema)")
        db.execSQL("CREATE INDEX message_versions ON versions(chat_id, message_id, sequence)")
        db.execSQL("""
            CREATE TABLE activity (
                user_id INTEGER NOT NULL, time INTEGER NOT NULL, kind TEXT NOT NULL,
                ended INTEGER NOT NULL DEFAULT 0, is_open INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (user_id, time, kind)
            ) WITHOUT ROWID
        """.trimIndent())
        createMediaTables(db)
        createExportAndMarkTables(db)
    }

    private fun upgradeSchema(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..6 && newVersion == 7) { "Missing archive migration from $oldVersion to $newVersion" }
        if (oldVersion < 3) db.execSQL("""
            DELETE FROM activity WHERE (user_id, time, kind) IN (
                SELECT user_id, time, kind FROM (
                    SELECT user_id, time, kind,
                        row_number() OVER (PARTITION BY user_id ORDER BY time DESC, kind DESC) AS position
                    FROM activity
                ) WHERE position > $activityLimit
            )
        """.trimIndent())
        if (oldVersion < 4) {
            db.execSQL("DROP TABLE IF EXISTS downloaded_files")
            createMediaTables(db)
        }
        if (oldVersion < 5) createExportAndMarkTables(db)
        if (oldVersion < 6) {
            db.execSQL("ALTER TABLE messages ADD COLUMN thread_id INTEGER")
            db.execSQL("ALTER TABLE versions ADD COLUMN thread_id INTEGER")
        }
        if (oldVersion < 7) {
            db.execSQL("ALTER TABLE activity ADD COLUMN ended INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE activity ADD COLUMN is_open INTEGER NOT NULL DEFAULT 0")
        }
    }

    private fun createExportAndMarkTables(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE send_marks (
                chat_id INTEGER NOT NULL, message_id INTEGER NOT NULL, flags INTEGER NOT NULL,
                PRIMARY KEY (chat_id, message_id)
            ) WITHOUT ROWID
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE scheduled_marks (
                chat_id INTEGER NOT NULL, message_id INTEGER NOT NULL, fingerprint TEXT NOT NULL,
                removed_at INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (chat_id, message_id)
            ) WITHOUT ROWID
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE export_metadata (
                chat_id INTEGER NOT NULL, message_id INTEGER NOT NULL,
                reply_chat INTEGER, reply_id INTEGER, quote BLOB,
                forward_id INTEGER, forward_is_user INTEGER, forward_label TEXT,
                reactions TEXT NOT NULL, PRIMARY KEY (chat_id, message_id)
            ) WITHOUT ROWID
        """.trimIndent())
        db.execSQL("CREATE INDEX export_deleted ON messages(chat_id, date, message_id) WHERE deleted_at > 0")
        db.execSQL("CREATE INDEX scheduled_removed ON scheduled_marks(removed_at) WHERE removed_at > 0")
    }

    fun sendMarks(chatId: Long, ids: Collection<Long>): Map<Long, Int> = buildMap {
        for (batch in ids.chunked(500)) {
            val slots = batch.joinToString(",") { "?" }
            readableDatabase.rawQuery(
                "SELECT message_id, flags FROM send_marks WHERE chat_id = ? AND message_id IN ($slots)",
                arrayOf(chatId.toString()) + batch.map(Long::toString)
            ).use { while (it.moveToNext()) put(it.getLong(0), it.getInt(1)) }
        }
    }

    fun addSendMarks(chatId: Long, id: Long, flags: Int) {
        writableDatabase.execSQL("""
            INSERT INTO send_marks VALUES (?, ?, ?)
            ON CONFLICT(chat_id, message_id) DO UPDATE SET flags = flags | excluded.flags
        """.trimIndent(), arrayOf<Any>(chatId, id, flags))
    }

    fun forgetSendMarks(chatId: Long, id: Long) {
        writableDatabase.delete("send_marks", "chat_id = ? AND message_id = ?", key(chatId, id))
    }

    fun saveScheduled(chatId: Long, id: Long, fingerprint: String) {
        writableDatabase.execSQL("""
            INSERT INTO scheduled_marks(chat_id, message_id, fingerprint) VALUES (?, ?, ?)
            ON CONFLICT(chat_id, message_id) DO UPDATE SET fingerprint = excluded.fingerprint
        """.trimIndent(), arrayOf<Any>(chatId, id, fingerprint))
    }

    fun hasScheduled(chatId: Long): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM scheduled_marks WHERE chat_id = ? LIMIT 1", arrayOf(chatId.toString())
    ).use { it.moveToFirst() }

    fun updateScheduled(chatId: Long, id: Long, fingerprint: String) {
        writableDatabase.execSQL(
            "UPDATE scheduled_marks SET fingerprint = ? WHERE chat_id = ? AND message_id = ? AND removed_at = 0",
            arrayOf<Any>(fingerprint, chatId, id)
        )
    }

    fun removeScheduled(chatId: Long, id: Long, time: Int): String? {
        writableDatabase.execSQL(
            "UPDATE scheduled_marks SET removed_at = ? WHERE chat_id = ? AND message_id = ? AND removed_at = 0",
            arrayOf<Any>(time, chatId, id)
        )
        return readableDatabase.rawQuery(
            "SELECT fingerprint FROM scheduled_marks WHERE chat_id = ? AND message_id = ?", key(chatId, id)
        ).use { if (it.moveToFirst()) it.getString(0) else null }
    }

    fun removedSchedules(chatId: Long, fingerprint: String, time: Int): List<Long> = readableDatabase.rawQuery(
        "SELECT message_id FROM scheduled_marks WHERE chat_id = ? AND fingerprint = ? AND removed_at BETWEEN ? AND ?",
        arrayOf(chatId.toString(), fingerprint, (time - 60).toString(), (time + 60).toString())
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }

    fun forgetScheduled(chatId: Long, id: Long) {
        writableDatabase.delete("scheduled_marks", "chat_id = ? AND message_id = ?", key(chatId, id))
    }

    fun pruneSchedules(time: Int) {
        writableDatabase.execSQL("""
            DELETE FROM send_marks WHERE (chat_id, message_id) IN (
                SELECT chat_id, message_id FROM scheduled_marks WHERE removed_at > 0 AND removed_at < ?
            )
        """.trimIndent(), arrayOf(time - 60))
        writableDatabase.execSQL("DELETE FROM scheduled_marks WHERE removed_at > 0 AND removed_at < ?", arrayOf(time - 60))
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

    data class MediaLocation(val fileKey: String, val path: String?)

    fun mediaPaths(chatId: Long, id: Long): Map<String, MediaLocation> = readableDatabase.rawQuery(
        """SELECT remote_id, file_key, path FROM media_refs LEFT JOIN archive_media USING (file_key)
            WHERE chat_id = ? AND message_id = ?""",
        key(chatId, id)
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) put(cursor.getString(0), MediaLocation(cursor.getString(1), cursor.getString(2)))
        }
    }

    fun channelMediaPaths(): Map<String, String> = readableDatabase.rawQuery(
        "SELECT file_key, path FROM archive_media WHERE file_key LIKE 'channel:%'", null
    ).use { cursor -> buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1)) } }

    fun removeMedia(fileKey: String) {
        writableDatabase.delete("archive_media", "file_key = ?", arrayOf(fileKey))
    }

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

    fun messages(
        chatId: Long, first: Long, last: Long, threadId: Long? = null, rootIds: Set<Long> = emptySet()
    ): List<ArchivedMessage> {
        val args = mutableListOf(chatId.toString(), first.toString(), last.toString())
        val scope = if (threadId == null) "" else {
            args += threadId.toString()
            if (rootIds.isEmpty()) " AND thread_id = ?" else {
                args += rootIds.map(Long::toString)
                " AND (thread_id = ? OR message_id IN (${rootIds.joinToString(",") { "?" }}))"
            }
        }
        return readableDatabase.rawQuery(
            "SELECT $snapshotColumns FROM messages WHERE chat_id = ? AND message_id BETWEEN ? AND ? " +
                "AND deleted_at > 0$scope ORDER BY message_id",
            args.toTypedArray()
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.snapshot()) } }
    }

    fun saveExportMetadata(chatId: Long, id: Long, metadata: ArchiveExportMetadata) {
        if (metadata.reply == null && metadata.forward == null && metadata.reactions.isEmpty()) return
        val reply = metadata.reply
        val forward = metadata.forward
        writableDatabase.execSQL("""
            INSERT INTO export_metadata VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(chat_id, message_id) DO UPDATE SET
                reply_chat = coalesce(excluded.reply_chat, reply_chat), reply_id = coalesce(excluded.reply_id, reply_id),
                quote = coalesce(excluded.quote, quote), forward_id = coalesce(excluded.forward_id, forward_id),
                forward_is_user = coalesce(excluded.forward_is_user, forward_is_user),
                forward_label = coalesce(excluded.forward_label, forward_label), reactions = excluded.reactions
            WHERE excluded.quote IS NOT quote OR excluded.reactions != reactions
                OR excluded.reply_id IS NOT reply_id OR excluded.forward_id IS NOT forward_id
        """.trimIndent(), arrayOf<Any?>(chatId, id, reply?.chatId, reply?.id, reply?.quote?.let(ArchiveCodec::encode),
            forward?.id, forward?.user?.let { if (it) 1 else 0 }, forward?.label, metadata.reactions.encodeReactions()))
    }

    fun setArchiveReactions(chatId: Long, id: Long, reactions: List<ArchiveReaction>) {
        if (reactions.isEmpty()) {
            writableDatabase.execSQL("UPDATE export_metadata SET reactions = '[]' WHERE chat_id = ? AND message_id = ?",
                arrayOf(chatId, id))
        } else {
            writableDatabase.execSQL("""
                INSERT INTO export_metadata(chat_id, message_id, reactions)
                SELECT chat_id, message_id, ? FROM messages WHERE chat_id = ? AND message_id = ? AND deleted_at = 0
                ON CONFLICT(chat_id, message_id) DO UPDATE SET reactions = excluded.reactions
                WHERE reactions != excluded.reactions
            """.trimIndent(), arrayOf<Any>(reactions.encodeReactions(), chatId, id))
        }
    }

    fun exportMetadata(chatId: Long, ids: Collection<Long>): Map<Long, ArchiveExportMetadata> {
        if (ids.isEmpty()) return emptyMap()
        val slots = ids.joinToString(",") { "?" }
        return readableDatabase.rawQuery(
            "SELECT message_id, reply_chat, reply_id, quote, forward_id, forward_is_user, forward_label, reactions " +
                "FROM export_metadata WHERE chat_id = ? AND message_id IN ($slots)",
            arrayOf(chatId.toString()) + ids.map(Long::toString)
        ).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    val reply = if (cursor.isNull(1)) null else ArchiveReply(
                        cursor.getLong(1), cursor.getLong(2), if (cursor.isNull(3)) null else ArchiveCodec.decode(cursor.getBlob(3))
                    )
                    val forward = if (cursor.isNull(4)) null else
                        ArchiveForward(cursor.getLong(4), cursor.getInt(5) != 0, cursor.getString(6).orEmpty())
                    put(cursor.getLong(0), ArchiveExportMetadata(reply, forward, cursor.getString(7).decodeReactions()))
                }
            }
        }
    }

    fun deletedForExport(chatId: Long, start: Long, end: Long, fromDate: Int, fromId: Long): List<ArchivedMessage> =
        readableDatabase.rawQuery(
            "SELECT $snapshotColumns FROM messages WHERE chat_id = ? AND deleted_at > 0 " +
                "AND ((date >= ? AND date < ?) OR (deleted_at >= ? AND deleted_at < ?)) " +
                "AND (date, message_id) > (?, ?) ORDER BY date, message_id LIMIT 100",
            arrayOf(
                chatId.toString(), start.toString(), end.toString(), start.toString(), end.toString(),
                fromDate.toString(), fromId.toString()
            )
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.snapshot()) } }

    fun olderVersions(chatId: Long, ids: Collection<Long>): Map<Long, List<ArchivedMessage>> {
        if (ids.isEmpty()) return emptyMap()
        val slots = ids.joinToString(",") { "?" }
        return readableDatabase.rawQuery(
            "SELECT $snapshotColumns FROM versions WHERE chat_id = ? AND message_id IN ($slots) ORDER BY sequence",
            arrayOf(chatId.toString()) + ids.map(Long::toString)
        ).use { cursor ->
            val versions = mutableMapOf<Long, MutableList<ArchivedMessage>>()
            while (cursor.moveToNext()) {
                val snapshot = cursor.snapshot()
                versions.getOrPut(snapshot.id, ::mutableListOf).add(snapshot)
            }
            versions
        }
    }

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
            put("thread_id", message.threadId)
        })
    }

    fun saveVersion(chatId: Long, id: Long) {
        writableDatabase.execSQL(
            "INSERT INTO versions ($snapshotColumns) SELECT $snapshotColumns FROM messages WHERE chat_id = ? AND message_id = ?",
            arrayOf(chatId, id)
        )
    }

    /** Everything known about the message. Its files are left to [ArchiveMediaStore.erase]. */
    fun erase(chatId: Long, id: Long) {
        for (table in listOf("messages", "versions", "export_metadata", "send_marks")) {
            writableDatabase.delete(table, "chat_id = ? AND message_id = ?", key(chatId, id))
        }
    }

    /** The keys of the files that the message used. */
    fun forgetMedia(chatId: Long, id: Long): Set<String> {
        val keys = readableDatabase.rawQuery(
            "SELECT DISTINCT file_key FROM media_refs WHERE chat_id = ? AND message_id = ?", key(chatId, id)
        ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        writableDatabase.delete("media_refs", "chat_id = ? AND message_id = ?", key(chatId, id))
        return keys
    }

    fun setEditDate(chatId: Long, id: Long, date: Int) {
        writableDatabase.execSQL(
            "UPDATE messages SET edit_date = ? WHERE chat_id = ? AND message_id = ? AND deleted_at = 0 AND edit_date < ?",
            arrayOf<Any>(date, chatId, id, date)
        )
    }

    fun replaceId(chatId: Long, oldId: Long, id: Long) {
        if (oldId == id) return
        writableDatabase.execSQL(
            "UPDATE OR IGNORE export_metadata SET message_id = ? WHERE chat_id = ? AND message_id = ?",
            arrayOf(id, chatId, oldId)
        )
        writableDatabase.delete("export_metadata", "chat_id = ? AND message_id = ?", key(chatId, oldId))
        writableDatabase.delete("messages", "chat_id = ? AND message_id = ?", key(chatId, oldId))
        writableDatabase.execSQL(
            "UPDATE versions SET message_id = ? WHERE chat_id = ? AND message_id = ?", arrayOf(id, chatId, oldId)
        )
    }

    fun activity(userId: Long): List<ObservedEvent> = readableDatabase.rawQuery(
        "SELECT $activityColumns FROM activity WHERE user_id = ? ORDER BY time DESC, kind DESC LIMIT $activityLimit",
        arrayOf(userId.toString())
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.observedEvent()) } }

    fun addActivity(userId: Long, event: ObservedEvent): Boolean {
        val previous = when {
            event.kind.isAction -> latestActivity(userId, listOf(event.kind))
            event.kind == ActivityKind.Online || event.kind == ActivityKind.Offline ->
                latestActivity(userId, listOf(ActivityKind.Online))
            else -> null
        }
        return applyActivity(userId, planActivity(previous, event))
    }

    /** Ends the user's ongoing action (TDLib's cancel). */
    fun endAction(userId: Long, time: Int): Boolean =
        applyActivity(userId, planActionEnd(latestActivity(userId, ActivityKind.entries.filter { it.isAction }), time))

    private fun latestActivity(userId: Long, kinds: List<ActivityKind>): ObservedEvent? = readableDatabase.rawQuery(
        "SELECT $activityColumns FROM activity WHERE user_id = ? AND kind IN (${kinds.joinToString { "?" }}) " +
            "ORDER BY time DESC LIMIT 1",
        arrayOf(userId.toString()) + kinds.map { it.name }
    ).use { cursor -> if (cursor.moveToFirst()) cursor.observedEvent() else null }

    private fun applyActivity(userId: Long, plan: ActivityPlan): Boolean {
        if (plan.changes.isEmpty()) return false
        val db = writableDatabase
        for (change in plan.changes) when (change) {
            is ActivityChange.Update -> db.execSQL(
                "UPDATE activity SET ended = ?, is_open = ? WHERE user_id = ? AND time = ? AND kind = ?",
                arrayOf<Any>(change.ended, if (change.open) 1 else 0, userId, change.previous.time, change.previous.kind.name)
            )
            is ActivityChange.Insert -> db.execSQL(
                "INSERT OR IGNORE INTO activity(user_id, time, kind, ended, is_open) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any>(userId, change.event.time, change.event.kind.name, change.event.ended, if (change.event.open) 1 else 0)
            )
        }
        if (plan.changes.any { it is ActivityChange.Insert }) db.execSQL(
            """
            DELETE FROM activity WHERE user_id = ? AND (time, kind) IN (
                SELECT time, kind FROM activity WHERE user_id = ? ORDER BY time DESC, kind DESC LIMIT -1 OFFSET $activityLimit
            )
            """.trimIndent(), arrayOf(userId, userId)
        )
        return plan.visible
    }

    private fun Cursor.observedEvent() =
        ObservedEvent(getInt(0), ActivityKind.valueOf(getString(1)), getInt(2), getInt(3) != 0)

    private fun key(chatId: Long, id: Long) = arrayOf(chatId.toString(), id.toString())

    private fun Cursor.snapshot() = ArchivedMessage(
        getLong(0), getLong(1), getLong(2), getInt(3) != 0, getInt(4), getInt(5), getInt(6),
        getInt(7) != 0, getInt(8) != 0, getInt(9) != 0, getString(10), ArchiveCodec.decode(getBlob(11)),
        getInt(12), if (isNull(13)) null else getLong(13)
    )
}
