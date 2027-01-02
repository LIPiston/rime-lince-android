/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PinyinCorrectionTest {
    private fun fixturePrior(): PinyinCorrectionPrior {
        val bytes = ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use { data ->
                data.writeInt(0x4c435031)
                data.writeShort(4)
                listOf("ni", "hao", "na", "ho").forEach {
                    data.writeByte(it.length)
                    data.writeBytes(it)
                }
                repeat(5) { previous -> repeat(4) { current ->
                    data.writeShort(if (previous == 1 && current == 1) 256 else 2560)
                } }
            }
        }.toByteArray()
        return PinyinCorrectionPrior.read(bytes.inputStream())
    }

    @Test fun `obsolete spelling search can stop within the lattice`() {
        var checks = 0
        val cancelled = IllegalStateException("cancelled test search")
        try {
            PinyinCorrection.rankedVariants("wojjujinrianguoqu", "lince") {
                if (++checks == 5) throw cancelled
            }
            fail("Search must propagate cancellation")
        } catch (error: IllegalStateException) {
            assertTrue(error === cancelled)
            assertEquals(5, checks)
        }
    }
    @Test fun `full pinyin produces bounded spelling variants`() {
        val variants = PinyinCorrection.variants("nihao", "lince")
        assertTrue(variants.isNotEmpty())
        assertEquals(PinyinCorrection.MAX_FULL_PINYIN_VARIANTS, variants.size)
        assertEquals(variants.size, variants.toSet().size)
        assertTrue(variants.all { it.length in 2..25 })
        assertFalse(variants.contains("nihao"))
    }

    @Test fun `nearby vowel key preserves the syllable initial`() {
        assertEquals("nimenhao", PinyinCorrection.variants("numenhao", "lince").first())
    }

    @Test fun `dictionary word protection does not disable normal Chinese typo variants`() {
        // Whether a decoded ASCII dictionary candidate protects the native menu is
        // decided by the native candidate list. Spelling search remains available
        // for Chinese corrections and does not globally skip segmentable input.
        assertEquals("nimenhao", PinyinCorrection.variants("numenhao", "lince").first())
        assertTrue(PinyinCorrection.variants("github", "lince").isNotEmpty())
        assertTrue(PinyinCorrection.fullySegmentable("nihao"))
    }

    @Test fun `isFullySegmentable requires complete legal syllable coverage`() {
        for (raw in listOf("nihao", "wo'men", "rangwokankanriyejiucuo", "a".repeat(64))) {
            assertTrue(raw, PinyinCorrection.isFullySegmentable(raw))
            assertEquals(raw, PinyinCorrection.isFullySegmentable(raw),
                PinyinCorrection.fullySegmentable(raw))
        }
        for (raw in listOf(
            "rangwokabkamriuejiucuo", "rangwokabkamriuejiucup",
            "", "'", "''", "'nihao", "nihao'", "ni''hao", "ni2hao", "NIHAO", "ni hao",
            "你hao", "nihaoq", "a".repeat(65),
        )) {
            assertFalse(raw, PinyinCorrection.isFullySegmentable(raw))
        }
    }

    @Test fun `long unsegmentable screenshots reach their target with relaxed generation`() {
        for (raw in listOf("rangwokabkamriuejiucuo", "rangwokabkamriuejiucup")) {
            assertFalse(raw, PinyinCorrection.isFullySegmentable(raw))
            val variants = PinyinCorrection.rankedVariants(
                raw, "lince", null,
                diagonalSlope = PinyinCorrection.MODEL_DIAGONAL_SLOPE,
                maxEdits = CorrectionVariantPolicy.RELAXED_MAX_EDITS,
                maxFullVariants = CorrectionVariantPolicy.RELAXED_MAX_FULL_VARIANTS,
                priorInDp = true,
                priorWeight = CorrectionVariantPolicy.PRIOR_WEIGHT,
            )
            assertTrue(raw, variants.any { it.input == "rangwokankanriyejiucuo" })
            assertTrue(raw, variants.all { it.editCost.isFinite() && it.editCost >= 0.0 })
            assertTrue(raw, variants.size <= CorrectionVariantPolicy.RELAXED_MAX_FULL_VARIANTS)
            assertTrue(raw, variants.any { it.editCost > CorrectionVariantPolicy.BASE_PROBE_CAP })
        }
    }

    @Test fun `prior in lattice keeps keyboard edit costs and exact prior rerank cost`() {
        val prior = fixturePrior()
        val variants = PinyinCorrection.rankedVariants(
            "niho", "lince", prior,
            diagonalSlope = PinyinCorrection.DEFAULT_DIAGONAL_SLOPE,
            maxEdits = CorrectionVariantPolicy.RELAXED_MAX_EDITS,
            maxFullVariants = CorrectionVariantPolicy.RELAXED_MAX_FULL_VARIANTS,
            priorInDp = true,
            priorWeight = CorrectionVariantPolicy.PRIOR_WEIGHT,
        )
        assertEquals(1.75, variants.single { it.input == "nihao" }.editCost, 0.0)
        val plain = PinyinCorrection.rankedVariants(
            "niho", "lince", prior,
            diagonalSlope = PinyinCorrection.DEFAULT_DIAGONAL_SLOPE,
            maxEdits = CorrectionVariantPolicy.RELAXED_MAX_EDITS,
            maxFullVariants = CorrectionVariantPolicy.RELAXED_MAX_FULL_VARIANTS,
        )
        val plainEditCost = plain.associate { it.input to it.editCost }
        assertTrue(plainEditCost.containsKey("nihao"))
        for (variant in variants) {
            plainEditCost[variant.input]?.let {
                assertEquals(variant.input, it, variant.editCost, 0.0)
            }
            val expected = variant.editCost + CorrectionVariantPolicy.PRIOR_WEIGHT *
                (prior.cost(variant.input) - 3.0 * variant.input.length)
            assertEquals(variant.input, expected, variant.cost, 0.0)
        }
    }

    @Test fun `invalid tuning parameters fail closed to production defaults`() {
        val defaults = PinyinCorrection.rankedVariants("nihao", "lince")
        for (invalid in listOf(-1, 9, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertEquals(defaults, PinyinCorrection.rankedVariants("nihao", "lince", maxEdits = invalid))
        }
        for (invalid in listOf(0, -1, PinyinCorrection.MAX_VARIANTS + 1)) {
            assertEquals(defaults, PinyinCorrection.rankedVariants(
                "nihao", "lince", maxFullVariants = invalid,
            ))
        }
        val prior = fixturePrior()
        val valid = PinyinCorrection.rankedVariants("niho", "lince", prior)
        for (invalid in listOf(
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.1,
        )) {
            assertEquals(valid, PinyinCorrection.rankedVariants(
                "niho", "lince", prior, priorWeight = invalid,
            ))
        }
        val plain = PinyinCorrection.rankedVariants(
            "niho", "lince", null, maxEdits = 4, maxFullVariants = 48,
        )
        assertEquals(plain, PinyinCorrection.rankedVariants(
            "niho", "lince", null, maxEdits = 4, maxFullVariants = 48, priorInDp = true,
        ))
    }

    @Test fun `three nearby key errors can be corrected in the same sentence`() {
        assertEquals("wojintianqulebeijing", PinyinCorrection.variants("wijinyianqulebeijinf", "lince").first())
    }

    @Test fun `extra key correction is probed before splitting into more syllables`() {
        for (raw in listOf("mekiyou", "meikyou", "meiykou", "meiyoku", "meiyouk")) {
            assertEquals(raw, "meiyou", PinyinCorrection.variants(raw, "lince").first())
        }
    }

    @Test fun `extra key correction combines with other syllables and explicit boundaries`() {
        for ((raw, expected) in listOf(
            "womekiyou" to "womeiyou",
            "meki'you" to "mei'you",
            "wo'meki'you" to "wo'mei'you",
        )) {
            assertEquals(raw, expected, PinyinCorrection.variants(raw, "lince").first())
        }
    }

    @Test fun `missing repeated and transposed letters remain available`() {
        for (raw in listOf("niho", "nihaoo", "nihoa")) {
            assertTrue("$raw should offer nihao", "nihao" in PinyinCorrection.variants(raw, "lince"))
        }
    }

    @Test fun `repeated and transposed letters outrank dropping a valid vowel`() {
        for (raw in listOf("nihaoo", "nihoa")) {
            assertEquals(raw, "nihao", PinyinCorrection.variants(raw, "lince").first())
        }
    }

    @Test fun `full pinyin preserves explicit syllable boundaries`() {
        val variants = PinyinCorrection.variants("nu'men'hao", "lince")
        assertEquals("ni'men'hao", variants.first())
        assertTrue(variants.all { it.count { c -> c == '\'' } == 2 && it.split('\'').none(String::isEmpty) })
    }

    @Test fun `edits can still produce single vowel syllables`() {
        for ((raw, expected) in listOf("aaa" to "aa", "eee" to "ee", "ooo" to "oo")) {
            assertTrue(raw, expected in PinyinCorrection.variants(raw, "lince"))
        }
    }

    @Test fun `keyboard costs distinguish nearby substitutions from less likely deletions`() {
        val variants = PinyinCorrection.rankedVariants("wojjujinrian", "lince").associateBy { it.input }
        val nearby = variants.getValue("wojiujintian")
        val deletion = variants.getValue("wojiujinian")
        assertTrue(nearby.editCost < deletion.editCost)
        assertTrue(variants.values.all { it.editCost.isFinite() && it.editCost >= 0 })
        // The native protocol is bounded to 4096 bytes, including the costs.
        assertTrue(variants.values.joinToString("\n") { "${it.input}\t${it.editCost}" }.length <= 4096)
    }

    @Test fun `keyboard cost excludes syllable penalties and keeps explicit boundaries`() {
        fun cost(raw: String, target: String) = PinyinCorrection.rankedVariants(raw, "lince")
            .single { it.input == target }.editCost
        assertEquals(cost("mekiyou", "meiyou"), cost("wo'meki'you", "wo'mei'you"), 0.0)
        assertEquals(1.25, cost("nihaoo", "nihao"), 0.0)
        assertEquals(1.25, cost("nihoa", "nihao"), 0.0)
        assertEquals(1.75, cost("niho", "nihao"), 0.0)
    }

    @Test fun `all double pinyin schemas retain their alphabet and complete pairs`() {
        for (schema in listOf("double_pinyin", "double_pinyin_flypy")) {
            val variants = PinyinCorrection.variants("ni'hc", schema)
            assertTrue(schema, variants.isNotEmpty())
            assertTrue(schema, variants.size <= PinyinCorrection.MAX_VARIANTS)
            assertTrue(schema, variants.all { it.split('\'').all { part -> part.length % 2 == 0 } })
        }
        assertTrue(PinyinCorrection.variants("ni;h", "double_pinyin_flypy").isEmpty())
        assertTrue(PinyinCorrection.variants("ni;h", "double_pinyin_mspy").isEmpty())
    }

    @Test fun `double pinyin keeps complete pairs and apostrophes`() {
        val variants = PinyinCorrection.variants("nh", "double_pinyin_flypy")
        assertTrue(variants.isNotEmpty())
        assertTrue(variants.all { it.split('\'').all { part -> part.length % 2 == 0 } })
    }

    @Test fun `full pinyin cap leaves double pinyin search limit unchanged`() {
        val variants = PinyinCorrection.variants("qwertyuiopasdfghjklzxcvb", "double_pinyin_flypy")
        assertEquals(PinyinCorrection.MAX_VARIANTS, variants.size)
    }

    @Test fun `unsupported schema and partial cursor input are ignored`() {
        assertTrue(PinyinCorrection.variants("nihao", "t9").isEmpty())
        listOf("abc", "sogou", "ziguang", "pyjj").forEach {
            assertTrue(PinyinCorrection.variants("nh", "double_pinyin_$it").isEmpty())
        }
        assertTrue(PinyinCorrection.variants("ni'", "lince").isEmpty())
        assertTrue(PinyinCorrection.variants("ni;hao", "lince").isEmpty())
        for (raw in listOf("'nihao", "ni''hao", "ni2hao", "nIhao", "ni hao", "你hao", "a".repeat(25))) {
            assertTrue(raw, PinyinCorrection.variants(raw, "lince").isEmpty())
        }
    }

    @Test fun `explicit substitutions produce full pinyin candidates`() {
        for ((raw, expected) in listOf(
            "han" to "fan",
            "lai" to "nai",
            "nai" to "lai",
        )) {
            val variant = PinyinCorrection.rankedVariants(raw, "lince")
                .single { it.input == expected }
            assertEquals(raw, 1.25, variant.editCost, 0.0)
        }
    }

    @Test fun `explicit substitutions are directional`() {
        assertFalse(PinyinCorrection.variants("fan", "lince").contains("han"))
        assertFalse(PinyinCorrection.variants("ff", "double_pinyin_flypy").contains("hf"))
    }

    @Test fun `explicit substitutions require a valid resulting syllable`() {
        // h->f of hai would be fai, which is not a valid syllable.
        assertFalse(PinyinCorrection.variants("hai", "lince").contains("fai"))
        assertFalse(PinyinCorrection.variants("hui", "lince").contains("fui"))
    }

    @Test fun `double pinyin single edits include explicit substitutions`() {
        val lh = PinyinCorrection.rankedVariants("lh", "double_pinyin_flypy")
        assertEquals(1.25, lh.single { it.input == "nh" }.cost, 0.0)
        assertEquals(1.25, lh.single { it.input == "lf" }.cost, 0.0)
        val nh = PinyinCorrection.rankedVariants("nh", "double_pinyin_flypy")
        assertEquals(1.25, nh.single { it.input == "lh" }.cost, 0.0)
        assertEquals(1.25, nh.single { it.input == "nf" }.cost, 0.0)
    }

    @Test fun `explicit substitutions keep finite ranked keyboard costs`() {
        val variants = PinyinCorrection.rankedVariants("han", "lince")
        val fan = variants.single { it.input == "fan" }
        val nan = variants.single { it.input == "nan" }
        assertTrue(fan.editCost.isFinite())
        assertEquals(1.25, fan.editCost, 0.0)
        assertEquals(1.375, nan.editCost, 0.0)
        assertTrue(variants.indexOf(fan) < variants.indexOf(nan))
    }
}
