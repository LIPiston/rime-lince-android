/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.usage

import android.app.Application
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
            assertTrue(result.getString("pinyinCorrectness").contains("unknown"))
        } finally { store.close() }
    }

    @Test fun boundsRetentionPreservesTotalsAndClearPersistsAcrossReopen() {
        val directory = temporary.newFolder()
        val store = CorrectionUsageStore(directory, 2)
        repeat(2) { store.record(sample("old")) }
        store.record(sample("new")); store.record(sample("last"))
        val result = export(store)
        assertEquals(4, result.getInt("totalSelections"))
        assertEquals(2, result.getInt("evictedSelections"))
        assertEquals(2, result.getJSONArray("samples").length())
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
