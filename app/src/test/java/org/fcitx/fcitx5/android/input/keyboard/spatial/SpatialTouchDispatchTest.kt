/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard.spatial

import org.fcitx.fcitx5.android.core.SpatialLearningPermit
import org.fcitx.fcitx5.android.core.SpatialSessionIdentity
import org.junit.Assert.*
import org.junit.Test

/** Numeric dispatch contract shared by View and vivo routing; Android event routing is exercised by gesture regressions. */
class SpatialTouchDispatchTest {
    private val profile = SpatialProfileKey(SpatialOrientation.PORTRAIT, SpatialLayoutVariant.SPLIT,
        SpatialOneHandMode.OFF, false, "0123456789abcdef")
    private val identity = SpatialSessionIdentity(2, 3, 4, 5)
    private val permit = SpatialLearningPermit(true, 2, 3, 4, 5)
    private val aLeft = SpatialKeyId(1, 0, SpatialSide.LEFT, 0)
    private val aRight = SpatialKeyId(1, 4, SpatialSide.RIGHT, 1)
    private val bLeft = SpatialKeyId(1, 1, SpatialSide.LEFT, 0)

    private fun resolver() = SpatialHitResolver(listOf(
        KeyHitGeometry(aLeft, 'a', 50f, 50f, 100f, 100f, true, listOf(bLeft)),
        KeyHitGeometry(aRight, 'a', 350f, 50f, 100f, 100f, true),
        KeyHitGeometry(bLeft, 'b', 150f, 50f, 100f, 100f, true, listOf(aLeft)),
        KeyHitGeometry(SpatialKeyId(1, 2), null, 250f, 50f, 80f, 100f, false),
    ))

    @Test fun zeroModelIsBaselineForBothDispatchEntrypoints() {
        val r = resolver()
        val model = SpatialModel()
        assertEquals(aLeft, r.resolve(profile, model, aLeft, 99f, 50f).keyId)
        assertEquals(aLeft, r.resolve(profile, model, aLeft, 99f, 50f, 1 shl ('b' - 'a'), 7, 7).keyId)
    }

    @Test fun functionGapAndSplitCopyAreNeverMergedIntoLetterCompetition() {
        val keys = resolver()
        assertNotEquals(aLeft, aRight)
        assertEquals(SpatialSide.LEFT, keys.geometry(aLeft)?.keyId?.side)
        assertTrue(keys.geometry(SpatialKeyId(1, 2))?.neighborIds.isNullOrEmpty())
    }

    @Test fun cancellationAndMultitouchDropEvidence() {
        val c = SpatialTouchController(resolver(), SpatialModel())
        c.onDown(1, 0, 100, 99f, 50f, 1, profile, aLeft, permit, identity)
        c.onPointerCountChanged(2)
        assertFalse(c.hasPendingOrigin)
        assertNull(c.onUp(0, 120, 1, profile, permit, identity))
        c.onDown(2, 0, 200, 99f, 50f, 1, profile, aLeft, permit, identity)
        c.onCancel()
        assertNull(c.onUp(0, 220, 1, profile, permit, identity))
    }
}
