/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinCorrectionTest {
    @Test fun `full pinyin produces bounded spelling variants`() {
        val variants = PinyinCorrection.variants("nihao", "lince")
        assertTrue(variants.isNotEmpty())
        assertTrue(variants.size <= PinyinCorrection.MAX_VARIANTS)
        assertEquals(variants.size, variants.toSet().size)
        assertTrue(variants.all { it.length in 2..25 })
        assertFalse(variants.contains("nihao"))
    }

    @Test fun `nearby vowel key preserves the syllable initial`() {
        assertEquals("nimenhao", PinyinCorrection.variants("numenhao", "lince").first())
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

    @Test fun `all double pinyin schemas retain their alphabet and complete pairs`() {
        for (schema in listOf("double_pinyin", "double_pinyin_mspy", "double_pinyin_flypy")) {
            val variants = PinyinCorrection.variants("ni'hc", schema)
            assertTrue(schema, variants.isNotEmpty())
            assertTrue(schema, variants.size <= PinyinCorrection.MAX_VARIANTS)
            assertTrue(schema, variants.all { it.split('\'').all { part -> part.length % 2 == 0 } })
        }
        assertTrue(PinyinCorrection.variants("ni;h", "double_pinyin_flypy").isEmpty())
        assertTrue(PinyinCorrection.variants("ni;h", "double_pinyin_mspy").isNotEmpty())
    }

    @Test fun `double pinyin keeps complete pairs and apostrophes`() {
        val variants = PinyinCorrection.variants("nh", "double_pinyin_flypy")
        assertTrue(variants.isNotEmpty())
        assertTrue(variants.all { it.split('\'').all { part -> part.length % 2 == 0 } })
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
}
