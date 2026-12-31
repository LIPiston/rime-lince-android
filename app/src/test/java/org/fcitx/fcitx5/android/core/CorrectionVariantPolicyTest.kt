/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorrectionVariantPolicyTest {
    private fun variant(input: String, editCost: Double) =
        PinyinCorrection.Variant(input, editCost, editCost)

    @Test fun `relax gate requires lince active model unsegmentable input length 16`() {
        val raw = "rangwokabkamriuejiucuo"
        assertTrue(CorrectionVariantPolicy.shouldRelax(true, "lince", raw, false))
        assertFalse(CorrectionVariantPolicy.shouldRelax(false, "lince", raw, false))
        assertFalse(CorrectionVariantPolicy.shouldRelax(true, "lince", raw, true))
        for (schema in listOf("double_pinyin", "double_pinyin_flypy", "double_pinyin_shoudao")) {
            assertFalse(schema, CorrectionVariantPolicy.shouldRelax(true, schema, raw, false))
        }
        assertFalse(CorrectionVariantPolicy.shouldRelax(
            true, "lince", "a".repeat(15), false,
        ))
        assertTrue(CorrectionVariantPolicy.shouldRelax(
            true, "lince", "a".repeat(16), false,
        ))
    }

    @Test fun `unrelaxed selection keeps only editCost le 2 first 32 in order`() {
        val variants = buildList {
            add(variant("expensive-first", 2.5))
            for (i in 0 until 40) add(variant("cheap-$i", 0.5 + i * 0.01))
            add(variant("exact-cap", 2.0))
        }
        val kept = CorrectionVariantPolicy.forEngine(variants, relaxed = false)
        assertEquals(CorrectionVariantPolicy.UNRELAXED_VARIANT_CAP, kept.size)
        assertTrue(kept.all { it.editCost <= CorrectionVariantPolicy.BASE_PROBE_CAP })
        assertEquals(variants.filter { it.editCost <= 2.0 }.take(32), kept)

        val fewCheap = listOf(variant("a", 2.001), variant("b", 1.0), variant("c", 2.0))
        assertEquals(listOf(fewCheap[1], fewCheap[2]),
            CorrectionVariantPolicy.forEngine(fewCheap, relaxed = false))
    }

    @Test fun `relaxed selection drops entries above the probe cap and caps expensive to 16`() {
        val cheap = listOf(variant("cheap-0", 0.5), variant("cheap-1", 2.0))
        val expensive = (0 until 20).map { index ->
            // Costs 2.1..4.0, deliberately out of ascending order; ties land at index 0/1.
            variant("over-$index", 2.1 + ((index * 7) % 20) * 0.1)
        }
        val beyond = (0 until 5).map { index ->
            variant("beyond-$index", 4.6 + index * 0.2)
        }
        val variants = cheap + beyond + expensive
        val kept = CorrectionVariantPolicy.forEngine(variants, relaxed = true)
        val eligible = expensive.filter {
            it.editCost > CorrectionVariantPolicy.BASE_PROBE_CAP &&
                it.editCost <= CorrectionVariantPolicy.RELAXED_PROBE_CAP
        }
        val chosen = eligible.withIndex()
            .sortedWith(compareBy({ it.value.editCost }, { it.index }))
            .take(CorrectionVariantPolicy.EXTRA_OVER2_LIMIT)
            .map { it.value }
            .toSet()
        assertEquals(cheap.size + CorrectionVariantPolicy.EXTRA_OVER2_LIMIT, kept.size)
        assertTrue(kept.all { it.editCost <= CorrectionVariantPolicy.RELAXED_PROBE_CAP })
        assertTrue(kept.none { it.input.startsWith("beyond-") })
        assertEquals(variants.filter { it.editCost <= 2.0 || it in chosen }, kept)
        assertEquals(CorrectionVariantPolicy.EXTRA_OVER2_LIMIT,
            kept.count { it.editCost > CorrectionVariantPolicy.BASE_PROBE_CAP })
    }

    @Test fun `relaxed selection keeps all cheap entries and preserves original order`() {
        val variants = (0 until 12).map { index ->
            variant("v-$index", if (index % 2 == 0) 1.0 else 4.0 + index * 0.1)
        }
        val kept = CorrectionVariantPolicy.forEngine(variants, relaxed = true)
        assertEquals(
            variants.filter { it.editCost <= CorrectionVariantPolicy.RELAXED_PROBE_CAP },
            kept,
        )
        assertTrue(CorrectionVariantPolicy.forEngine(
            listOf(variant("only-expensive", 4.5)), relaxed = true,
        ).isNotEmpty())
        assertTrue(CorrectionVariantPolicy.forEngine(
            listOf(variant("over-cap", 4.5001), variant("nan", Double.NaN)), relaxed = true,
        ).isEmpty())
    }

    @Test fun `formatPayload adds header only for nonempty relaxed lince selection`() {
        val variants = listOf(
            variant("cheap", 1.0),
            variant("target", 3.0),
            variant("over", 4.5),
            variant("beyond", 5.0),
        )
        val relaxed = CorrectionVariantPolicy.formatPayload("lince", variants, relaxed = true)
        assertTrue(relaxed.startsWith(CorrectionVariantPolicy.RELAXED_HEADER + "\n"))
        assertEquals(
            listOf("cheap\t1.0", "target\t3.0", "over\t4.5"),
            relaxed.removePrefix(CorrectionVariantPolicy.RELAXED_HEADER + "\n").split("\n"),
        )
        val unrelaxed = CorrectionVariantPolicy.formatPayload("lince", variants, relaxed = false)
        assertEquals("cheap\t1.0", unrelaxed)
        assertFalse(unrelaxed.startsWith(CorrectionVariantPolicy.RELAXED_HEADER))

        val onlyExpensive = listOf(variant("target", 3.0))
        assertEquals("", CorrectionVariantPolicy.formatPayload("lince", onlyExpensive, relaxed = false))
        val cheap = listOf(variant("cheap", 1.0))
        assertEquals("cheap\t1.0",
            CorrectionVariantPolicy.formatPayload("lince", cheap, relaxed = false))
        assertFalse(CorrectionVariantPolicy.formatPayload("lince", cheap, relaxed = false)
            .startsWith(CorrectionVariantPolicy.RELAXED_HEADER))
        val overCap = listOf(variant("over", 4.6))
        assertEquals("", CorrectionVariantPolicy.formatPayload("lince", overCap, relaxed = true))
        assertEquals("", CorrectionVariantPolicy.formatPayload("lince", emptyList(), relaxed = true))
        assertEquals("", CorrectionVariantPolicy.formatPayload("lince", emptyList(), relaxed = false))
    }

    @Test fun `double pinyin payloads pass every variant through without filtering or header`() {
        val variants = listOf(
            variant("a", 0.5),
            variant("b", 2.5),
            variant("c", 3.5),
            variant("d", 9.0),
        )
        val expected = "a\t0.5\nb\t2.5\nc\t3.5\nd\t9.0"
        for (schema in listOf("double_pinyin", "double_pinyin_flypy", "double_pinyin_shoudao")) {
            for (relaxed in listOf(false, true)) {
                val payload = CorrectionVariantPolicy.formatPayload(schema, variants, relaxed)
                assertEquals(schema, expected, payload)
                assertFalse(schema, payload.startsWith(CorrectionVariantPolicy.RELAXED_HEADER))
            }
        }
    }
}
