/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.usage

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.JsonWriter
import java.io.File
import java.io.OutputStream

/** Only the recorder's IO consumer accesses this bounded, non-backed-up database. */
internal class CorrectionUsageStore(private val directory: File, private val limit: Int = 5000) {
    private val database by lazy {
        check(directory.isDirectory || directory.mkdirs())
        SQLiteDatabase.openOrCreateDatabase(File(directory, "samples.db"), null).apply {
            execSQL("""CREATE TABLE IF NOT EXISTS samples (
                id INTEGER PRIMARY KEY, schema_id TEXT NOT NULL, raw TEXT NOT NULL,
                chosen TEXT NOT NULL, corrected TEXT NOT NULL, rank INTEGER NOT NULL,
                method TEXT NOT NULL, syntax TEXT NOT NULL, correction_enabled INTEGER NOT NULL,
                hits INTEGER NOT NULL, last_used INTEGER NOT NULL,
                UNIQUE(schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled))""")
            execSQL("CREATE TABLE IF NOT EXISTS totals (id INTEGER PRIMARY KEY, selections INTEGER NOT NULL, corrections INTEGER NOT NULL, evicted INTEGER NOT NULL)")
            execSQL("INSERT OR IGNORE INTO totals VALUES (1,0,0,0)")
        }
    }

    data class Sample(
        val schema: String, val raw: String, val chosen: String, val corrected: String,
        val rank: Int, val method: String, val syntax: String, val correctionEnabled: Boolean,
    )

    fun record(sample: Sample) {
        val db = database
        db.beginTransaction()
        try {
            db.execSQL("UPDATE totals SET selections=selections+1, corrections=corrections+? WHERE id=1",
                arrayOf(if (sample.corrected.isEmpty()) 0 else 1))
            val sequence = db.rawQuery("SELECT selections FROM totals WHERE id=1", null).use { it.moveToFirst(); it.getLong(0) }
            val values = ContentValues().apply {
                put("schema_id", sample.schema); put("raw", sample.raw); put("chosen", sample.chosen)
                put("corrected", sample.corrected); put("rank", sample.rank); put("method", sample.method)
                put("syntax", sample.syntax); put("correction_enabled", if (sample.correctionEnabled) 1 else 0)
                put("hits", 0); put("last_used", sequence)
            }
            db.insertWithOnConflict("samples", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            db.execSQL("""UPDATE samples SET hits=hits+1,last_used=? WHERE schema_id=? AND raw=? AND chosen=?
                AND corrected=? AND rank=? AND method=? AND syntax=? AND correction_enabled=?""",
                arrayOf<Any>(sequence, sample.schema, sample.raw, sample.chosen, sample.corrected,
                    sample.rank, sample.method, sample.syntax, if (sample.correctionEnabled) 1 else 0))
            val excess = db.rawQuery("SELECT COUNT(*)-? FROM samples", arrayOf(limit.toString()))
                .use { it.moveToFirst(); it.getInt(0) }
            if (excess > 0) {
                db.execSQL("UPDATE totals SET evicted=evicted+(SELECT SUM(hits) FROM (SELECT hits FROM samples ORDER BY last_used LIMIT ?)) WHERE id=1", arrayOf(excess))
                db.execSQL("DELETE FROM samples WHERE id IN (SELECT id FROM samples ORDER BY last_used LIMIT ?)", arrayOf(excess))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun clear() {
        // Open lazily even when empty so a previous process's database is also cleared.
        database.beginTransaction()
        try {
            database.execSQL("DELETE FROM samples")
            database.execSQL("UPDATE totals SET selections=0,corrections=0,evicted=0 WHERE id=1")
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        database.execSQL("VACUUM")
    }

    fun export(output: OutputStream, version: String, dropped: Long) {
        JsonWriter(output.writer(Charsets.UTF_8)).use { json ->
            json.setIndent("  ")
            json.beginObject().name("format").value("lince-correction-usage-v1")
                .name("exportAppVersion").value(version)
                .name("scope").value("whole_candidate_commits_only")
                .name("pinyinCorrectness").value("unknown; syntax is segmentability, not user intent")
                .name("rowLimit").value(limit).name("droppedThisProcess").value(dropped)
            database.rawQuery("SELECT selections,corrections,evicted FROM totals WHERE id=1", null).use {
                it.moveToFirst()
                json.name("totalSelections").value(it.getLong(0))
                    .name("correctionSelections").value(it.getLong(1)).name("evictedSelections").value(it.getLong(2))
            }
            json.name("samples").beginArray()
            database.rawQuery("SELECT schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled,hits FROM samples ORDER BY hits DESC,id", null).use { rows ->
                while (rows.moveToNext()) {
                    json.beginObject()
                    for ((index, name) in listOf("schema", "rawPinyin", "chosenText", "correctedPinyin").withIndex())
                        json.name(name).value(rows.getString(index))
                    json.name("candidateIndex").value(rows.getInt(4))
                        .name("selectionMethod").value(rows.getString(5))
                        .name("pinyinSyntax").value(rows.getString(6))
                        .name("autoCorrectionEnabled").value(rows.getInt(7) != 0)
                        .name("count").value(rows.getLong(8)).endObject()
                }
            }
            json.endArray().endObject()
        }
    }

    fun close() { if (File(directory, "samples.db").exists()) database.close() }
}
