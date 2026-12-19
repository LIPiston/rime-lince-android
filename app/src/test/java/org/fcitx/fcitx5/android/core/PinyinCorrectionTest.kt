/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinCorrectionTest {
    @Test fun `full pinyin produces bounded spelling variants`() {
        val variants = PinyinCorrection.variants("nihao", "lince")
        assertTrue(variants.isNotEmpty())
        assertTrue(variants.all { it.length in 2..25 })
        assertFalse(variants.contains("nihao"))
    }

    @Test fun `double pinyin keeps complete pairs and apostrophes`() {
        val variants = PinyinCorrection.variants("nh", "double_pinyin_flypy")
        assertTrue(variants.isNotEmpty())
        assertTrue(variants.all { it.split('\'').all { part -> part.length % 2 == 0 } })
    }

    @Test fun `unsupported schema and partial cursor input are ignored`() {
        assertTrue(PinyinCorrection.variants("nihao", "t9").isEmpty())
        assertTrue(PinyinCorrection.variants("ni'", "lince").isEmpty())
        assertTrue(PinyinCorrection.variants("ni;hao", "lince").isEmpty())
    }
}
