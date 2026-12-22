/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import androidx.test.runner.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PinyinCorrectionPriorAssetTest {
    @Test fun bundledPriorLoadsAndOrdersTheSameSpellings() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prior = context.assets.open("bundled/rime-lince/data/lince-correction-prior.bin")
            .use(PinyinCorrectionPrior::read)
        assertTrue(prior.cost("womenquchifan").isFinite())
        assertEquals(prior.cost("nihao"), prior.cost("ni'hao"), 0.0)
        val before = PinyinCorrection.rankedVariants("woxihunxuexi", "lince")
        val after = PinyinCorrection.rankedVariants("woxihunxuexi", "lince", prior)
        assertEquals(before.associate { it.input to it.editCost }, after.associate { it.input to it.editCost })
        assertTrue(after.indexOfFirst { it.input == "woxihuanxuexi" } <
            before.indexOfFirst { it.input == "woxihuanxuexi" })
        // The prior used to move this three-edit path to slot eight, beyond
        // the model's native time budget on some devices.
        val sentence = "wijinyianqulebeijinf"
        assertEquals("wojintianqulebeijing",
            PinyinCorrection.rankedVariants(sentence, "lince", prior).first().input)
    }
}
