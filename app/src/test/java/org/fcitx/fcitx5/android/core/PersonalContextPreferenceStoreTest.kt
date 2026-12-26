/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PersonalContextPreferenceStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStore(nowRef: LongArray = longArrayOf(1_000_000L)): Pair<PersonalContextPreferenceStore, File> {
        val file = File(tempFolder.root, "pairs.tsv")
        val store = PersonalContextPreferenceStore(file, clockMs = { nowRef[0] }, asyncIo = false)
        return store to file
    }

    @Test
    fun requiresTwoConfirmationsAndEnforcesSameLengthGuard() {
        val (store, _) = newStore()
        val cands = arrayOf("等级", "登记", "登")

        // First tap alone must NOT hijack Top-1.
        store.recordSelection("不动产", "登记")
        assertNull(store.computeTopKPermutation("不动产", cands))

        // Second confirmed tap activates promotion within same length.
        store.recordSelection("不动产", "登记")
        assertArrayEquals(intArrayOf(1, 0, 2), store.computeTopKPermutation("不动产", cands))

        // Shorter prefix candidate must never jump over longer Top-1 even with many selections.
        repeat(5) { store.recordSelection("不动产", "登") }
        assertArrayEquals(intArrayOf(1, 0, 2), store.computeTopKPermutation("不动产", cands))
    }

    @Test
    fun decaysOverTimePersistsAndClearsCleanly() {
        val now = longArrayOf(1_700_000_000_000L)
        val (store, file) = newStore(now)

        store.recordSelection("地址", "在哪")
        store.recordSelection("地址", "在哪")
        assertTrue(file.isFile)
        assertArrayEquals(intArrayOf(1, 0), store.computeTopKPermutation("地址", arrayOf("在那", "在哪")))

        // Reload from disk verifies persistence.
        val reloaded = PersonalContextPreferenceStore(file, clockMs = { now[0] }, asyncIo = false)
        assertEquals(1, reloaded.entryCount())
        assertArrayEquals(intArrayOf(1, 0), reloaded.computeTopKPermutation("地址", arrayOf("在那", "在哪")))

        // Advance 45 days (1.5 half-lives) -> score decays below active threshold (1.5).
        val after45Days = now[0] + 45L * 24 * 60 * 60 * 1000
        assertNull(reloaded.computeTopKPermutation("地址", arrayOf("在那", "在哪"), nowMs = after45Days))

        // Clear removes both memory and disk state.
        reloaded.clear()
        assertEquals(0, reloaded.entryCount())
        assertFalse(file.exists())
    }

    @Test
    fun rejectsInvalidContextAndEnforcesCapacityBound() {
        val (store, _) = newStore()
        store.recordSelection("hello", "你好")
        store.recordSelection("地址", "bad\tword")
        assertEquals(0, store.entryCount())

        // Insert MAX_ENTRIES + 5 entries and verify hard bound holds.
        for (i in 0 until PersonalContextPreferenceStore.MAX_ENTRIES + 5) {
            store.recordSelection("测试", "词$i")
        }
        assertEquals(PersonalContextPreferenceStore.MAX_ENTRIES, store.entryCount())

        // P2 regression: evicting the sole oldest entry of the same context bucket
        // must not detach the newly inserted entry from `data`.
        val now2 = longArrayOf(10_000_000L)
        val (store2, _) = newStore(now2)
        for (i in 0 until PersonalContextPreferenceStore.MAX_ENTRIES) {
            val ctx = if (i == 0) "唯一" else "其他"
            store2.recordSelection(ctx, "词$i", nowMs = now2[0] + i)
        }
        store2.recordSelection("唯一", "新词", nowMs = now2[0] + 10_000L)
        store2.recordSelection("唯一", "新词", nowMs = now2[0] + 10_001L)
        assertArrayEquals(
            intArrayOf(1, 0),
            store2.computeTopKPermutation("唯一", arrayOf("旧词", "新词"), nowMs = now2[0] + 10_002L),
        )
    }
}
