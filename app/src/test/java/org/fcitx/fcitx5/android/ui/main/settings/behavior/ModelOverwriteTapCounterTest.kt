/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelOverwriteTapCounterTest {
    @Test fun missingOrInvalidModelDownloadsOnFirstTap() {
        val counter = ModelOverwriteTapCounter()

        assertEquals(ModelOverwriteTapCounter.TapResult.DIRECT_DOWNLOAD, counter.tap(false, 100L))
    }

    @Test fun existingModelRequiresFiveTapsAndResetsAfterOverwrite() {
        val counter = ModelOverwriteTapCounter()

        repeat(4) { tap ->
            assertEquals(ModelOverwriteTapCounter.TapResult.COUNTING, counter.tap(true, 100L + tap))
        }
        assertEquals(1, counter.remainingTaps)
        assertEquals(ModelOverwriteTapCounter.TapResult.FORCE_DOWNLOAD, counter.tap(true, 104L))
        assertEquals(5, counter.remainingTaps)
        assertEquals(ModelOverwriteTapCounter.TapResult.COUNTING, counter.tap(true, 105L))
    }

    @Test fun tapsOutsideTheWindowStartANewSequence() {
        val counter = ModelOverwriteTapCounter(requiredTaps = 5, windowMs = 2_500L)

        assertEquals(ModelOverwriteTapCounter.TapResult.COUNTING, counter.tap(true, 10_000L))
        assertEquals(ModelOverwriteTapCounter.TapResult.COUNTING, counter.tap(true, 12_501L))
        assertEquals(4, counter.remainingTaps)
        repeat(3) { tap ->
            assertEquals(ModelOverwriteTapCounter.TapResult.COUNTING, counter.tap(true, 12_502L + tap))
        }
        assertEquals(ModelOverwriteTapCounter.TapResult.FORCE_DOWNLOAD, counter.tap(true, 12_505L))
    }
}
