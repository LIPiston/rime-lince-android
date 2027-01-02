/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoredCorrectionTest {
    @Test fun `defaults match the measured scored decode budget`() {
        assertEquals(16, ScoredCorrection.BEAM_WIDTH)
        assertEquals(24, ScoredCorrection.BUDGET_MS)
    }

    @Test fun `payload keeps eight candidates per key and rejects nine`() {
        val raw = "xhl"
        val keys = PinyinCorrection.keyCandidates(
            raw, null, null, PinyinCorrection.MODEL_DIAGONAL_SLOPE)
        assertEquals(3, keys.size)
        assertEquals(8, keys[1].size) // h keeps 6 neighbours plus explicit f and the actual key.
        val payload = ScoredCorrection.formatPayload(raw, keys, "legacy\t1", true)
        assertNotNull(payload)
        assertTrue(payload!!.startsWith("LSD1\n"))
        assertTrue(payload.endsWith("legacy\t1"))
        assertTrue(payload.lines().any { it.startsWith("k=1;") && it.count { c -> c == ',' } == 7 })

        val tooMany = keys.mapIndexed { index, candidates ->
            if (index == 1) candidates +
                PinyinCorrection.KeyCandidate('a', 2.0, PinyinCorrection.KEY_FLAG_ADJACENT)
            else candidates
        }
        assertNull(ScoredCorrection.formatPayload(raw, tooMany, "legacy\t1", true))
    }
}
