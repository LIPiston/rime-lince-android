/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.usage

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.JsonWriter
import java.io.File
import java.io.OutputStream

/** Only the recorder's IO consumer accesses this bounded, non-backed-up database. */
internal class CorrectionUsageStore(private val directory: File, private val limit: Int = 5000) {
    init { require(limit > 0) }

    private val database by lazy {
        check(directory.isDirectory || directory.mkdirs())
        SQLiteDatabase.openOrCreateDatabase(File(directory, "samples.db"), null).apply {
            migrateSamples(this)
            execSQL("""CREATE TABLE IF NOT EXISTS totals (
                id INTEGER PRIMARY KEY, selections INTEGER NOT NULL, corrections INTEGER NOT NULL, evicted INTEGER NOT NULL)""")
            execSQL("INSERT OR IGNORE INTO totals VALUES (1,0,0,0)")
        }
    }

    data class Sample(
        val schema: String, val raw: String, val chosen: String, val corrected: String,
        val rank: Int, val method: String, val syntax: String, val correctionEnabled: Boolean,
        val correctionOffered: Boolean = corrected.isNotEmpty(),
        val correctionOutcome: String = correctionUsageOutcome(method, correctionOffered, corrected),
        val topCorrectionPinyin: String = "",
        val topCorrectionText: String = "",
        val originalTopText: String = "",
        val commitScope: String = "whole",
        val chosenScript: String = correctionUsageScript(chosen),
        val exactRawMatch: Boolean = chosen.equals(raw, ignoreCase = true),
        /** Zero-based first correction position on page zero, or -1 when not visible there. */
        val firstCorrectionPosition: Int = -1,
    )

    private fun tableColumns(db: SQLiteDatabase, table: String): Set<String> =
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
        }

    private fun createSamples(db: SQLiteDatabase, table: String) {
        db.execSQL("""CREATE TABLE $table (
            id INTEGER PRIMARY KEY, schema_id TEXT NOT NULL, raw TEXT NOT NULL,
            chosen TEXT NOT NULL, corrected TEXT NOT NULL, rank INTEGER NOT NULL,
            method TEXT NOT NULL, syntax TEXT NOT NULL, correction_enabled INTEGER NOT NULL,
            correction_offered INTEGER NOT NULL, correction_outcome TEXT NOT NULL,
            top_correction_pinyin TEXT NOT NULL, top_correction_text TEXT NOT NULL,
            first_correction_position INTEGER NOT NULL,
            original_top_text TEXT NOT NULL, commit_scope TEXT NOT NULL,
            chosen_script TEXT NOT NULL, exact_raw_match INTEGER NOT NULL,
            hits INTEGER NOT NULL, last_used INTEGER NOT NULL,
            UNIQUE(schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled,
                correction_offered,correction_outcome,top_correction_pinyin,top_correction_text,
                first_correction_position,original_top_text,commit_scope,chosen_script,exact_raw_match))""")
    }

    /** Rebuild the table when opening a v1 database so the old unique key cannot collapse v2 context. */
    private fun migrateSamples(db: SQLiteDatabase) {
        val columns = tableColumns(db, "samples")
        if (columns.isEmpty()) {
            createSamples(db, "samples")
            return
        }
        if ("correction_offered" !in columns) {
            // v1 has all of these columns. Keep the rebuild transactional so an interrupted
            // migration leaves the original table available for the next open.
            db.beginTransaction()
            try {
                db.execSQL("DROP TABLE IF EXISTS samples_v2")
                createSamples(db, "samples_v2")
                db.execSQL("""INSERT INTO samples_v2 (
                    id,schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled,
                    correction_offered,correction_outcome,top_correction_pinyin,top_correction_text,
                    first_correction_position,original_top_text,commit_scope,chosen_script,
                    exact_raw_match,hits,last_used)
                    SELECT id,schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled,
                        CASE WHEN corrected <> '' THEN 1 ELSE 0 END,
                        CASE WHEN corrected <> '' THEN 'accepted_correction' ELSE 'no_correction_offered' END,
                        '','',-1,'','whole','other',
                        CASE WHEN lower(chosen)=lower(raw) THEN 1 ELSE 0 END,hits,last_used
                    FROM samples""")
                db.execSQL("DROP TABLE samples")
                db.execSQL("ALTER TABLE samples_v2 RENAME TO samples")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        if ("first_correction_position" !in tableColumns(db, "samples")) {
            // v2's grouping key does not include first-screen position, so rebuild instead of
            // ALTERing in place; otherwise distinct positions would be silently coalesced.
            db.beginTransaction()
            try {
                db.execSQL("DROP TABLE IF EXISTS samples_v3")
                createSamples(db, "samples_v3")
                db.execSQL("""INSERT INTO samples_v3 (
                    id,schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled,
                    correction_offered,correction_outcome,top_correction_pinyin,top_correction_text,
                    first_correction_position,original_top_text,commit_scope,chosen_script,
                    exact_raw_match,hits,last_used)
                    SELECT id,schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled,
                        correction_offered,correction_outcome,top_correction_pinyin,top_correction_text,
                        -1,original_top_text,commit_scope,chosen_script,exact_raw_match,hits,last_used
                    FROM samples""")
                db.execSQL("DROP TABLE samples")
                db.execSQL("ALTER TABLE samples_v3 RENAME TO samples")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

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
                put("correction_offered", if (sample.correctionOffered) 1 else 0)
                put("correction_outcome", sample.correctionOutcome)
                put("top_correction_pinyin", sample.topCorrectionPinyin)
                put("top_correction_text", sample.topCorrectionText)
                put("first_correction_position", sample.firstCorrectionPosition)
                put("original_top_text", sample.originalTopText)
                put("commit_scope", sample.commitScope)
                put("chosen_script", sample.chosenScript)
                put("exact_raw_match", if (sample.exactRawMatch) 1 else 0)
                put("hits", 0); put("last_used", sequence)
            }
            db.insertWithOnConflict("samples", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            db.execSQL("""UPDATE samples SET hits=hits+1,last_used=? WHERE schema_id=? AND raw=? AND chosen=?
                AND corrected=? AND rank=? AND method=? AND syntax=? AND correction_enabled=?
                AND correction_offered=? AND correction_outcome=? AND top_correction_pinyin=?
                AND top_correction_text=? AND first_correction_position=?
                AND original_top_text=? AND commit_scope=?
                AND chosen_script=? AND exact_raw_match=?""",
                arrayOf<Any>(sequence, sample.schema, sample.raw, sample.chosen, sample.corrected,
                    sample.rank, sample.method, sample.syntax, if (sample.correctionEnabled) 1 else 0,
                    if (sample.correctionOffered) 1 else 0, sample.correctionOutcome,
                    sample.topCorrectionPinyin, sample.topCorrectionText, sample.firstCorrectionPosition,
                    sample.originalTopText,
                    sample.commitScope, sample.chosenScript, if (sample.exactRawMatch) 1 else 0))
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
            json.beginObject().name("format").value("lince-correction-usage-v3")
                .name("exportAppVersion").value(version)
                .name("scope").value("candidate_commits_and_raw_enter")
                .name("pinyinCorrectness").value("unknown; syntax is segmentability, not user intent")
                .name("rowLimit").value(limit).name("droppedThisProcess").value(dropped)
            database.rawQuery("SELECT selections,corrections,evicted FROM totals WHERE id=1", null).use {
                it.moveToFirst()
                json.name("totalSelections").value(it.getLong(0))
                    .name("correctionSelections").value(it.getLong(1)).name("evictedSelections").value(it.getLong(2))
            }
            json.name("samples").beginArray()
            database.rawQuery("""SELECT schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled,
                correction_offered,correction_outcome,top_correction_pinyin,top_correction_text,
                first_correction_position,original_top_text,commit_scope,chosen_script,exact_raw_match,hits
                FROM samples ORDER BY hits DESC,id""", null).use { rows ->
                while (rows.moveToNext()) {
                    json.beginObject()
                    for ((index, name) in listOf("schema", "rawPinyin", "chosenText", "correctedPinyin").withIndex())
                        json.name(name).value(rows.getString(index))
                    json.name("candidateIndex").value(rows.getInt(4))
                        .name("selectionMethod").value(rows.getString(5))
                        .name("pinyinSyntax").value(rows.getString(6))
                        .name("autoCorrectionEnabled").value(rows.getInt(7) != 0)
                        .name("correctionOffered").value(rows.getInt(8) != 0)
                        .name("correctionOutcome").value(rows.getString(9))
                        .name("topCorrectionPinyin").value(rows.getString(10))
                        .name("topCorrectionText").value(rows.getString(11))
                    if (rows.getInt(12) < 0) json.name("firstCorrectionPosition").nullValue()
                    else json.name("firstCorrectionPosition").value(rows.getInt(12))
                    json.name("originalTopText").value(rows.getString(13))
                        .name("commitScope").value(rows.getString(14))
                        .name("chosenScript").value(rows.getString(15))
                        .name("exactRawMatch").value(rows.getInt(16) != 0)
                        .name("count").value(rows.getLong(17)).endObject()
                }
            }
            json.endArray().endObject()
        }
    }

    fun close() { if (File(directory, "samples.db").exists()) database.close() }
}

internal fun correctionUsageOutcome(method: String, offered: Boolean, corrected: String): String = when {
    offered && method == "enter" -> "raw_enter_over_correction"
    offered && corrected.isNotEmpty() -> "accepted_correction"
    offered -> "kept_original_over_correction"
    method == "enter" -> "raw_enter"
    else -> "no_correction_offered"
}

internal fun correctionUsageScript(value: String): String {
    if (value.isEmpty()) return "other"
    var ascii = false
    var cjk = false
    var other = false
    value.codePoints().forEach { code ->
        when {
            code <= 0x7f -> ascii = true
            code in 0x3400..0x4dbf || code in 0x4e00..0x9fff || code in 0xf900..0xfaff ||
                code in 0x20000..0x2fa1f || code in 0x30000..0x3347f -> cjk = true
            else -> other = true
        }
    }
    return when {
        ascii && cjk && !other -> "mixed"
        ascii && !cjk && !other -> "ascii"
        cjk && !ascii && !other -> "cjk"
        else -> "other"
    }
}
