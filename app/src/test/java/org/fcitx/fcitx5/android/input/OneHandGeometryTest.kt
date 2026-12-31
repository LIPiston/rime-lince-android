/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import org.junit.Assert.assertEquals
import org.junit.Test

class OneHandGeometryTest {
    @Test fun splitScreenAndNarrowContainersClampWithoutLosingTheSavedRatio() {
        assertEquals(800, OneHandGeometry.width(1000, 180, .8f))
        assertEquals(400, OneHandGeometry.width(500, 180, .8f))
        assertEquals(120, OneHandGeometry.width(120, 180, .8f))
        assertEquals(180, OneHandGeometry.width(500, 180, .1f))
        assertEquals(500, OneHandGeometry.width(500, 180, 2f))
    }

    @Test fun corruptPreferencesFallBackAndLegacyPixelsAreBounded() {
        assertEquals(400, OneHandGeometry.width(500, 180, Float.NaN))
        assertEquals(400, OneHandGeometry.width(500, 180, Float.POSITIVE_INFINITY))
        assertEquals(500, OneHandGeometry.width(500, 180, 0f, 900))
        assertEquals(300, OneHandGeometry.width(500, 180, 0f, 300))
    }

    @Test fun dockedHeightFollowsWidthScaleWithinTheConfiguredBounds() {
        assertEquals(500, OneHandGeometry.dockedHeight(500, 1000, 1000, oneHand = true))
        assertEquals(410, OneHandGeometry.dockedHeight(500, 800, 1000, oneHand = true))
        assertEquals(450, OneHandGeometry.dockedHeight(500, 900, 1000, oneHand = true))
        // 极限窄宽不再继续压缩高度
        assertEquals(492, OneHandGeometry.dockedHeight(600, 180, 1080, oneHand = true))
        assertEquals(1, OneHandGeometry.dockedHeight(1, 180, 1080, oneHand = true))
    }

    @Test fun dockedGapScaleFollowsWidthScaleWithinTheConfiguredBounds() {
        assertEquals(1f, OneHandGeometry.dockedGapScale(1000, 1000), 0f)
        assertEquals(.8f, OneHandGeometry.dockedGapScale(800, 1000), 0f)
        assertEquals(.5f, OneHandGeometry.dockedGapScale(180, 1080), 0f)
        assertEquals(1f, OneHandGeometry.dockedGapScale(1200, 1000), 0f)
    }

    @Test fun nonOneHandAndInvalidSizesKeepFullHeightAndGap() {
        assertEquals(500, OneHandGeometry.dockedHeight(500, 180, 1000, oneHand = false))
        assertEquals(500, OneHandGeometry.dockedHeight(500, 0, 1000, oneHand = true))
        assertEquals(500, OneHandGeometry.dockedHeight(500, 800, 0, oneHand = true))
        assertEquals(0, OneHandGeometry.dockedHeight(0, 180, 1000, oneHand = true))
        assertEquals(1f, OneHandGeometry.dockedGapScale(0, 1000), 0f)
        assertEquals(1f, OneHandGeometry.dockedGapScale(800, 0), 0f)
        assertEquals(1f, OneHandGeometry.widthScale(0, 1000), 0f)
        assertEquals(1f, OneHandGeometry.widthScale(800, 0), 0f)
        assertEquals(1f, OneHandGeometry.widthScale(-1, 1000), 0f)
        assertEquals(1f, OneHandGeometry.widthScale(1200, 1000), 0f)
    }

    @Test fun dockedHeightUsesTheSameWidthBoundaryAsUpdateKeyboardSize() {
        val container = 500
        val minimum = 180
        val defaultWidth = OneHandGeometry.width(container, minimum, .8f)
        assertEquals(400, defaultWidth)
        assertEquals(328, OneHandGeometry.dockedHeight(400, defaultWidth, container, oneHand = true))

        val narrowWidth = OneHandGeometry.width(container, minimum, .1f)
        assertEquals(180, narrowWidth)
        assertEquals(328, OneHandGeometry.dockedHeight(400, narrowWidth, container, oneHand = true))
    }
}
