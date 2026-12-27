/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.usage

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import org.fcitx.fcitx5.android.core.PinyinCorrection
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class CorrectionUsageStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun sample(raw: String = "niho", chosen: String = "你好", corrected: String = "nihao") =
        CorrectionUsageStore.Sample("lince", raw, chosen, corrected, 0, "candidate", "not_segmentable", true)
    private fun export(store: CorrectionUsageStore) = ByteArrayOutputStream().also { store.export(it, "test", 2) }
        .toString("UTF-8").let(::JSONObject)

    @Test fun aggregatesIdenticalChoicesAndExportsCountsWithoutIdentitiesOrTimestamps() {
        val store = CorrectionUsageStore(temporary.newFolder())
        try {
            repeat(3) { store.record(sample()) }
            store.record(sample("nihao", corrected = ""))
            val result = export(store)
            assertEquals(4L, result.getLong("totalSelections"))
            assertEquals(3L, result.getLong("correctionSelections"))
            assertEquals(2, result.getJSONArray("samples").length())
            assertEquals(3L, result.getJSONArray("samples").getJSONObject(0).getLong("count"))
            assertFalse(result.toString().contains("last_used"))
            assertFalse(result.toString().contains("timestamp"))
            assertTrue(result.getString("pinyinCorrectness").contains("unknown"))
            assertEquals("lince-correction-usage-v3", result.getString("format"))
        } finally { store.close() }
    }

    @Test fun exportsEnglishAndCorrectionOutcomesWithCommitScopeAndScript() {
        val store = CorrectionUsageStore(temporary.newFolder())
        try {
            store.record(CorrectionUsageStore.Sample("lince", "github", "GitHub", "", 0, "candidate",
                "not_segmentable", true, correctionOffered = true,
                topCorrectionPinyin = "githbu", topCorrectionText = "GitHub", originalTopText = "GitHub"))
            store.record(CorrectionUsageStore.Sample("lince", "github", "github", "", -1, "enter",
                "not_segmentable", true, correctionOffered = true,
                topCorrectionPinyin = "githbu", topCorrectionText = "GitHub", originalTopText = "GitHub"))
            store.record(CorrectionUsageStore.Sample("lince", "niho", "你好", "nihao", 1, "candidate",
                "not_segmentable", true, correctionOffered = true,
                topCorrectionPinyin = "nihao", topCorrectionText = "你好", originalTopText = "你好吗", commitScope = "partial"))
            store.record(CorrectionUsageStore.Sample("lince", "github", "github", "", -1, "enter",
                "not_segmentable", false))
            val rows = export(store).getJSONArray("samples")
            val english = (0 until rows.length()).map(rows::getJSONObject).first { it.getString("chosenText") == "GitHub" }
            assertEquals("ascii", english.getString("chosenScript"))
            assertTrue(english.getBoolean("exactRawMatch"))
            assertTrue(english.getBoolean("correctionOffered"))
            assertEquals("kept_original_over_correction", english.getString("correctionOutcome"))
            assertEquals("githbu", english.getString("topCorrectionPinyin"))
            assertEquals("GitHub", english.getString("topCorrectionText"))
            assertEquals("whole", english.getString("commitScope"))
            val outcomes = (0 until rows.length()).map(rows::getJSONObject).associateBy { it.getString("correctionOutcome") }
            assertEquals("whole", outcomes.getValue("raw_enter_over_correction").getString("commitScope"))
            assertEquals("enter", outcomes.getValue("raw_enter").getString("selectionMethod"))
            assertEquals("partial", outcomes.getValue("accepted_correction").getString("commitScope"))
            assertEquals("cjk", outcomes.getValue("accepted_correction").getString("chosenScript"))
            store.record(CorrectionUsageStore.Sample("lince", "githubnihao", "GitHub你好", "", 1,
                "candidate", "not_segmentable", true))
            val updatedRows = export(store).getJSONArray("samples")
            val mixed = (0 until updatedRows.length()).map(updatedRows::getJSONObject)
                .first { it.getString("chosenText") == "GitHub你好" }
            assertEquals("mixed", mixed.getString("chosenScript"))
        } finally { store.close() }
    }

    @Test fun groupsDistinctCorrectionContextAndPartialCommitsSeparately() {
        val store = CorrectionUsageStore(temporary.newFolder())
        try {
            val original = sample(corrected = "").copy(correctionOffered = true,
                correctionOutcome = "kept_original_over_correction", topCorrectionPinyin = "nihao", topCorrectionText = "你好")
            repeat(2) { store.record(original) }
            store.record(original.copy(topCorrectionText = "你号"))
            store.record(original.copy(commitScope = "partial"))
            val result = export(store)
            val rows = result.getJSONArray("samples")
            assertEquals(3, rows.length())
            assertEquals(2, rows.getJSONObject(0).getInt("count"))
            assertEquals(4, result.getInt("totalSelections"))
            assertEquals(0, result.getInt("correctionSelections"))
            assertEquals(2, result.getInt("droppedThisProcess"))
        } finally { store.close() }
    }

    @Test fun distinguishesFirstScreenCorrectionPositionsAndExportsNullWhenUnavailable() {
        val store = CorrectionUsageStore(temporary.newFolder())
        try {
            store.record(sample().copy(firstCorrectionPosition = 0))
            store.record(sample().copy(firstCorrectionPosition = 3))
            store.record(sample().copy(firstCorrectionPosition = -1))
            val rows = export(store).getJSONArray("samples")
            assertEquals(3, rows.length())
            val positions = (0 until rows.length()).map { index ->
                rows.getJSONObject(index).opt("firstCorrectionPosition")
            }.toSet()
            assertEquals(setOf(0, 3, JSONObject.NULL), positions)
        } finally { store.close() }
    }

    @Test fun migratesV1SamplesWithoutDroppingCounts() {
        val directory = temporary.newFolder()
        SQLiteDatabase.openOrCreateDatabase(java.io.File(directory, "samples.db"), null).use { db ->
            db.execSQL("""CREATE TABLE samples (
                id INTEGER PRIMARY KEY, schema_id TEXT NOT NULL, raw TEXT NOT NULL,
                chosen TEXT NOT NULL, corrected TEXT NOT NULL, rank INTEGER NOT NULL,
                method TEXT NOT NULL, syntax TEXT NOT NULL, correction_enabled INTEGER NOT NULL,
                hits INTEGER NOT NULL, last_used INTEGER NOT NULL,
                UNIQUE(schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled))""")
            db.execSQL("INSERT INTO samples VALUES (1,'lince','github','GitHub','',0,'candidate','not_segmentable',1,4,4)")
            db.execSQL("CREATE TABLE totals (id INTEGER PRIMARY KEY, selections INTEGER NOT NULL, corrections INTEGER NOT NULL, evicted INTEGER NOT NULL)")
            db.execSQL("INSERT INTO totals VALUES (1,4,0,0)")
        }
        val store = CorrectionUsageStore(directory)
        try {
            val result = export(store)
            assertEquals(4, result.getInt("totalSelections"))
            val row = result.getJSONArray("samples").getJSONObject(0)
            assertEquals("GitHub", row.getString("chosenText"))
            assertEquals("no_correction_offered", row.getString("correctionOutcome"))
            assertEquals("", row.getString("originalTopText"))
            assertTrue(row.isNull("firstCorrectionPosition"))
            assertEquals(4, row.getInt("count"))
            assertFalse(result.toString().contains("last_used"))
            assertFalse(result.toString().contains("timestamp"))
        } finally { store.close() }
    }

    @Test fun migratesV2DatabaseAndKeepsExistingAggregates() {
        val directory = temporary.newFolder()
        SQLiteDatabase.openOrCreateDatabase(java.io.File(directory, "samples.db"), null).use { db ->
            db.execSQL("""CREATE TABLE samples (
                id INTEGER PRIMARY KEY, schema_id TEXT NOT NULL, raw TEXT NOT NULL,
                chosen TEXT NOT NULL, corrected TEXT NOT NULL, rank INTEGER NOT NULL,
                method TEXT NOT NULL, syntax TEXT NOT NULL, correction_enabled INTEGER NOT NULL,
                correction_offered INTEGER NOT NULL, correction_outcome TEXT NOT NULL,
                top_correction_pinyin TEXT NOT NULL, top_correction_text TEXT NOT NULL,
                original_top_text TEXT NOT NULL, commit_scope TEXT NOT NULL,
                chosen_script TEXT NOT NULL, exact_raw_match INTEGER NOT NULL,
                hits INTEGER NOT NULL, last_used INTEGER NOT NULL,
                UNIQUE(schema_id,raw,chosen,corrected,rank,method,syntax,correction_enabled,
                    correction_offered,correction_outcome,top_correction_pinyin,top_correction_text,
                    original_top_text,commit_scope,chosen_script,exact_raw_match))""")
            db.execSQL("""INSERT INTO samples VALUES
                (1,'lince','niho','你好','nihao',0,'candidate','not_segmentable',1,1,
                 'accepted_correction','nihao','你好','你好吗','whole','cjk',0,3,3)""")
            db.execSQL("CREATE TABLE totals (id INTEGER PRIMARY KEY, selections INTEGER NOT NULL, corrections INTEGER NOT NULL, evicted INTEGER NOT NULL)")
            db.execSQL("INSERT INTO totals VALUES (1,3,3,0)")
        }
        val store = CorrectionUsageStore(directory)
        try {
            val result = export(store)
            val row = result.getJSONArray("samples").getJSONObject(0)
            assertEquals(3, row.getInt("count"))
            assertEquals("accepted_correction", row.getString("correctionOutcome"))
            assertTrue(row.isNull("firstCorrectionPosition"))
        } finally { store.close() }
    }

    @Test fun boundsRetentionPreservesTotalsAndClearPersistsAcrossReopen() {
        val directory = temporary.newFolder()
        val store = CorrectionUsageStore(directory, 2)
        store.record(sample("a")); store.record(sample("b")); store.record(sample("a")); store.record(sample("c"))
        val result = export(store)
        assertEquals(4, result.getInt("totalSelections"))
        assertEquals(1, result.getInt("evictedSelections"))
        assertEquals(2, result.getJSONArray("samples").length())
        assertTrue((0 until result.getJSONArray("samples").length())
            .map { result.getJSONArray("samples").getJSONObject(it).getString("rawPinyin") }.containsAll(listOf("a", "c")))
        store.clear(); store.close()
        val restored = CorrectionUsageStore(directory)
        try {
            assertEquals(0, export(restored).getInt("totalSelections"))
            assertEquals(0, export(restored).getJSONArray("samples").length())
        } finally { restored.close() }
    }

    @Test fun legalPinyinIsOnlySyntacticEvidence() {
        for (raw in listOf("nihao", "ni'hao", "xian", "chang'an", "numenhao"))
            assertTrue(raw, PinyinCorrection.fullySegmentable(raw))
        for (raw in listOf("", "niho", "'ni", "ni'", "ni''hao", "NIHAO", "abc123"))
            assertFalse(raw, PinyinCorrection.fullySegmentable(raw))
    }
}
