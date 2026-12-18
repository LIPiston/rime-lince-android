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
}
