/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.usage

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.JsonWriter
import java.io.File
import java.io.OutputStream

/**
 * Bounded, non-backed-up SQLite store for manually authorized short-session captures.
 * Kept strictly separate from CorrectionUsageStore; accessed only by its IO consumer.
 */
internal class ShortSessionCaptureStore(
    private val directory: File,
    private val config: Config = Config(),
) {
    data class Config(
        val retentionMs: Long = DEFAULT_RETENTION_MS,
        val maxEntries: Int = DEFAULT_MAX_ENTRIES,
        val maxBytes: Long = DEFAULT_MAX_BYTES,
        val maxDbFileBytes: Long = DEFAULT_MAX_DB_FILE_BYTES,
    ) {
        init {
            require(retentionMs > 0L)
            require(maxEntries > 0)
            require(maxBytes > 0L)
            require(maxDbFileBytes >= maxBytes)
        }
    }

    data class Entry(
        val seq: Long,
        val sessionId: Long,
        val timestampMs: Long,
        val schema: String,
        val rawPinyin: String,
        val chosenText: String,
        val selectionMethod: String,
        val candidateIndex: Int,
    )

    data class SessionSummary(
        val id: Long,
        val startedAtMs: Long,
        val endedAtMs: Long,
        val entryCount: Int,
        val byteCount: Long,
        val droppedCount: Long,
        val active: Boolean,
    )

    data class SessionDetail(
        val summary: SessionSummary,
        val entries: List<Entry>,
    )

    private val dbFile get() = File(directory, DB_FILE_NAME)
    private var openDb: SQLiteDatabase? = null

    private fun ensureDb(): SQLiteDatabase {
        openDb?.let { return it }
        check(directory.isDirectory || directory.mkdirs()) {
            "Cannot create short-session capture directory"
        }
        return SQLiteDatabase.openOrCreateDatabase(dbFile, null).apply {
            setForeignKeyConstraintsEnabled(true)
            execSQL(
                """CREATE TABLE IF NOT EXISTS meta (
                    id INTEGER PRIMARY KEY,
                    next_seq INTEGER NOT NULL,
                    evicted_entries INTEGER NOT NULL,
                    expired_sessions INTEGER NOT NULL
                )"""
            )
            execSQL("INSERT OR IGNORE INTO meta VALUES (1, 1, 0, 0)")
            execSQL(
                """CREATE TABLE IF NOT EXISTS sessions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    started_at_ms INTEGER NOT NULL,
                    ended_at_ms INTEGER NOT NULL,
                    entry_count INTEGER NOT NULL,
                    byte_count INTEGER NOT NULL,
                    dropped_count INTEGER NOT NULL
                )"""
            )
            execSQL(
                """CREATE TABLE IF NOT EXISTS entries (
                    seq INTEGER PRIMARY KEY,
                    session_id INTEGER NOT NULL,
                    timestamp_ms INTEGER NOT NULL,
                    schema_id TEXT NOT NULL,
                    raw_pinyin TEXT NOT NULL,
                    chosen_text TEXT NOT NULL,
                    selection_method TEXT NOT NULL,
                    candidate_index INTEGER NOT NULL,
                    payload_bytes INTEGER NOT NULL,
                    FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
                )"""
            )
            execSQL("CREATE INDEX IF NOT EXISTS idx_entries_session_seq ON entries(session_id, seq)")
            openDb = this
        }
    }

    private fun existingDb(): SQLiteDatabase? {
        openDb?.let { return it }
        if (!dbFile.isFile) return null
        return ensureDb()
    }

    private fun entryPayloadBytes(
        schema: String,
        rawPinyin: String,
        chosenText: String,
        selectionMethod: String,
    ): Long =
        FIXED_ROW_OVERHEAD_BYTES +
            schema.toByteArray(Charsets.UTF_8).size +
            rawPinyin.toByteArray(Charsets.UTF_8).size +
            chosenText.toByteArray(Charsets.UTF_8).size +
            selectionMethod.toByteArray(Charsets.UTF_8).size

    private fun isValidEntry(
        schema: String,
        rawPinyin: String,
        chosenText: String,
        selectionMethod: String,
        candidateIndex: Int,
    ): Boolean =
        schema.length in 1..64 &&
            rawPinyin.length in 1..64 &&
            rawPinyin.all { it in 'a'..'z' || it == '\'' || it == ';' } &&
            chosenText.length in 1..128 &&
            selectionMethod in ALLOWED_SELECTION_METHODS &&
            candidateIndex >= -1

    private fun pruneLocked(db: SQLiteDatabase, nowWallMs: Long, activeSessionId: Long?) {
        val cutoff = nowWallMs - config.retentionMs
        val args = if (activeSessionId != null) {
            arrayOf(cutoff.toString(), activeSessionId.toString())
        } else {
            arrayOf(cutoff.toString())
        }
        val whereClause = if (activeSessionId != null) {
            "ended_at_ms < ? AND id <> ?"
        } else {
            "ended_at_ms < ?"
        }
        val expiredIds = mutableListOf<Long>()
        var expiredEntries = 0L
        db.rawQuery("SELECT id, entry_count FROM sessions WHERE $whereClause", args).use { cursor ->
            while (cursor.moveToNext()) {
                expiredIds.add(cursor.getLong(0))
                expiredEntries += cursor.getLong(1)
            }
        }
        if (expiredIds.isNotEmpty()) {
            for (id in expiredIds) {
                db.delete("sessions", "id = ?", arrayOf(id.toString()))
            }
            db.execSQL(
                "UPDATE meta SET expired_sessions = expired_sessions + ?, evicted_entries = evicted_entries + ? WHERE id = 1",
                arrayOf<Any>(expiredIds.size, expiredEntries),
            )
        }
    }

    private fun evictForBudgetLocked(db: SQLiteDatabase, activeSessionId: Long?) {
        while (true) {
            val (count, bytes) = db.rawQuery(
                "SELECT COUNT(*), COALESCE(SUM(payload_bytes), 0) FROM entries",
                null,
            ).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0) to cursor.getLong(1)
            }
            val fileOverLimit = dbFile.isFile && dbFile.length() > config.maxDbFileBytes
            if (count <= config.maxEntries && bytes <= config.maxBytes && (!fileOverLimit || count == 0)) {
                break
            }
            val victim = db.rawQuery(
                "SELECT seq, session_id, payload_bytes FROM entries ORDER BY seq ASC LIMIT 1",
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) null
                else Triple(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2))
            } ?: break
            val (victimSeq, victimSessionId, victimBytes) = victim
            db.delete("entries", "seq = ?", arrayOf(victimSeq.toString()))
            db.execSQL(
                "UPDATE sessions SET entry_count = MAX(0, entry_count - 1), byte_count = MAX(0, byte_count - ?) WHERE id = ?",
                arrayOf<Any>(victimBytes, victimSessionId),
            )
            db.execSQL(
                "UPDATE meta SET evicted_entries = evicted_entries + 1 WHERE id = 1",
            )
            if (victimSessionId != activeSessionId) {
                db.delete("sessions", "id = ? AND entry_count = 0", arrayOf(victimSessionId.toString()))
            }
        }
    }

    fun startSession(startedAtMs: Long): Long {
        val db = ensureDb()
        db.beginTransaction()
        try {
            pruneLocked(db, startedAtMs, null)
            val values = ContentValues().apply {
                put("started_at_ms", startedAtMs)
                put("ended_at_ms", startedAtMs)
                put("entry_count", 0)
                put("byte_count", 0L)
                put("dropped_count", 0L)
            }
            val id = db.insertOrThrow("sessions", null, values)
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
        }
    }

    fun record(
        sessionId: Long,
        timestampMs: Long,
        schema: String,
        rawPinyin: String,
        chosenText: String,
        selectionMethod: String,
        candidateIndex: Int,
    ): Boolean {
        if (!isValidEntry(schema, rawPinyin, chosenText, selectionMethod, candidateIndex)) return false
        val payloadBytes = entryPayloadBytes(schema, rawPinyin, chosenText, selectionMethod)
        if (payloadBytes > config.maxBytes) return false
        val db = ensureDb()
        db.beginTransaction()
        try {
            pruneLocked(db, timestampMs, sessionId)
            val exists = db.rawQuery(
                "SELECT 1 FROM sessions WHERE id = ?",
                arrayOf(sessionId.toString()),
            ).use { it.moveToFirst() }
            if (!exists) return false
            val seq = db.rawQuery("SELECT next_seq FROM meta WHERE id = 1", null).use {
                it.moveToFirst()
                it.getLong(0)
            }
            db.execSQL("UPDATE meta SET next_seq = next_seq + 1 WHERE id = 1")
            val values = ContentValues().apply {
                put("seq", seq)
                put("session_id", sessionId)
                put("timestamp_ms", timestampMs)
                put("schema_id", schema)
                put("raw_pinyin", rawPinyin)
                put("chosen_text", chosenText)
                put("selection_method", selectionMethod)
                put("candidate_index", candidateIndex)
                put("payload_bytes", payloadBytes)
            }
            db.insertOrThrow("entries", null, values)
            db.execSQL(
                "UPDATE sessions SET ended_at_ms = MAX(ended_at_ms, ?), entry_count = entry_count + 1, byte_count = byte_count + ? WHERE id = ?",
                arrayOf<Any>(timestampMs, payloadBytes, sessionId),
            )
            evictForBudgetLocked(db, sessionId)
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    fun endSession(sessionId: Long, endedAtMs: Long, droppedCount: Long) {
        val db = existingDb() ?: return
        db.beginTransaction()
        try {
            db.execSQL(
                "UPDATE sessions SET ended_at_ms = MAX(ended_at_ms, ?), dropped_count = MAX(dropped_count, ?) WHERE id = ?",
                arrayOf<Any>(endedAtMs, droppedCount, sessionId),
            )
            pruneLocked(db, endedAtMs, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun listSessions(nowWallMs: Long, activeSessionId: Long?): List<SessionSummary> {
        val db = existingDb() ?: return emptyList()
        db.beginTransaction()
        try {
            pruneLocked(db, nowWallMs, activeSessionId)
            val result = mutableListOf<SessionSummary>()
            db.rawQuery(
                "SELECT id, started_at_ms, ended_at_ms, entry_count, byte_count, dropped_count FROM sessions ORDER BY id DESC",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    result.add(
                        SessionSummary(
                            id = id,
                            startedAtMs = cursor.getLong(1),
                            endedAtMs = cursor.getLong(2),
                            entryCount = cursor.getInt(3),
                            byteCount = cursor.getLong(4),
                            droppedCount = cursor.getLong(5),
                            active = id == activeSessionId,
                        )
                    )
                }
            }
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun readSession(sessionId: Long, nowWallMs: Long, activeSessionId: Long?): SessionDetail? {
        val db = existingDb() ?: return null
        db.beginTransaction()
        try {
            pruneLocked(db, nowWallMs, activeSessionId)
            val summary = db.rawQuery(
                "SELECT id, started_at_ms, ended_at_ms, entry_count, byte_count, dropped_count FROM sessions WHERE id = ?",
                arrayOf(sessionId.toString()),
            ).use { cursor ->
                if (!cursor.moveToFirst()) null
                else {
                    val id = cursor.getLong(0)
                    SessionSummary(
                        id = id,
                        startedAtMs = cursor.getLong(1),
                        endedAtMs = cursor.getLong(2),
                        entryCount = cursor.getInt(3),
                        byteCount = cursor.getLong(4),
                        droppedCount = cursor.getLong(5),
                        active = id == activeSessionId,
                    )
                }
            } ?: return null
            val entries = mutableListOf<Entry>()
            db.rawQuery(
                """SELECT seq, session_id, timestamp_ms, schema_id, raw_pinyin, chosen_text, selection_method, candidate_index
                   FROM entries WHERE session_id = ? ORDER BY seq ASC""",
                arrayOf(sessionId.toString()),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    entries.add(
                        Entry(
                            seq = cursor.getLong(0),
                            sessionId = cursor.getLong(1),
                            timestampMs = cursor.getLong(2),
                            schema = cursor.getString(3),
                            rawPinyin = cursor.getString(4),
                            chosenText = cursor.getString(5),
                            selectionMethod = cursor.getString(6),
                            candidateIndex = cursor.getInt(7),
                        )
                    )
                }
            }
            db.setTransactionSuccessful()
            return SessionDetail(summary, entries)
        } finally {
            db.endTransaction()
        }
    }

    fun deleteSession(sessionId: Long) {
        val db = existingDb() ?: return
        db.beginTransaction()
        try {
            db.delete("sessions", "id = ?", arrayOf(sessionId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        db.execSQL("VACUUM")
    }

    fun export(
        output: OutputStream,
        version: String,
        sessionId: Long?,
        nowWallMs: Long,
        activeSessionId: Long?,
        droppedThisProcess: Long,
    ) {
        val db = existingDb()
        if (db != null) {
            db.beginTransaction()
            try {
                pruneLocked(db, nowWallMs, activeSessionId)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        val (evictedEntries, expiredSessions) = if (db == null) {
            0L to 0L
        } else {
            db.rawQuery("SELECT evicted_entries, expired_sessions FROM meta WHERE id = 1", null).use { cursor ->
                cursor.moveToFirst()
                cursor.getLong(0) to cursor.getLong(1)
            }
        }
        val sessionRows = if (db == null) {
            emptyList()
        } else if (sessionId != null) {
            listOfNotNull(readSession(sessionId, nowWallMs, activeSessionId)?.summary)
        } else {
            listSessions(nowWallMs, activeSessionId)
        }
        JsonWriter(output.writer(Charsets.UTF_8)).use { json ->
            json.setIndent("  ")
            json.beginObject()
                .name("format").value(EXPORT_FORMAT)
                .name("exportAppVersion").value(version)
                .name("retentionMs").value(config.retentionMs)
                .name("maxEntries").value(config.maxEntries)
                .name("maxBytes").value(config.maxBytes)
                .name("evictedEntries").value(evictedEntries)
                .name("expiredSessions").value(expiredSessions)
                .name("droppedThisProcess").value(droppedThisProcess)
                .name("scope").value("confirmed_commits_only_no_context_no_package_no_keystream")
                .name("sessions").beginArray()
            for (summary in sessionRows) {
                json.beginObject()
                    .name("sessionId").value(summary.id)
                    .name("startedAtMs").value(summary.startedAtMs)
                    .name("endedAtMs").value(summary.endedAtMs)
                    .name("entryCount").value(summary.entryCount)
                    .name("byteCount").value(summary.byteCount)
                    .name("droppedCount").value(summary.droppedCount)
                    .name("entries").beginArray()
                db?.rawQuery(
                    """SELECT seq, timestamp_ms, schema_id, raw_pinyin, chosen_text, selection_method, candidate_index
                       FROM entries WHERE session_id = ? ORDER BY seq ASC""",
                    arrayOf(summary.id.toString()),
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        json.beginObject()
                            .name("seq").value(cursor.getLong(0))
                            .name("timestampMs").value(cursor.getLong(1))
                            .name("schema").value(cursor.getString(2))
                            .name("rawPinyin").value(cursor.getString(3))
                            .name("chosenText").value(cursor.getString(4))
                            .name("selectionMethod").value(cursor.getString(5))
                            .name("candidateIndex").value(cursor.getInt(6))
                            .endObject()
                    }
                }
                json.endArray().endObject()
            }
            json.endArray().endObject()
        }
    }

    fun clearAll() {
        close()
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            val file = File(directory, DB_FILE_NAME + suffix)
            if (file.exists()) {
                check(file.delete()) { "Failed to delete ${file.name}" }
            }
        }
    }

    fun close() {
        openDb?.runCatching { close() }
        openDb = null
    }

    companion object {
        const val DB_FILE_NAME = "sessions.db"
        const val EXPORT_FORMAT = "lince-short-session-capture-v1"
        const val DEFAULT_RETENTION_MS = 7 * 24 * 60 * 60 * 1000L
        const val DEFAULT_MAX_ENTRIES = 1000
        const val DEFAULT_MAX_BYTES = 512 * 1024L
        const val DEFAULT_MAX_DB_FILE_BYTES = 1024 * 1024L
        private const val FIXED_ROW_OVERHEAD_BYTES = 64L
        val ALLOWED_SELECTION_METHODS = setOf("candidate", "space", "number_key", "enter")
    }
}
